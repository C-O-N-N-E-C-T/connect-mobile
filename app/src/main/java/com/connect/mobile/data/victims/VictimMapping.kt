package com.connect.mobile.data.victims

import com.connect.mobile.data.db.entity.DiscoveredVictimEntity
import com.connect.mobile.data.db.entity.FieldNoteEntity
import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.db.entity.VictimObservationEntity
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol

/*
 * OSP-85: SosPacket ↔ Room satırı eşlemeleri. Saf fonksiyonlardır (Android/Room çağrısı yok) ki JVM birim
 * testinde doğrulanabilsin. Sağlık alanlarında null = rıza yok; null aynen null kolona gider, 0'a çevrilmez
 * (0 = "rıza var, belirtilmedi" anlamındaki UNSPECIFIED kodudur).
 */

/** Magic hariç ham yük boyutu; observation.raw_payload her zaman bu uzunlukta olmalı. */
const val RAW_PAYLOAD_SIZE: Int = SosProtocol.PAYLOAD_SIZE

/**
 * Yeni yakalamanın afetzede satırı karşılığı. Satır yoksa aynen eklenir; varsa DAO'daki upsert yalnızca
 * içerik alanlarını (seq daha büyükse) alır; first_seen_at korunur.
 */
fun SosPacket.toVictimEntity(rssi: Int, observedAtMs: Long, nowMs: Long): DiscoveredVictimEntity =
    DiscoveredVictimEntity(
        sessionId = sessionId,
        lastSeqNum = seqNum,
        seqFirstSeenAt = observedAtMs,
        firstSeenAt = observedAtMs,
        lastSeenAt = observedAtMs,
        headcount = headcount,
        batteryPct = batteryPct,
        sosDurationMin = sosDurationMin,
        baroPressure = baroPressureHpa,
        activityState = activityState,
        consentMask = consentMask,
        bloodType = health.bloodType?.code,
        ageGroup = health.ageGroup?.code,
        gender = health.gender?.code,
        allergyFlags = health.allergies?.let(Allergy::toFlags),
        chronicFlags = health.chronicConditions?.let(ChronicCondition::toFlags),
        lastRssi = rssi,
        lastHopCount = hopCount,
        syncStatus = SyncStatus.PENDING,
        updatedAt = nowMs,
    )

/** Yakalamanın gözlem (outbox) satırı. Ham yükün kopyası saklanır: çağıranın dizisi sonradan değişebilir. */
fun SosPacket.toObservationEntity(rssi: Int, rawPayload: ByteArray, observedAtMs: Long): VictimObservationEntity {
    require(rawPayload.size == RAW_PAYLOAD_SIZE) { "raw payload must be $RAW_PAYLOAD_SIZE bytes: ${rawPayload.size}" }
    return VictimObservationEntity(
        sessionId = sessionId,
        seqNum = seqNum,
        rssi = rssi,
        hopCount = hopCount,
        observedAt = observedAtMs,
        rawPayload = rawPayload.copyOf(),
        location = null,
        syncStatus = SyncStatus.PENDING,
    )
}

/** Satır → UI modeli. Tanımsız (bozuk) bir sağlık kodu "rıza yok" gibi null okunur; uydurma değer gösterilmez. */
fun DiscoveredVictimEntity.toDomain(): DiscoveredVictim = DiscoveredVictim(
    sessionId = sessionId,
    lastSeqNum = lastSeqNum,
    seqFirstSeenAtMs = seqFirstSeenAt,
    firstSeenAtMs = firstSeenAt,
    lastSeenAtMs = lastSeenAt,
    headcount = headcount,
    batteryPct = batteryPct,
    sosDurationMin = sosDurationMin,
    baroPressureHpa = baroPressure,
    activityState = activityState,
    health = HealthInfo(
        bloodType = bloodType?.let(BloodType::fromCode),
        ageGroup = ageGroup?.let(AgeGroup::fromCode),
        gender = gender?.let(Gender::fromCode),
        allergies = allergyFlags?.let(Allergy::fromFlags),
        chronicConditions = chronicFlags?.let(ChronicCondition::fromFlags),
    ),
    lastRssi = lastRssi,
    lastHopCount = lastHopCount,
    syncStatus = syncStatus,
    lastDirectSeenAtMs = lastDirectSeenAt,
)

fun FieldNoteEntity.toDomain(): FieldNote = FieldNote(
    id = id,
    sessionId = sessionId,
    text = noteText,
    createdAtMs = createdAt,
    syncStatus = syncStatus,
)
