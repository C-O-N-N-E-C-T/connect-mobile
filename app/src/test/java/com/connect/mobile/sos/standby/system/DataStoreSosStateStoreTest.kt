package com.connect.mobile.sos.standby.system

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.standby.PersistedSos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** OSP-87 (#4): gerçek DataStore geçici dosyada; tüm alanların gidiş-dönüşü, sınırlı okuma ve D17 kısma. */
class DataStoreSosStateStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "${DataStoreSosStateStore.FILE_NAME}.preferences_pb")

    private val full = PersistedSos(
        schemaVersion = PersistedSos.SCHEMA_VERSION,
        kind = PersistedSos.Kind.COUNTDOWN,
        standbyEnabled = true,
        countdownSource = TriggerSource.NOTIFICATION,
        countdownDeadlineElapsedMs = 123_456L,
        countdownBootCount = 7,
        sessionId = 0xFFFF_FFFFL,
        seq = 65_535,
        startedAtEpochMs = 1_764_400_000_000L,
        countdownDurationMs = 50_000L,
        batteryExemptBaseline = true,
    )

    /** DataStore aynı dosya için tek etkin örnek ister: her blok kendi kapsamını kapatır. */
    private suspend fun <T> withStore(
        produceFile: () -> File = ::file,
        block: suspend (DataStoreSosStateStore) -> T,
    ): T {
        val job = Job()
        try {
            return block(DataStoreSosStateStore(produceFile, scope = CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun emptyStoreReadsNull() = runTest {
        withStore {
            assertNull(it.read())
            assertNull(it.readBlocking(1_000))
        }
    }

    @Test fun allFieldsRoundTrip() = runTest {
        withStore { it.write(full) }
        withStore {
            assertEquals(full, it.read())
            assertEquals(full, it.readBlocking(5_000))
        }
    }

    @Test fun nullFieldsAreRemovedOnRewrite() = runTest {
        val off = PersistedSos(
            schemaVersion = PersistedSos.SCHEMA_VERSION, kind = PersistedSos.Kind.OFF, standbyEnabled = false,
            countdownSource = null, countdownDeadlineElapsedMs = null, countdownBootCount = null,
            sessionId = null, seq = null, startedAtEpochMs = null, countdownDurationMs = null,
            batteryExemptBaseline = null,
        )
        withStore {
            it.write(full)
            it.write(off)
            // Kayıt null ayar taşır: kayıtlı ayar korunur.
            assertEquals(off.copy(countdownDurationMs = 50_000L), it.read())
        }
    }

    @Test fun readBlockingTimesOutThenLateReadReturnsRecord() = runTest {
        withStore { it.write(full) }
        withStore(produceFile = { Thread.sleep(1_500); file() }) {
            val started = System.nanoTime()
            assertNull(it.readBlocking(300))
            val waitedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("readBlocking $waitedMs ms sürdü", waitedMs < 1_200)
            assertEquals(full, it.read())
        }
    }

    @Test fun corruptFileReadsNull() = runTest {
        file().writeBytes(byteArrayOf(0x7F, 0x00, 0x13, 0x37, 0x42))
        withStore { assertNull(it.read()) }
    }

    @Test fun unknownKindOrSourceReadsAsUnusable() = runTest {
        // Başka bir sürümün yazdığı tanınmayan değerler: tür → kayıt yok; kaynak → null (geri yükleme Off yapar).
        rawEdit {
            it[stringPreferencesKey("kind")] = "FUTURE_KIND"
            it[intPreferencesKey("schema_version")] = PersistedSos.SCHEMA_VERSION
        }
        withStore { assertNull(it.read()) }
        rawEdit {
            it[stringPreferencesKey("kind")] = "COUNTDOWN"
            it[stringPreferencesKey("countdown_source")] = "FUTURE_SOURCE"
        }
        withStore { assertNull(it.read()?.countdownSource) }
    }

    private suspend fun rawEdit(block: (MutablePreferences) -> Unit) {
        val job = Job()
        try {
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job), produceFile = ::file)
                .edit(block)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun countdownSettingIsClampedTo30To60Seconds() = runTest {
        withStore {
            assertEquals(45_000L, it.countdownMs())
            it.setCountdownMs(10_000L)
            assertEquals(30_000L, it.countdownMs())
            it.setCountdownMs(90_000L)
            assertEquals(60_000L, it.countdownMs())
            it.setCountdownMs(35_000L)
            assertEquals(35_000L, it.countdownMs())
        }
        // Yeni süreç: ayar ilk okumayla önbelleğe gelir.
        withStore {
            assertEquals(45_000L, it.countdownMs())
            it.readBlocking(5_000)
            assertEquals(35_000L, it.countdownMs())
        }
    }
}
