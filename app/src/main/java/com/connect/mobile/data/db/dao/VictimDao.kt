package com.connect.mobile.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.connect.mobile.data.db.entity.DiscoveredVictimEntity
import com.connect.mobile.data.db.entity.VictimObservationEntity
import kotlinx.coroutines.flow.Flow

/**
 * OSP-85: `discovered_victims` + `victim_observations` erişimi.
 *
 * Room'un @Upsert'ü WHERE koşulunu desteklemediği için sıra numarasına duyarlı upsert elle yazılmış SQLite
 * UPSERT'tür ([upsertBySequenceRaw]). Atomiklik için [com.connect.mobile.data.victims.RoomVictimRepository]
 * bu DAO'nun yöntemlerini tek transaction içinde çağırır; DAO tek başına transaction açmaz.
 */
@Dao
abstract class VictimDao {

    /**
     * Sıra numarasına duyarlı upsert:
     * - satır yoksa eklenir (first_seen_at = seq_first_seen_at = last_seen_at = yakalama anı);
     * - satır varsa YALNIZCA gelen seq kayıtlıdan BÜYÜKSE paket içeriği, seq ve seq_first_seen_at
     *   güncellenir. Eşit ya da küçük seq (gecikmeli/röleden gelen eski paket) hiçbir şeyi ezmez.
     * - first_seen_at DO UPDATE listesinde yoktur: hiç değişmez.
     * - last_seen_at / last_rssi / last_hop_count burada güncellenmez; [touchLastSeen] yapar.
     *
     * UInt16 seq taşması (65535 → 0) kapsam dışıdır: 0 küçük sayıldığı için taşma sonrası paketler kabul
     * edilmez. Pratikte #4 servisi her SOS aktivasyonunda yeni session_id ürettiği için tek oturumda 65535
     * artış beklenmiyor; gerekirse ileride seri aritmetiği (RFC 1982) ile ele alınmalı.
     */
    @Query(
        """
        INSERT INTO discovered_victims (
            session_id, last_seq_num, seq_first_seen_at, first_seen_at, last_seen_at,
            headcount, battery_pct, sos_duration_min, baro_pressure, activity_state,
            consent_mask, blood_type, age_group, gender, allergy_flags, chronic_flags,
            last_rssi, last_hop_count, sync_status, updated_at
        ) VALUES (
            :sessionId, :lastSeqNum, :seqFirstSeenAt, :firstSeenAt, :lastSeenAt,
            :headcount, :batteryPct, :sosDurationMin, :baroPressure, :activityState,
            :consentMask, :bloodType, :ageGroup, :gender, :allergyFlags, :chronicFlags,
            :lastRssi, :lastHopCount, :syncStatus, :updatedAt
        )
        ON CONFLICT(session_id) DO UPDATE SET
            last_seq_num = excluded.last_seq_num,
            seq_first_seen_at = excluded.seq_first_seen_at,
            headcount = excluded.headcount,
            battery_pct = excluded.battery_pct,
            sos_duration_min = excluded.sos_duration_min,
            baro_pressure = excluded.baro_pressure,
            activity_state = excluded.activity_state,
            consent_mask = excluded.consent_mask,
            blood_type = excluded.blood_type,
            age_group = excluded.age_group,
            gender = excluded.gender,
            allergy_flags = excluded.allergy_flags,
            chronic_flags = excluded.chronic_flags,
            sync_status = excluded.sync_status,
            updated_at = excluded.updated_at
        WHERE excluded.last_seq_num > discovered_victims.last_seq_num
        """,
    )
    protected abstract suspend fun upsertBySequenceRaw(
        sessionId: Long,
        lastSeqNum: Int,
        seqFirstSeenAt: Long,
        firstSeenAt: Long,
        lastSeenAt: Long,
        headcount: Int,
        batteryPct: Int,
        sosDurationMin: Int,
        baroPressure: Double?,
        activityState: String,
        consentMask: Int,
        bloodType: Int?,
        ageGroup: Int?,
        gender: Int?,
        allergyFlags: Int?,
        chronicFlags: Int?,
        lastRssi: Int,
        lastHopCount: Int,
        syncStatus: String,
        updatedAt: Long,
    )

    /** Entity'yi tek tek parametrelere açar (@Query bir nesneyi doğrudan bağlayamaz). */
    open suspend fun upsertBySequence(e: DiscoveredVictimEntity) = upsertBySequenceRaw(
        sessionId = e.sessionId,
        lastSeqNum = e.lastSeqNum,
        seqFirstSeenAt = e.seqFirstSeenAt,
        firstSeenAt = e.firstSeenAt,
        lastSeenAt = e.lastSeenAt,
        headcount = e.headcount,
        batteryPct = e.batteryPct,
        sosDurationMin = e.sosDurationMin,
        baroPressure = e.baroPressure,
        activityState = e.activityState.name,
        consentMask = e.consentMask,
        bloodType = e.bloodType,
        ageGroup = e.ageGroup,
        gender = e.gender,
        allergyFlags = e.allergyFlags,
        chronicFlags = e.chronicFlags,
        lastRssi = e.lastRssi,
        lastHopCount = e.lastHopCount,
        syncStatus = e.syncStatus.name,
        updatedAt = e.updatedAt,
    )

    /**
     * "En son görülme" alanlarını (last_seen_at / last_rssi / last_hop_count) günceller; yalnızca:
     * - yakalamanın seq'i kayıtlı last_seq_num'dan küçük DEĞİLSE (eşit seq: afetzede aynı paketi yayınlamayı
     *   sürdürüyor → güncelle; daha eski seq, ör. gecikmeli röle paketi → hiçbir alan değişmez), ve
     * - yakalama zamanca kayıtlı olandan eski değilse.
     * [upsertBySequence]'den SONRA çağrılır: yeni seq kabul edildiyse last_seq_num zaten ona eşittir.
     * Paket içeriği bu sorguyla hiç değişmez; gözlem satırı her durumda ayrıca yazılır.
     *
     * Not: sync_status'a dokunmaz (yalnızca "son görülme" değişti; gözlemler outbox ile ayrıca gider).
     * Sprint 6 senkronu last_seen_at'i sunucuya taşımak isterse bu karar yeniden ele alınmalı.
     * TODO(OSP-85 sonrası): cihaz saati ileri tarihliyse last_seen_at geleceğe yazılabilir ve sonraki doğru
     * zamanlı yakalamalar onu geri almaz (koşul `<=`); 30 gün temizliği de o satırı geç siler.
     */
    @Query(
        """
        UPDATE discovered_victims
        SET last_seen_at = :observedAt, last_rssi = :rssi, last_hop_count = :hopCount, updated_at = :updatedAt
        WHERE session_id = :sessionId AND last_seq_num <= :seqNum AND last_seen_at <= :observedAt
        """,
    )
    abstract suspend fun touchLastSeen(
        sessionId: Long,
        seqNum: Int,
        observedAt: Long,
        rssi: Int,
        hopCount: Int,
        updatedAt: Long,
    )

    /**
     * OSP-106 (S6-7, K11): doğrudan (hop 0) kopyanın görülme anını kaydeder. Yalnızca ileri gider: kayıtlı
     * değerden eski ya da ona eşit bir an hiçbir şeyi değiştirmez (gecikmeli işlenen eski yakalama tazeliği
     * geri almasın). Seq koşulu yoktur: eski seq'in doğrudan kopyası da afetzedenin yakında olduğunu gösterir.
     * [upsertBySequence]'den SONRA aynı transaction içinde çağrılır (satır o anda vardır).
     */
    @Query(
        """
        UPDATE discovered_victims
        SET last_direct_seen_at = :observedAt
        WHERE session_id = :sessionId AND (last_direct_seen_at IS NULL OR last_direct_seen_at < :observedAt)
        """,
    )
    abstract suspend fun touchDirectSeen(sessionId: Long, observedAt: Long)

    @Insert
    abstract suspend fun insertObservation(observation: VictimObservationEntity): Long

    /** 30 gün temizliği: katı küçüktür; gözlemler ve notlar CASCADE ile birlikte silinir. */
    @Query("DELETE FROM discovered_victims WHERE last_seen_at < :cutoffEpochMs")
    abstract suspend fun deleteLastSeenBefore(cutoffEpochMs: Long): Int

    @Query("SELECT * FROM discovered_victims ORDER BY last_seen_at DESC, session_id ASC")
    abstract fun observeAll(): Flow<List<DiscoveredVictimEntity>>

    @Query("SELECT * FROM discovered_victims WHERE session_id = :sessionId")
    abstract fun observeById(sessionId: Long): Flow<DiscoveredVictimEntity?>

    @Query("SELECT * FROM discovered_victims WHERE session_id = :sessionId")
    abstract suspend fun getById(sessionId: Long): DiscoveredVictimEntity?

    @Query("SELECT * FROM victim_observations WHERE session_id = :sessionId ORDER BY id ASC")
    abstract suspend fun observationsFor(sessionId: Long): List<VictimObservationEntity>

    @Query("SELECT COUNT(*) FROM victim_observations")
    abstract suspend fun observationCount(): Int
}
