package com.connect.mobile.data.victims

import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo

/**
 * OSP-85: UI'nin (#10 liste/detay ekranı) gördüğü afetzede modeli. Room entity'si yerine ayrı model:
 * ekran Room'a bağımlı olmaz, sağlık alanları tip güvenli ([HealthInfo]) gelir ve testte kolayca kurulur.
 * Zamanlar epoch milisaniyedir.
 */
data class DiscoveredVictim(
    val sessionId: Long,
    val lastSeqNum: Int,
    val seqFirstSeenAtMs: Long,
    val firstSeenAtMs: Long,
    val lastSeenAtMs: Long,
    val headcount: Int,
    val batteryPct: Int,
    val sosDurationMin: Int,
    /** hPa; ölçüm yoksa null (ekranda "Belirsiz"). */
    val baroPressureHpa: Double?,
    val activityState: ActivityState,
    /** Rıza verilmeyen alanlar null (KVKK). */
    val health: HealthInfo,
    val lastRssi: Int,
    val lastHopCount: Int,
    val syncStatus: SyncStatus,
    /** OSP-106 (K11): doğrudan (hop 0) kopyanın son kaydedildiği an; hiç alınmadıysa null. */
    val lastDirectSeenAtMs: Long? = null,
)

/** OSP-85: tek saha notu. */
data class FieldNote(
    val id: String,
    val sessionId: Long,
    val text: String,
    val createdAtMs: Long,
    val syncStatus: SyncStatus,
)
