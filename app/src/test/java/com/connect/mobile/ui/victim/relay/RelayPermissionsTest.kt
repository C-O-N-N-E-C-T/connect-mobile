package com.connect.mobile.ui.victim.relay

import com.connect.mobile.readiness.ReadinessPermissions.ACCESS_FINE_LOCATION
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_ADVERTISE
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_CONNECT
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_SCAN
import com.connect.mobile.readiness.ReadinessPermissions.POST_NOTIFICATIONS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-104 (S6-5, Jira madde 7): API düzeyine göre aktarıcı izinleri. */
class RelayPermissionsTest {

    @Test fun api30AndBelowNeedsFineLocationOnly() {
        assertEquals(listOf(ACCESS_FINE_LOCATION), RelayPermissions.required(26))
        assertEquals(listOf(ACCESS_FINE_LOCATION), RelayPermissions.required(30))
    }

    @Test fun api31And32NeedBluetoothRuntime() {
        val bt = listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        assertEquals(bt, RelayPermissions.required(31))
        assertEquals(bt, RelayPermissions.required(32))
    }

    @Test fun api33PlusAddsNotifications() {
        assertEquals(
            listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_SCAN, BLUETOOTH_CONNECT, POST_NOTIFICATIONS),
            RelayPermissions.required(33),
        )
    }

    @Test fun missingKeepsRequestOrder() {
        assertEquals(
            listOf(BLUETOOTH_SCAN, POST_NOTIFICATIONS),
            RelayPermissions.missing(34, setOf(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT)),
        )
    }

    /** İnceleme (Kerem, A8): geri tuşu / ilk istek / ikinci ret ayrımı. */
    @Test fun permanentDenialTruthTable() {
        // Sistem yine soracak: hiçbir durumda kalıcı değil.
        assertFalse(RelayPermissions.isPermanentlyDenied(rationaleBefore = false, rationaleAfter = true, askedBefore = false))
        assertFalse(RelayPermissions.isPermanentlyDenied(rationaleBefore = true, rationaleAfter = true, askedBefore = true))
        // İlk istek geri tuşuyla kapatıldı: kalıcı değil.
        assertFalse(RelayPermissions.isPermanentlyDenied(rationaleBefore = false, rationaleAfter = false, askedBefore = false))
        // İkinci ret: kalıcı.
        assertTrue(RelayPermissions.isPermanentlyDenied(rationaleBefore = true, rationaleAfter = false, askedBefore = false))
        // Daha önce istendi, sistem artık diyalog göstermiyor: kalıcı.
        assertTrue(RelayPermissions.isPermanentlyDenied(rationaleBefore = false, rationaleAfter = false, askedBefore = true))
    }

    /** İnceleme (Kerem): yalnız bildirim izni eksikse ayrı metin. */
    @Test fun onlyNotificationsMissing() {
        assertTrue(RelayPermissions.onlyNotificationsMissing(listOf(POST_NOTIFICATIONS)))
        assertFalse(RelayPermissions.onlyNotificationsMissing(listOf(BLUETOOTH_SCAN, POST_NOTIFICATIONS)))
        assertFalse(RelayPermissions.onlyNotificationsMissing(listOf(BLUETOOTH_SCAN)))
        assertFalse(RelayPermissions.onlyNotificationsMissing(emptyList()))
    }
}
