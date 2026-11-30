package com.connect.mobile.readiness

import com.connect.mobile.readiness.ReadinessPermissions.ACCESS_FINE_LOCATION
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_CONNECT
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_RUNTIME
import com.connect.mobile.readiness.ReadinessPermissions.POST_NOTIFICATIONS
import com.connect.mobile.readiness.ReadinessTestFacts.HEALTHY_BLUETOOTH
import com.connect.mobile.readiness.ReadinessTestFacts.radio
import com.connect.mobile.readiness.ReadinessTestFacts.ready
import com.connect.mobile.readiness.ReadinessTestFacts.without
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-86 (#3): nöbet kapısı (tasarım §3.3, Karar 1–3). */
class StandbyGateTest {
    private fun user(facts: ReadinessFacts) = StandbyGate.check(facts, GatePurpose.USER_START)
    private fun service(facts: ReadinessFacts) = StandbyGate.check(facts, GatePurpose.SERVICE_START)
    private fun blocked(vararg ids: ReadinessItemId) = GateResult.Blocked(ids.toSet())

    // 1
    @Test fun allReadyIsAllowedOnEveryApi() {
        for (sdk in listOf(26, 30, 31, 34, 37)) {
            assertEquals("API $sdk", GateResult.Allowed, user(ready(sdk)))
            assertEquals("API $sdk", GateResult.Allowed, service(ready(sdk)))
        }
    }

    // 2
    @Test fun missingBluetoothPermissionBlocksBothPurposes() {
        for (sdk in listOf(31, 34, 37)) {
            val facts = ready(sdk).without(*BLUETOOTH_RUNTIME.toTypedArray())
            assertEquals(blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS), user(facts))
            assertEquals(blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS), service(facts))
        }
        // Tek bir eksik izin de yeter.
        assertEquals(blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS), service(ready(34).without(BLUETOOTH_CONNECT)))
    }

    // 3
    @Test fun radioOffBlocksOnlyUserStart() {
        val facts = ready(34).radio(RadioState.OFF)
        assertEquals(blocked(ReadinessItemId.BLUETOOTH_RADIO), user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    // 4
    @Test fun advisoryItemsNeverBlock() {
        val facts = ready(34).copy(
            notificationListenerEnabled = false,
            canUseFullScreenIntent = false,
            ignoringBatteryOptimizations = false,
            hibernation = HibernationFact.API_31,
        )
        assertEquals(GateResult.Allowed, user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    @Test fun missingLocationOnApi30NeverBlocks() {
        val facts = ready(30).without(ACCESS_FINE_LOCATION).copy(notificationListenerEnabled = false)
        assertEquals(GateResult.Allowed, user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    // 5
    @Test fun unsupportedAdvertiserBlocksOnlyUserStart() {
        val cases = listOf(
            ready().radio(RadioState.NO_ADAPTER),
            ready().copy(bluetooth = HEALTHY_BLUETOOTH.copy(hasLeFeature = false)),
            ready().copy(bluetooth = HEALTHY_BLUETOOTH.copy(advertiserPresent = false)),
        )
        for (facts in cases) {
            assertEquals(blocked(ReadinessItemId.BLE_ADVERTISER), user(facts))
            assertEquals(GateResult.Allowed, service(facts))
        }
    }

    @Test fun uncertainAndUnknownAdvertiserAreAllowed() {
        val uncertain = ready().copy(bluetooth = HEALTHY_BLUETOOTH.copy(multipleAdvertisementSupported = false))
        assertEquals(GateResult.Allowed, user(uncertain))
        // Radyo okunamadı: radyo ve yayıncı UNKNOWN, ikisi de engellemez.
        assertEquals(GateResult.Allowed, user(ready().radio(RadioState.UNKNOWN)))
    }

    // 6
    @Test fun notificationsOffBlocksOnlyUserStart() {
        val facts = ready(34).without(POST_NOTIFICATIONS).copy(notificationsEnabled = false)
        assertEquals(blocked(ReadinessItemId.NOTIFICATIONS), user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    // D1
    @Test fun mutedSosChannelBlocksOnlyUserStart() {
        val facts = ready(34).copy(sosAlertChannelBlocked = true)
        assertEquals(blocked(ReadinessItemId.NOTIFICATIONS), user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    @Test fun unreadableNotificationsDoNotBlock() {
        val facts = ready(34).copy(notificationsEnabled = null, sosAlertChannelBlocked = null)
        assertEquals(GateResult.Allowed, user(facts))
        assertEquals(GateResult.Allowed, service(facts))
    }

    // 7
    @Test fun severalMissingItemsAreAllReported() {
        val facts = ready(34)
            .without(*BLUETOOTH_RUNTIME.toTypedArray())
            .radio(RadioState.OFF)
            .copy(notificationsEnabled = false, ignoringBatteryOptimizations = false)
        assertEquals(
            blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS, ReadinessItemId.BLUETOOTH_RADIO, ReadinessItemId.NOTIFICATIONS),
            user(facts),
        )
        assertEquals(blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS), service(facts))
    }

    @Test fun standbyReadinessUsesAFreshSnapshotEveryCall() {
        var facts = ready(34)
        val probe = object : ReadinessProbe {
            override fun snapshot() = facts
            override suspend fun unusedAppRestrictions() = HibernationFact.DISABLED
        }
        val readiness = StandbyReadiness(probe)
        assertEquals(GateResult.Allowed, readiness.check(GatePurpose.SERVICE_START))
        facts = facts.without(BLUETOOTH_CONNECT)
        assertEquals(blocked(ReadinessItemId.BLUETOOTH_PERMISSIONS), readiness.check(GatePurpose.SERVICE_START))
    }
}
