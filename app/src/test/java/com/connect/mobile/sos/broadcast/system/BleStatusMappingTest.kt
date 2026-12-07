package com.connect.mobile.sos.broadcast.system

import android.bluetooth.le.AdvertisingSetCallback
import com.connect.mobile.sos.broadcast.BleStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-88 (tasarım §4.6.3): `AdvertisingSetCallback` kodları → [BleStatus] (yalnızca gömülü sabitler). */
class BleStatusMappingTest {
    @Test fun androidCodesMapAsTable() {
        assertEquals(BleStatus.SUCCESS, bleStatusOf(AdvertisingSetCallback.ADVERTISE_SUCCESS))
        assertEquals(BleStatus.DATA_TOO_LARGE, bleStatusOf(AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE))
        assertEquals(BleStatus.TOO_MANY_ADVERTISERS, bleStatusOf(AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS))
        assertEquals(BleStatus.ALREADY_STARTED, bleStatusOf(AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED))
        assertEquals(BleStatus.INTERNAL_ERROR, bleStatusOf(AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR))
        assertEquals(BleStatus.FEATURE_UNSUPPORTED, bleStatusOf(AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED))
    }

    @Test fun androidConstantValuesAreTheDocumentedOnes() {
        assertEquals(0, AdvertisingSetCallback.ADVERTISE_SUCCESS)
        assertEquals(1, AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE)
        assertEquals(2, AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS)
        assertEquals(3, AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED)
        assertEquals(4, AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
        assertEquals(5, AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED)
    }

    @Test fun unknownCodeIsUnknown() {
        assertEquals(BleStatus.UNKNOWN, bleStatusOf(18))
        assertEquals(BleStatus.UNKNOWN, bleStatusOf(-1))
    }
}
