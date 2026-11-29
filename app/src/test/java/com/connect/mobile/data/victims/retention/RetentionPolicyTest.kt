package com.connect.mobile.data.victims.retention

import androidx.work.ExistingPeriodicWorkPolicy
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.SosPacket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-85: 30 gün eşiği, temizlik tetikleyicisi ve periyodik iş parametreleri. */
class RetentionPolicyTest {
    private val day = 24L * 60 * 60 * 1000

    @Test fun cutoffIsNowMinusThirtyDays() {
        assertEquals(30L * day, RetentionPolicy.RETENTION_MS)
        assertEquals(2_592_000_000L, RetentionPolicy.RETENTION_MS)
        val now = 1_700_000_000_000L
        assertEquals(now - 30L * day, RetentionPolicy.cutoffEpochMs(now))
    }

    @Test fun boundaryIsStrict() {
        // DAO koşulu: last_seen_at < cutoff. Tam 30 gün önce görülen kalır, 1 ms daha eskisi silinir.
        val now = 1_700_000_000_000L
        val cutoff = RetentionPolicy.cutoffEpochMs(now)
        val exactly30Days = now - 30L * day
        assertEquals(false, exactly30Days < cutoff)
        assertEquals(true, exactly30Days - 1 < cutoff)
    }

    @Test fun purgerUsesInjectedClock() = runTest {
        val repo = RecordingRepository(deleted = 3)
        val now = 1_800_000_000_000L
        val purger = RetentionPurger(repo, databaseExists = { true }, nowMs = { now })
        assertEquals(3, purger.purgeNow())
        assertEquals(listOf(now - 30L * day), repo.cutoffs)
    }

    @Test fun purgerDoesNothingWhenDatabaseDoesNotExist() = runTest {
        val repo = RecordingRepository(deleted = 3)
        val purger = RetentionPurger(repo, databaseExists = { false }, nowMs = { 1L })
        assertEquals(0, purger.purgeNow())
        assertTrue("DB yokken açılmamalı/oluşturulmamalı", repo.cutoffs.isEmpty())
    }

    @Test fun periodicWorkParameters() {
        assertEquals("connect.retention.purge", RetentionWork.UNIQUE_NAME)
        assertEquals(24L, RetentionWork.REPEAT_INTERVAL_HOURS)
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, RetentionWork.EXISTING_POLICY)
        val spec = RetentionWork.request().workSpec
        assertEquals(24L * 60 * 60 * 1000, spec.intervalDuration)
        assertEquals(RetentionPurgeWorker::class.java.name, spec.workerClassName)
        // WorkManager'ın iç DB'si şifresizdir: girdi verisi bilerek boş.
        assertTrue(spec.input.keyValueMap.isEmpty())
        assertEquals(false, spec.constraints.requiresBatteryNotLow())
    }

    /** Yalnızca purge çağrılarını kaydeden sahte depo. */
    private class RecordingRepository(private val deleted: Int) : VictimRepository {
        val cutoffs = mutableListOf<Long>()
        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) =
            error("not used")
        override suspend fun addFieldNote(sessionId: Long, text: String): String = error("not used")
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int {
            cutoffs += cutoffEpochMs
            return deleted
        }
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = emptyFlow()
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = emptyFlow()
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = emptyFlow()
    }
}
