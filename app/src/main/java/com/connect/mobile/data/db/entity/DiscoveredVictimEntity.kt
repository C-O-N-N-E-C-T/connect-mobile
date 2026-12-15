package com.connect.mobile.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.connect.mobile.protocol.ActivityState

/**
 * OSP-85: kurtarıcının BLE ile keşfettiği afetzede başına TEK satır (`discovered_victims`).
 *
 * Kolon adları backend ile birebir aynıdır (K5); Kotlin alan adları değil, `@ColumnInfo(name)` sözleşmedir.
 * Zaman alanları epoch milisaniyedir (UTC). Paket içeriği alanları (headcount … chronic_flags) her zaman en
 * yüksek seq_num'lı paketten gelir; last_seen_at / last_rssi / last_hop_count ise seq'i kayıtlıdan küçük
 * olmayan, zamanca en son yakalamayı gösterir (bkz. [com.connect.mobile.data.db.dao.VictimDao]).
 *
 * Sağlık alanları ayrı ve nullable kolonlardır: null = "rıza yok" (protocol/SosPacket ile aynı anlam).
 * Kodlar SosEnums'taki tamsayı kodlarıdır (blood_type, age_group, gender) ve bit bayraklarıdır
 * (allergy_flags, chronic_flags).
 *
 * last_seen_at index'i: 30 gün temizliği (`WHERE last_seen_at < :cutoff`) ve liste sıralaması için.
 */
@Entity(
    tableName = "discovered_victims",
    indices = [Index(value = ["last_seen_at"])],
)
data class DiscoveredVictimEntity(
    /** UInt32 anonim oturum kimliği; Long'a sığar (1..0xFFFFFFFF). */
    @PrimaryKey
    @ColumnInfo(name = "session_id") val sessionId: Long,
    @ColumnInfo(name = "last_seq_num") val lastSeqNum: Int,
    /** Şu anki last_seq_num ilk kez görüldüğü an; yeni (daha büyük) seq kabul edilince güncellenir. */
    @ColumnInfo(name = "seq_first_seen_at") val seqFirstSeenAt: Long,
    /** Bu afetzedenin ilk keşif anı; satır yaşadıkça hiç değişmez. */
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
    @ColumnInfo(name = "headcount") val headcount: Int,
    @ColumnInfo(name = "battery_pct") val batteryPct: Int,
    @ColumnInfo(name = "sos_duration_min") val sosDurationMin: Int,
    /** hPa; barometre yok / N/A (ham 0xFFFF) ise null. */
    @ColumnInfo(name = "baro_pressure") val baroPressure: Double?,
    /** Enum adı TEXT olarak (Room yerleşik enum dönüşümü); şema varsayılanı 'INCONCLUSIVE'. */
    @ColumnInfo(name = "activity_state", defaultValue = ACTIVITY_STATE_DEFAULT)
    val activityState: ActivityState = ActivityState.INCONCLUSIVE,
    /** Byte 15 rıza maskesi; sağlık alanlarından türetilir (0 = hiçbir rıza yok). */
    @ColumnInfo(name = "consent_mask") val consentMask: Int,
    @ColumnInfo(name = "blood_type") val bloodType: Int?,
    @ColumnInfo(name = "age_group") val ageGroup: Int?,
    @ColumnInfo(name = "gender") val gender: Int?,
    @ColumnInfo(name = "allergy_flags") val allergyFlags: Int?,
    @ColumnInfo(name = "chronic_flags") val chronicFlags: Int?,
    @ColumnInfo(name = "last_rssi") val lastRssi: Int,
    @ColumnInfo(name = "last_hop_count") val lastHopCount: Int,
    @ColumnInfo(name = "sync_status", defaultValue = SyncStatus.DEFAULT)
    val syncStatus: SyncStatus = SyncStatus.PENDING,
    /** Satırın yerelde son değiştiği an (epoch ms, cihaz saati). */
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /**
     * OSP-106 (S6-7, K11): doğrudan (hop 0) kopyanın en son kaydedildiği an; hiç doğrudan kopya alınmadıysa null.
     * Şema v2'de eklendi (Migrations.MIGRATION_1_2); varsayılanı yoktur. Yalnızca [com.connect.mobile.data.db.dao.VictimDao.touchDirectSeen]
     * yazar; upsert ve touchLastSeen dokunmaz.
     */
    @ColumnInfo(name = "last_direct_seen_at") val lastDirectSeenAt: Long? = null,
) {
    companion object {
        /** Şema varsayılanı; [ActivityState.INCONCLUSIVE] adıyla birebir aynı olmalı (JVM testi denetler). */
        const val ACTIVITY_STATE_DEFAULT = "INCONCLUSIVE"
    }
}
