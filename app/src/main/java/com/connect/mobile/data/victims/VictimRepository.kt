package com.connect.mobile.data.victims

import androidx.room.withTransaction
import com.connect.mobile.data.db.ConnectDatabase
import com.connect.mobile.data.db.entity.FieldNoteEntity
import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.protocol.SosPacket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * OSP-85: keşfedilen afetzedeler, yakalamalar ve saha notları için yerel veri kapısı. Arayüzdür ki UI
 * (#10, Cansu) ve tarayıcı (#6) testlerde sahte bir uygulama verebilsin; gerçek uygulama
 * [RoomVictimRepository] (şifreli Room/SQLCipher).
 *
 * Tüm suspend yöntemler ana iş parçacığından çağrılabilir (Room kendi IO yürütücüsünü kullanır).
 * Flow'lar DB açılamazsa (ör. Keystore geçici hatası) hata ile sonlanır; toplayıcı yeniden deneyebilir.
 */
interface VictimRepository {
    /**
     * Tek BLE yakalamasını kaydeder (tek transaction):
     * 1. afetzede satırına sıra numarasına duyarlı upsert (daha büyük seq içeriği günceller; eşit/küçük
     *    seq hiçbir içeriği ezmez; first_seen_at hiç değişmez);
     * 2. seq kayıtlıdan küçük değilse (eşit ya da yeni) ve zamanca en yeni yakalamaysa last_seen_at /
     *    last_rssi / last_hop_count güncellenir; eski seq hiçbir alanı değiştirmez;
     * 3. hop 0 (doğrudan) yakalamada last_direct_seen_at ileri alınır (OSP-106, K11; seq koşulu yok);
     * 4. her yakalama (eski seq dahil) victim_observations'a ayrı satır olarak eklenir.
     *
     * 30 sn RSSI seyreltmesi bu katmanın işi değildir (tarayıcı #6 yapar); burada gelen her çağrı yazılır.
     * UInt16 seq taşması (65535 → 0) kapsam dışıdır; bkz. VictimDao.upsertBySequenceRaw.
     *
     * @param rawPayload magic hariç 18 baytlık ham yük (aksi halde IllegalArgumentException).
     */
    suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long)

    /**
     * Afetzedeye saha notu ekler ve not kimliğini (UUID) döndürür. Boş not reddedilir; afetzede satırı
     * yoksa yabancı anahtar ihlali fırlatılır. Uzunluk sınırı yok (UI #10 isterse burada eklenir).
     */
    suspend fun addFieldNote(sessionId: Long, text: String): String

    /**
     * last_seen_at değeri [cutoffEpochMs]'den KESİNLİKLE küçük afetzedeleri siler; gözlemleri ve notları
     * CASCADE ile birlikte gider. Silinen afetzede sayısını döndürür.
     */
    suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int

    /** Tüm afetzedeler, en son görülen önce. */
    fun observeVictims(): Flow<List<DiscoveredVictim>>

    /** Tek afetzede; yoksa (ya da temizlikle silinince) null. */
    fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?>

    /** Afetzedenin saha notları, eskiden yeniye. */
    fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>>
}

/**
 * OSP-85: [VictimRepository]'nin şifreli Room uygulaması. DB, ilk kullanımda [database] ile tembel açılır
 * (bkz. [com.connect.mobile.data.db.EncryptedDbOpener]); kurucu hiçbir IO yapmaz.
 */
class RoomVictimRepository(
    private val database: suspend () -> ConnectDatabase,
    /** Duvar saati (epoch ms); updated_at / created_at için. Testte sabit saat verilir. */
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : VictimRepository {

    override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) {
        // Doğrulama ve eşleme DB'ye dokunmadan önce: geçersiz yük yarım bir transaction başlatmasın.
        val observation = packet.toObservationEntity(rssi, rawPayload, observedAtMs)
        val now = nowMs()
        val victim = packet.toVictimEntity(rssi, observedAtMs, now)
        val db = database()
        db.withTransaction {
            val dao = db.victimDao()
            dao.upsertBySequence(victim)
            dao.touchLastSeen(packet.sessionId, packet.seqNum, observedAtMs, rssi, packet.hopCount, now)
            if (packet.hopCount == 0) dao.touchDirectSeen(packet.sessionId, observedAtMs)
            dao.insertObservation(observation)
        }
    }

    override suspend fun addFieldNote(sessionId: Long, text: String): String {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "field note must not be blank" }
        val note = FieldNoteEntity(
            id = newId(),
            sessionId = sessionId,
            noteText = trimmed,
            createdAt = nowMs(),
            syncStatus = SyncStatus.PENDING,
        )
        database().fieldNoteDao().insert(note)
        return note.id
    }

    override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int =
        database().victimDao().deleteLastSeenBefore(cutoffEpochMs)

    override fun observeVictims(): Flow<List<DiscoveredVictim>> =
        flow { emitAll(database().victimDao().observeAll()) }.map { rows -> rows.map { it.toDomain() } }

    override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> =
        flow { emitAll(database().victimDao().observeById(sessionId)) }.map { it?.toDomain() }

    override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> =
        flow { emitAll(database().fieldNoteDao().observeFor(sessionId)) }.map { rows -> rows.map { it.toDomain() } }
}
