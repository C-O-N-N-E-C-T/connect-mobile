package com.connect.mobile.sos.broadcast

import com.connect.mobile.sos.AdvertisingError
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** OSP-88 (K5, tasarım §4.6.3–4.6.4, §12.3 Q5): hata eşlemesi ve yeniden deneme merdiveni. */
class RetryPolicyTest {
    private fun map(f: BleFailure) = RetryPolicy.map(f)
    private fun status(s: BleStatus) = RetryPolicy.map(BleFailure.Status(s))

    @Test fun noAdapterIsPermanentNotSupported() {
        assertEquals(AdvertisingError.NOT_SUPPORTED, map(BleFailure.NoAdapter))
        assertEquals(ErrorClass.PERMANENT, RetryPolicy.classify(map(BleFailure.NoAdapter)))
    }

    @Test fun radioNotOnIsBluetoothOffWaitingForRadio() {
        assertEquals(AdvertisingError.BLUETOOTH_OFF, map(BleFailure.RadioNotOn))
        assertEquals(ErrorClass.WAIT_FOR_RADIO, RetryPolicy.classify(AdvertisingError.BLUETOOTH_OFF))
    }

    @Test fun permissionDeniedIsPermissionMissing() {
        assertEquals(AdvertisingError.PERMISSION_MISSING, map(BleFailure.PermissionDenied))
        assertEquals(ErrorClass.PERMISSION, RetryPolicy.classify(AdvertisingError.PERMISSION_MISSING))
    }

    @Test fun nullAdvertiserWhileRadioOnIsTransientInternalError() {
        assertEquals(AdvertisingError.INTERNAL_ERROR, map(BleFailure.NoAdvertiser))
        assertEquals(ErrorClass.TRANSIENT, RetryPolicy.classify(map(BleFailure.NoAdvertiser)))
    }

    /** Review R4: Android'in IAE'si geçicidir (merdiven); gerçek boyut aşımını yayıncı kendisi yakalar. */
    @Test fun illegalArgumentIsTransientInternalError() {
        assertEquals(AdvertisingError.INTERNAL_ERROR, map(BleFailure.IllegalArgument))
        assertEquals(ErrorClass.TRANSIENT, RetryPolicy.classify(map(BleFailure.IllegalArgument)))
        assertEquals(5_000L, RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 1))
    }

    /** K5: geri çağrının DATA_TOO_LARGE durumu kalıcı kalır (yalnızca eşzamanlı IAE geçicidir). */
    @Test fun dataTooLargeStatusStaysPermanent() {
        assertEquals(ErrorClass.PERMANENT, RetryPolicy.classify(status(BleStatus.DATA_TOO_LARGE)))
    }

    @Test fun illegalStateIsBluetoothOff() {
        assertEquals(AdvertisingError.BLUETOOTH_OFF, map(BleFailure.IllegalState))
    }

    @Test fun otherRuntimeExceptionIsInternalError() {
        assertEquals(AdvertisingError.INTERNAL_ERROR, map(BleFailure.Other))
    }

    @Test fun watchdogIsInternalError() {
        assertEquals(AdvertisingError.INTERNAL_ERROR, map(BleFailure.Watchdog))
    }

    @Test fun statusCodesMapAsTable() {
        assertEquals(AdvertisingError.DATA_TOO_LARGE, status(BleStatus.DATA_TOO_LARGE))
        assertEquals(AdvertisingError.TOO_MANY_ADVERTISERS, status(BleStatus.TOO_MANY_ADVERTISERS))
        assertEquals(AdvertisingError.INTERNAL_ERROR, status(BleStatus.ALREADY_STARTED))
        assertEquals(AdvertisingError.INTERNAL_ERROR, status(BleStatus.INTERNAL_ERROR))
        assertEquals(AdvertisingError.NOT_SUPPORTED, status(BleStatus.FEATURE_UNSUPPORTED))
        assertEquals(AdvertisingError.INTERNAL_ERROR, status(BleStatus.UNKNOWN))
    }

    @Test fun classesAsTable() {
        assertEquals(ErrorClass.TRANSIENT, RetryPolicy.classify(AdvertisingError.TOO_MANY_ADVERTISERS))
        assertEquals(ErrorClass.TRANSIENT, RetryPolicy.classify(AdvertisingError.INTERNAL_ERROR))
        assertEquals(ErrorClass.PERMANENT, RetryPolicy.classify(AdvertisingError.NOT_SUPPORTED))
        assertEquals(ErrorClass.PERMANENT, RetryPolicy.classify(AdvertisingError.DATA_TOO_LARGE))
    }

    @Test fun ladderIs5s15s60sThenNull() {
        assertArrayEquals(longArrayOf(5_000, 15_000, 60_000), RetryPolicy.LADDER_MS)
        assertEquals(5_000L, RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 1))
        assertEquals(15_000L, RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 2))
        assertEquals(60_000L, RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 3))
        assertNull(RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 4))
        assertNull(RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, 0))
    }

    @Test fun permissionHasNoLadder() {
        (0..5).forEach { assertNull(RetryPolicy.ladderDelayMs(ErrorClass.PERMISSION, it)) }
    }

    @Test fun permanentNeverRetries() {
        (0..5).forEach { assertNull(RetryPolicy.ladderDelayMs(ErrorClass.PERMANENT, it)) }
        (0..5).forEach { assertNull(RetryPolicy.ladderDelayMs(ErrorClass.WAIT_FOR_RADIO, it)) }
    }
}
