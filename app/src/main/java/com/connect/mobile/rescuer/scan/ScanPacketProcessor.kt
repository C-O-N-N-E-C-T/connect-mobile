package com.connect.mobile.rescuer.scan

import com.connect.mobile.ble.scan.BoundedLruCache
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * OSP-106 (S6-7, K11): bastırma anahtarı. Aynı örneğin (oturum + seq + segment) doğrudan (hop 0) ve aktarılmış
 * (hop ≥ 1) kopyaları iki ayrı sınıftır; hop 1 ve hop 2 kopyaları aynı sınıfı paylaşır.
 */
data class CopyKey(val key: ScanKey, val direct: Boolean)

/**
 * OSP-89 (K1, K5, K6, FR-R-14): Kurtarıcı BLE taramasından gelen ham üretici verisini
 * doğrular, sınırlı LRU ile yinelenmeleri bastırır, aynı `seqNum` için en fazla 30 saniyede
 * bir RSSI örneği geçirir ve geçerli paketleri [VictimRepository] üzerinden şifreli DB'ye yazar.
 *
 * OSP-106 (S6-7, AC-09, K11): iki ayrı önbellek vardır.
 * - [seenInstances] ([ScanKey]): olay türüne karar verir. Örneğin ilk yakalaması mantıksal kayıttır
 *   (FIRST_RECEPTION / SEQ_UPDATE / STALE_SEQ), sonraki her yakalama RSSI_SAMPLE'dır.
 * - [seenCopies] ([CopyKey]): bastırmaya karar verir; 30 sn aralık her kopya sınıfı (doğrudan / aktarılmış) için
 *   ayrı işler. Böylece aktarılmış kopyadan sonra gelen doğrudan kopya kaybolmaz (RSSI_SAMPLE olarak kaydedilir).
 * - Her kopya (bastırılan dahil) iki önbellekte de LRU sırasını tazeler; sürekli duyulan örnek önbellekte kalır.
 *
 * Saf Kotlin'dir (`android.*` import'u yoktur) ve tüm çağrılar [Mutex] ile sıralanır; DB
 * yazımı başarısız olursa iki önbellek de güncellenmez ki sonraki tarama denemesi kaybı telafi edebilsin.
 */
class ScanPacketProcessor(
    private val repository: VictimRepository,
    private val logSink: ObservationLogSink = ObservationLogSink.NO_OP,
    private val logger: AppLogger = AppLogger.NONE,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val elapsedClockMs: () -> Long,
    private val lruCapacity: Int = RescuerScanDefaults.LRU_CAPACITY,
    private val rssiSampleIntervalMs: Long = RescuerScanDefaults.RSSI_SAMPLE_INTERVAL_MS,
    /** OSP-108 (S6-9): ExperimentHooks.rescuerAccepts; varsayılan (ve release) her hop'u kabul eder. */
    private val rescuerAccepts: (hop: Int) -> Boolean = { true },
) {
    init {
        require(rssiSampleIntervalMs >= 0L) { "rssiSampleIntervalMs negatif olamaz: $rssiSampleIntervalMs" }
    }

    private val mutex = Mutex()
    private val seenInstances = BoundedLruCache<ScanKey, Long>(lruCapacity)

    /**
     * Kapasite [seenInstances] ile aynıdır. Örnek başına iki sınıf olabildiği için bu önbellek önce taşar; atılan kopya
     * yalnızca fazladan bir RSSI_SAMPLE yazdırır (örnek hâlâ bilindiği için yeni mantıksal kayıt oluşmaz, AC-09).
     * Örnek önbellekten de atılırsa davranış OSP-89'daki gibidir: yeniden görülen örnek yeni sayılır (T-7.6).
     */
    private val seenCopies = BoundedLruCache<CopyKey, Long>(lruCapacity)
    private val seenSessions = BoundedLruCache<Long, Int>(lruCapacity)

    suspend fun process(
        companyId: Int,
        manufacturerData: ByteArray?,
        rssi: Int,
    ): ScanFrameResult = mutex.withLock {
        val wallNow = wallClockMs()
        val elapsedNow = elapsedClockMs()

        when (val decoded = SosCodec.decode(companyId, manufacturerData)) {
            is DecodeResult.Rejected -> {
                logger.debug(
                    "OSP-89 scan frame rejected: reason=${decoded.reason.name} " +
                        "companyId=0x${companyId.toString(16)} size=${manufacturerData?.size ?: -1}",
                )
                safeLog {
                    logSink.recordRejected(
                        reason = decoded.reason,
                        companyId = companyId,
                        payloadSize = manufacturerData?.size ?: -1,
                        wallTimeMs = wallNow,
                        elapsedTimeMs = elapsedNow,
                    )
                }
                ScanFrameResult.Rejected(decoded.reason)
            }

            is DecodeResult.Ok -> {
                val packet = decoded.packet
                // OSP-108 (S6-9): deney hop süzgeci çözmeden SONRA, dedup'tan ÖNCE. Reddedilen kopya önbelleklere,
                // DB'ye ve CSV'ye hiç girmez (sayacı debug kancasındadır). Release kancası her hop'u kabul eder.
                if (!rescuerAccepts(packet.hopCount)) {
                    return@withLock ScanFrameResult.FilteredHop(packet.hopCount)
                }
                val key = ScanKey(packet.sessionId, packet.seqNum, packet.segIdx)
                val copyKey = CopyKey(key, direct = packet.hopCount == 0)
                // Bastırma kontrolünden önce okunur: bastırılan kopya da örneğin LRU sırasını tazeler, böylece hâlâ
                // duyulan örnek araya giren yazımlar yüzünden seenInstances'tan düşüp ikinci kez mantıksal kayıt olmaz
                // (AC-S6-7.3). get() üyeliği değiştirmez; yazım başarısız olursa önbellekler içerik olarak aynı kalır.
                val instanceSeen = seenInstances.get(key) != null
                val prevCopyElapsed = seenCopies.get(copyKey)
                if (prevCopyElapsed != null && (elapsedNow - prevCopyElapsed) in 0 until rssiSampleIntervalMs) {
                    return@withLock ScanFrameResult.SuppressedDuplicate(key)
                }

                // "CN" magic baytlarını atlayarak 18 baytlık ham yükü çıkar.
                val rawPayload = manufacturerData!!.copyOfRange(
                    SosProtocol.MAGIC_SIZE,
                    manufacturerData.size,
                )
                val safeRssi = normalizeRssi(rssi)

                // DB yazımı başarılı olmadan önbellekleri güncelleme.
                repository.recordCapture(
                    packet = packet,
                    rssi = safeRssi,
                    rawPayload = rawPayload,
                    observedAtMs = wallNow,
                )

                seenInstances.put(key, elapsedNow)
                seenCopies.put(copyKey, elapsedNow)

                val eventKind = if (instanceSeen) {
                    CaptureEventKind.RSSI_SAMPLE
                } else {
                    val prevMaxSeq = seenSessions.get(packet.sessionId)
                    val kind = when {
                        prevMaxSeq == null -> CaptureEventKind.FIRST_RECEPTION
                        packet.seqNum > prevMaxSeq -> CaptureEventKind.SEQ_UPDATE
                        else -> CaptureEventKind.STALE_SEQ
                    }
                    seenSessions.put(packet.sessionId, maxOf(prevMaxSeq ?: -1, packet.seqNum))
                    kind
                }

                safeLog {
                    logSink.recordCapture(
                        eventKind = eventKind,
                        sessionId = packet.sessionId,
                        seqNum = packet.seqNum,
                        segIdx = packet.segIdx,
                        rssi = safeRssi,
                        hopCount = packet.hopCount,
                        wallTimeMs = wallNow,
                        elapsedTimeMs = elapsedNow,
                    )
                }

                if (eventKind == CaptureEventKind.RSSI_SAMPLE) {
                    ScanFrameResult.AcceptedRssiSample(packet)
                } else {
                    ScanFrameResult.AcceptedFirstSight(packet, eventKind)
                }
            }
        }
    }

    suspend fun reset() {
        mutex.withLock {
            seenInstances.clear()
            seenCopies.clear()
            seenSessions.clear()
        }
    }

    private fun normalizeRssi(rssi: Int): Int =
        if (rssi == RSSI_NOT_AVAILABLE) RSSI_MIN else rssi.coerceIn(RSSI_MIN, RSSI_MAX)

    private inline fun safeLog(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Log yazım hatası paket yakalamayı asla düşürmemeli.
        }
    }

    private companion object {
        const val RSSI_MIN = -127
        const val RSSI_MAX = 126
        const val RSSI_NOT_AVAILABLE = 127
    }
}
