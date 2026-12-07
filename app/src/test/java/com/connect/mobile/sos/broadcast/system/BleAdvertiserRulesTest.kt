package com.connect.mobile.sos.broadcast.system

import com.connect.mobile.sos.broadcast.BleFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-88 review R11: AndroidBleAdvertiser'ın saf kuralları (Q5, izin ön denetimi, istisna eşlemesi, kuşak tablosu). */
class BleAdvertiserRulesTest {
    private val reads = mutableListOf<String>()

    private fun preflight(
        adapter: () -> Boolean = { true },
        radio: List<Boolean> = listOf(true),
        permission: Boolean = true,
        advertiser: () -> Boolean = { true },
    ): BleFailure? {
        val radioReads = ArrayDeque(radio)
        return startPreflight(
            adapterPresent = { reads += "adapter"; adapter() },
            radioOn = { reads += "radio"; if (radioReads.size > 1) radioReads.removeFirst() else radioReads.first() },
            permissionGranted = { reads += "permission"; permission },
            advertiserPresent = { reads += "advertiser"; advertiser() },
        )
    }

    @Test fun allChecksPassGivesNoFailureInOrder() {
        assertNull(preflight())
        assertEquals(listOf("adapter", "radio", "permission", "advertiser"), reads)
    }

    @Test fun noAdapterIsNoAdapterAndNothingElseIsRead() {
        assertEquals(BleFailure.NoAdapter, preflight(adapter = { false }))
        assertEquals(listOf("adapter"), reads)
    }

    @Test fun adapterLookupThrowingIsOther() {
        assertEquals(BleFailure.Other, preflight(adapter = { throw IllegalStateException("binder") }))
    }

    @Test fun radioOffIsRadioNotOn() {
        assertEquals(BleFailure.RadioNotOn, preflight(radio = listOf(false)))
    }

    @Test fun missingPermissionIsCheckedBeforeTheAdvertiserIsRead() {
        assertEquals(BleFailure.PermissionDenied, preflight(permission = false))
        assertFalse("advertiser" in reads)
    }

    @Test fun securityExceptionReadingTheAdvertiserIsPermissionDenied() {
        assertEquals(BleFailure.PermissionDenied, preflight(advertiser = { throw SecurityException("no BLUETOOTH_ADVERTISE") }))
    }

    /** Q5: radyo açıkken null yayıncı geçicidir; radyo yeniden okunur. */
    @Test fun nullAdvertiserWhileRadioStillOnIsNoAdvertiser() {
        assertEquals(BleFailure.NoAdvertiser, preflight(advertiser = { false }, radio = listOf(true, true)))
        assertEquals(2, reads.count { it == "radio" })
    }

    @Test fun nullAdvertiserAfterRadioWentOffIsRadioNotOn() {
        assertEquals(BleFailure.RadioNotOn, preflight(advertiser = { false }, radio = listOf(true, false)))
    }

    @Test fun advertiserReadThrowingOtherwiseCountsAsNull() {
        assertEquals(BleFailure.NoAdvertiser, preflight(advertiser = { throw IllegalStateException("not ready") }))
    }

    @Test fun sdkExceptionsMapAsTable() {
        assertEquals(BleFailure.PermissionDenied, bleFailureOf(SecurityException()))
        assertEquals(BleFailure.IllegalArgument, bleFailureOf(IllegalArgumentException("Legacy advertising data too big")))
        assertEquals(BleFailure.IllegalState, bleFailureOf(IllegalStateException("BT Adapter is not turned ON")))
        assertEquals(BleFailure.Other, bleFailureOf(UnsupportedOperationException()))
        assertEquals(BleFailure.Other, bleFailureOf(NullPointerException()))
    }

    @Test fun generationTableKeepsStoppedEntriesUntilPruned() {
        val table = GenerationTable<String>()
        (1..16).forEach { table.put(it, "cb$it") }
        // Durdurulan kuşağın kaydı hâlâ var (geç başarı yeniden durdurulabilir).
        assertEquals("cb1", table[1])
        table.put(17, "cb17")
        assertEquals("cb1", table[1])
        table.put(18, "cb18")
        assertNull(table[1])
        assertEquals("cb2", table[2])
        assertEquals((2..18).toSet(), table.generations)
        assertEquals(GenerationTable.KEEP_GENERATIONS, 16)
    }

    @Test fun generationTableRemovesOnlyTheSameCallback() {
        val table = GenerationTable<String>()
        table.put(3, "new")
        table.remove(3, "old")
        assertEquals("new", table[3])
        table.remove(3, "new")
        assertNull(table[3])
        assertTrue(table.generations.isEmpty())
    }
}
