package com.connect.mobile.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * OSP-85: her BLE yakalaması için bir satır (`victim_observations`). Yalnızca eklenir (append-only),
 * güncellenmez: Sprint 6 senkronunun gönderim kuyruğudur (outbox). Eski/gecikmeli seq ile gelen yakalama
 * da buraya ayrı satır olarak yazılır; kimin, ne zaman, hangi sinyal gücüyle gördüğü bilgisi kaybolmasın.
 *
 * Afetzede satırı silinince (30 gün temizliği) gözlemleri de CASCADE ile silinir. session_id index'i hem
 * Room'un yabancı anahtar uyarısı hem de CASCADE silmenin tablo taraması yapmaması için gereklidir.
 */
@Entity(
    tableName = "victim_observations",
    foreignKeys = [
        ForeignKey(
            entity = DiscoveredVictimEntity::class,
            parentColumns = ["session_id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["session_id"])],
)
data class VictimObservationEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "session_id") val sessionId: Long,
    @ColumnInfo(name = "seq_num") val seqNum: Int,
    @ColumnInfo(name = "rssi") val rssi: Int,
    @ColumnInfo(name = "hop_count") val hopCount: Int,
    @ColumnInfo(name = "observed_at") val observedAt: Long,
    /** Magic ("CN") hariç 18 baytlık ham yük; ileride yeniden çözme / adli inceleme için aynen saklanır. */
    @ColumnInfo(name = "raw_payload", typeAffinity = ColumnInfo.BLOB) val rawPayload: ByteArray,
    /** Kurtarıcının konumu; Sprint 5'te konum toplanmadığı için her zaman null. */
    @ColumnInfo(name = "location") val location: String? = null,
    @ColumnInfo(name = "sync_status", defaultValue = SyncStatus.DEFAULT)
    val syncStatus: SyncStatus = SyncStatus.PENDING,
) {
    // ByteArray içeren data class: equals/hashCode dizi içeriğine göre olmalı (varsayılanı referanstır).
    override fun equals(other: Any?): Boolean =
        other is VictimObservationEntity &&
            id == other.id && sessionId == other.sessionId && seqNum == other.seqNum &&
            rssi == other.rssi && hopCount == other.hopCount && observedAt == other.observedAt &&
            rawPayload.contentEquals(other.rawPayload) && location == other.location &&
            syncStatus == other.syncStatus

    override fun hashCode(): Int {
        var h = id.hashCode()
        h = 31 * h + sessionId.hashCode()
        h = 31 * h + seqNum
        h = 31 * h + observedAt.hashCode()
        h = 31 * h + rawPayload.contentHashCode()
        return h
    }
}
