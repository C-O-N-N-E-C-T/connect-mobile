package com.connect.mobile.mode

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** OSP-84 (#1): kalıcı mod deposu (gerçek DataStore, geçici dosya). */
class DataStoreAppModeStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, DataStoreAppModeStore.FILE_NAME)

    /** DataStore aynı dosya için tek etkin örnek ister: her blok kendi kapsamını kapatır. */
    private suspend fun <T> withStore(block: suspend (DataStoreAppModeStore) -> T): T {
        val job = Job()
        try {
            return block(DataStoreAppModeStore.create(produceFile = { file() }, scope = CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun emptyStoreReadsNull() = runTest {
        withStore { assertNull(it.read()) }
    }

    @Test fun modeSurvivesReopenAndClearRemovesIt() = runTest {
        withStore { it.write(AppMode.RESCUER) }
        withStore { assertEquals(AppMode.RESCUER, it.read()) }
        withStore {
            it.write(AppMode.VICTIM)
            assertEquals(AppMode.VICTIM, it.read())
            it.clear()
        }
        withStore { assertNull(it.read()) }
    }

    @Test fun unknownStoredValueReadsNull() = runTest {
        val job = Job()
        val raw = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { file() })
        raw.edit { it[DataStoreAppModeStore.MODE] = "COORDINATOR" }
        job.cancelAndJoin()
        withStore { assertNull(it.read()) }
    }

    @Test fun corruptFileIsReplacedInsteadOfCrashing() = runTest {
        file().writeBytes(byteArrayOf(0x00, 0x7F, 0x13, 0x37, 0x42))
        withStore {
            assertNull(it.read())
            it.write(AppMode.VICTIM)
            assertEquals(AppMode.VICTIM, it.read())
        }
    }
}
