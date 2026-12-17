package com.connect.mobile.relay.system

import com.connect.mobile.readiness.ReadinessPermissions
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-102 (S6-3): servis izin ön denetiminin istediği izinler (POST_NOTIFICATIONS bilerek yok). */
class RelayServiceGateTest {
    @Test fun android12AndLaterNeedTheNearbyDevicesPermissions() {
        assertEquals(ReadinessPermissions.BLUETOOTH_RUNTIME, RelayServiceGate.requiredPermissions(31))
        assertEquals(ReadinessPermissions.BLUETOOTH_RUNTIME, RelayServiceGate.requiredPermissions(37))
    }

    @Test fun android11AndEarlierNeedFineLocation() {
        assertEquals(listOf(ReadinessPermissions.ACCESS_FINE_LOCATION), RelayServiceGate.requiredPermissions(30))
        assertEquals(listOf(ReadinessPermissions.ACCESS_FINE_LOCATION), RelayServiceGate.requiredPermissions(26))
    }
}
