package com.connect.mobile.rescuer.scan

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosPacket

/**
 * OSP-89: Tekil yakalama anahtarı. Aynı afetzede oturumundan aynı sıra numaralı (ve aynı
 * segmentli) paketlerin LRU ile yinelenmesini bastırmak için kullanılır (K1, K5).
 */
data class ScanKey(
    val sessionId: Long,
    val seqNum: Int,
    val segIdx: Int,
)

/**
 * OSP-89 (FR-R-14): Şifreli yerel veritabanına yazılan geçerli yakalamanın türü.
 */
enum class CaptureEventKind {
    FIRST_RECEPTION,
    SEQ_UPDATE,
    STALE_SEQ,
    RSSI_SAMPLE,
}

/**
 * OSP-89: Gelen tek BLE reklam çerçevesinin [ScanPacketProcessor] sonrası sonucu.
 */
sealed interface ScanFrameResult {
    data class AcceptedFirstSight(val packet: SosPacket, val eventKind: CaptureEventKind) : ScanFrameResult
    data class AcceptedRssiSample(val packet: SosPacket) : ScanFrameResult
    data class SuppressedDuplicate(val key: ScanKey) : ScanFrameResult
    data class Rejected(val reason: RejectReason) : ScanFrameResult

    /** OSP-108 (S6-9): debug deney hop süzgeci reddetti; saklanmaz, CSV'ye yazılmaz. Release'te oluşmaz. */
    data class FilteredHop(val hop: Int) : ScanFrameResult
}

/**
 * OSP-89: Kurtarıcı BLE taramasını başlatamama / sürdürememe nedenleri.
 */
enum class RescuerScanError {
    BLUETOOTH_OFF,
    PERMISSION_MISSING,
    LOCATION_OFF,
    SCANNER_UNAVAILABLE,
    SCAN_START_FAILED,
}

/**
 * OSP-89: Kurtarıcı BLE tarama motorunun canlı durumu.
 */
sealed interface RescuerScanState {
    data object Idle : RescuerScanState
    data class Scanning(
        val acceptedCount: Int = 0,
        val rejectedCount: Int = 0,
        val suppressedCount: Int = 0,
    ) : RescuerScanState
    data class Error(val reason: RescuerScanError) : RescuerScanState
}

/**
 * OSP-89: BLE tarama, yineleme bastırma ve Android tarama kısıtı (throttle) varsayılan sabitleri.
 */
object RescuerScanDefaults {
    const val LRU_CAPACITY: Int = 1024
    const val RSSI_SAMPLE_INTERVAL_MS: Long = 30_000L
    const val RESTART_INTERVAL_MS: Long = 20 * 60_000L
    const val THROTTLE_WINDOW_MS: Long = 30_000L
    const val MAX_STARTS_PER_WINDOW: Int = 5
}
