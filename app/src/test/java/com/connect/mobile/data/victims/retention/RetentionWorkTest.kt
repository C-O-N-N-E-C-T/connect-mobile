package com.connect.mobile.data.victims.retention

import com.connect.mobile.data.crypto.FakeMasterKey
import com.connect.mobile.data.db.DbKeyProvider
import com.connect.mobile.data.db.DbKeyUnrecoverableException
import com.connect.mobile.data.db.EncryptedDbOpener
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * OSP-85: günlük temizlik işçisinin karar mantığı, fabrika eşleşmesi ve açılış bakımı. work-testing
 * kütüphanesi olmadığı için doWork mantığı [runRetentionPurge]'a ayrılmıştır ve burada doğrudan sınanır.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RetentionWorkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val noLog = AppLogger.NONE

    /** purge çağrısında verilen işlemi çalıştıran sahte depo. */
    private class PurgeRepository(private val onPurge: suspend () -> Int) : VictimRepository {
        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) =
            error("not used")
        override suspend fun addFieldNote(sessionId: Long, text: String): String = error("not used")
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = onPurge()
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = emptyFlow()
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = emptyFlow()
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = emptyFlow()
    }

    private fun purger(onPurge: suspend () -> Int) =
        RetentionPurger(PurgeRepository(onPurge), databaseExists = { true }, nowMs = { 1_000L })

    @Test fun successfulPurgeIsSuccess() = runTest {
        assertEquals(RetentionOutcome.SUCCESS, runRetentionPurge(purger { 2 }, noLog))
    }

    @Test fun transientIoFailureIsRetry() = runTest {
        assertEquals(RetentionOutcome.RETRY, runRetentionPurge(purger { throw IOException("keystore busy") }, noLog))
    }

    @Test fun unexpectedFailureIsFailure() = runTest {
        assertEquals(RetentionOutcome.FAILURE, runRetentionPurge(purger { throw IllegalStateException("boom") }, noLog))
    }

    /** Kurtarılamaz anahtar: arka plan modunda DB silinmez, iş retry ile biter. Gerçek açıcı + sahte DB. */
    @Test fun unrecoverableKeyIsRetryAndNothingIsWiped() = runTest {
        val root = tmp.newFolder()
        val dbFile = File(root, "test.db")
        val keyFile = File(root, DbKeyProvider.FILE_NAME)
        val master = FakeMasterKey()
        val provider = DbKeyProvider(keyFile, master, encryptedDataExists = { dbFile.exists() })
        fun opener() = EncryptedDbOpener(
            dbFile = dbFile,
            keyProvider = provider,
            open = { _ -> dbFile.writeBytes(byteArrayOf(1)); Any() },
            close = { },
            eventLog = noLog,
            ambiguousRetryDelayMs = 1,
        )
        opener().get()
        val wrapped = keyFile.readBytes()
        master.lose() // kesin kayıp: ön planda olsa silinirdi

        val bg = opener()
        val outcome = runRetentionPurge(purger { bg.get(EncryptedDbOpener.OpenMode.BACKGROUND); 0 }, noLog)
        assertEquals(RetentionOutcome.RETRY, outcome)
        assertTrue(dbFile.exists())
        assertTrue(wrapped.contentEquals(keyFile.readBytes()))
        assertEquals(0, master.deleted)
    }

    @Test fun unrecoverableExceptionIsAnIoExceptionSubtype() {
        // runRetentionPurge onu ayrıca yakalar; yine de IOException olduğu için asla FAILURE'a düşmez.
        assertTrue(IOException::class.java.isAssignableFrom(DbKeyUnrecoverableException::class.java))
    }

    @Test fun factoryHandlesOnlyItsWorker() {
        assertTrue(RetentionWorkerFactory.handles(RetentionPurgeWorker::class.java.name))
        assertFalse(RetentionWorkerFactory.handles("com.example.OtherWorker"))
        assertFalse(RetentionWorkerFactory.handles(RetentionPurgeWorker::class.java.simpleName))
    }

    @Test fun maintenanceRunsOncePerProcessAndSchedulesOnlyWhenDbExists() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var purges = 0
        var schedules = 0
        var dbExists = true
        val m = LocalDataMaintenance(
            purge = { purges++; 0 },
            databaseExists = { dbExists },
            scheduleDaily = { schedules++ },
            log = noLog,
            dispatcher = dispatcher,
        )
        assertNotNull(m.start(this))
        assertNull("ikinci çağrı (Activity yeniden oluşturuldu) bir şey yapmamalı", m.start(this))
        advanceUntilIdle()
        assertEquals(1, purges)
        assertEquals(1, schedules)

        // DB yoksa (ör. yalnızca Afetzede modu) WorkManager'a hiç dokunulmaz.
        dbExists = false
        purges = 0
        schedules = 0
        val fresh = LocalDataMaintenance({ purges++; 0 }, { dbExists }, { schedules++ }, noLog, dispatcher)
        fresh.start(this)
        advanceUntilIdle()
        assertEquals(1, purges)
        assertEquals(0, schedules)
    }

    @Test fun maintenanceStillSchedulesWhenPurgeFails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var schedules = 0
        val m = LocalDataMaintenance(
            purge = { throw IOException("keystore busy") },
            databaseExists = { true },
            scheduleDaily = { schedules++ },
            log = noLog,
            dispatcher = dispatcher,
        )
        m.start(this)
        advanceUntilIdle()
        assertEquals(1, schedules)
    }
}
