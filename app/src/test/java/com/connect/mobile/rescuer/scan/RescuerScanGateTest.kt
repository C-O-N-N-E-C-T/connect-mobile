package com.connect.mobile.rescuer.scan

import com.connect.mobile.readiness.ReadinessPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-89: Android sürümüne göre izin ve hazırlık kapısı ([RescuerScanGate]) testleri.
 */
class RescuerScanGateTest {

    @Test
    fun api31PlusRequiresBluetoothScanAndConnectAndIgnoresLocationToggle() {
        assertEquals(
            listOf(ReadinessPermissions.BLUETOOTH_SCAN, ReadinessPermissions.BLUETOOTH_CONNECT),
            RescuerScanGate.requiredPermissions(34),
        )

        val facts = RescuerScanFacts(
            sdkInt = 34,
            grantedPermissions = setOf(
                ReadinessPermissions.BLUETOOTH_SCAN,
                ReadinessPermissions.BLUETOOTH_CONNECT,
            ),
            hasBleFeature = true,
            bluetoothEnabled = true,
            locationEnabled = false,
        )
        assertEquals(RescuerScanGateResult.Allowed, RescuerScanGate.check(facts, ScanGatePurpose.USER_START))

        val missingConnect = facts.copy(grantedPermissions = setOf(ReadinessPermissions.BLUETOOTH_SCAN))
        val blocked = RescuerScanGate.check(missingConnect, ScanGatePurpose.SERVICE_START)
        assertEquals(
            RescuerScanGateResult.Blocked(
                RescuerScanError.PERMISSION_MISSING,
                listOf(ReadinessPermissions.BLUETOOTH_CONNECT),
            ),
            blocked,
        )

        val toRequest = RescuerScanGate.requestablePermissions(33, setOf(ReadinessPermissions.BLUETOOTH_SCAN))
        assertEquals(
            listOf(ReadinessPermissions.BLUETOOTH_CONNECT, ReadinessPermissions.POST_NOTIFICATIONS),
            toRequest,
        )
    }

    @Test
    fun legacyApi26To30RequiresFineLocationAndLocationServiceOnUserStart() {
        assertEquals(
            listOf(ReadinessPermissions.ACCESS_FINE_LOCATION),
            RescuerScanGate.requiredPermissions(29),
        )

        val missingLocationPerm = RescuerScanFacts(
            sdkInt = 29,
            grantedPermissions = emptySet(),
            hasBleFeature = true,
            bluetoothEnabled = true,
            locationEnabled = true,
        )
        assertEquals(
            RescuerScanGateResult.Blocked(
                RescuerScanError.PERMISSION_MISSING,
                listOf(ReadinessPermissions.ACCESS_FINE_LOCATION),
            ),
            RescuerScanGate.check(missingLocationPerm, ScanGatePurpose.USER_START),
        )

        val locationOff = missingLocationPerm.copy(
            grantedPermissions = setOf(ReadinessPermissions.ACCESS_FINE_LOCATION),
            locationEnabled = false,
        )
        assertEquals(
            RescuerScanGateResult.Blocked(RescuerScanError.LOCATION_OFF),
            RescuerScanGate.check(locationOff, ScanGatePurpose.USER_START),
        )

        // SERVICE_START geçici olarak radyo/konum kapalıyken durmaz, sadece izin/BLE donanımını denetler.
        assertEquals(
            RescuerScanGateResult.Allowed,
            RescuerScanGate.check(locationOff.copy(bluetoothEnabled = false), ScanGatePurpose.SERVICE_START),
        )
    }

    @Test
    fun missingBleFeatureBlocksBothPurposes() {
        val noBle = RescuerScanFacts(
            sdkInt = 36,
            grantedPermissions = setOf(
                ReadinessPermissions.BLUETOOTH_SCAN,
                ReadinessPermissions.BLUETOOTH_CONNECT,
            ),
            hasBleFeature = false,
            bluetoothEnabled = true,
            locationEnabled = true,
        )
        assertTrue(RescuerScanGate.check(noBle, ScanGatePurpose.USER_START) is RescuerScanGateResult.Blocked)
        assertEquals(
            RescuerScanGateResult.Blocked(RescuerScanError.SCANNER_UNAVAILABLE),
            RescuerScanGate.check(noBle, ScanGatePurpose.SERVICE_START),
        )
    }
}
