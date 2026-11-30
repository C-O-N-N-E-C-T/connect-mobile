package com.connect.mobile.readiness

import androidx.core.content.UnusedAppRestrictionsConstants
import com.connect.mobile.ui.sos.SosAlertNotifier
import com.connect.mobile.readiness.ReadinessPermissions.ACCESS_FINE_LOCATION
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_ADVERTISE
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_CONNECT
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_RUNTIME
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_SCAN
import com.connect.mobile.readiness.ReadinessPermissions.POST_NOTIFICATIONS
import com.connect.mobile.readiness.ReadinessTestFacts.radio
import com.connect.mobile.readiness.ReadinessTestFacts.ready
import com.connect.mobile.readiness.ReadinessTestFacts.without
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-86 (#3): madde tablosu kuralları (tasarım §2, §6.1). */
class ReadinessEvaluatorTest {
    private fun eval(facts: ReadinessFacts, denied: Set<String> = emptySet()) =
        ReadinessEvaluator.evaluate(facts, denied)

    private fun item(facts: ReadinessFacts, id: ReadinessItemId, denied: Set<String> = emptySet()) =
        eval(facts, denied).item(id)

    private fun settings(target: SettingsTarget) = ReadinessAction.OpenSettings(target)

    private val both = setOf(GatePurpose.USER_START, GatePurpose.SERVICE_START)
    private val userOnly = setOf(GatePurpose.USER_START)

    // 1
    @Test fun bluetoothPermissionsAreInstallTimeBeforeApi31() {
        val item = item(ready(30).without(*BLUETOOTH_RUNTIME.toTypedArray()), ReadinessItemId.BLUETOOTH_PERMISSIONS)
        assertEquals(ReadinessStatus.READY, item.status)
        assertEquals(ItemDetail.INSTALL_TIME, item.detail)
        assertEquals(ReadinessAction.None, item.action)
        assertTrue(item.blocks.isEmpty())
    }

    @Test fun bluetoothPermissionsMissingOnApi31And37RequestAllThree() {
        for (sdk in listOf(31, 37)) {
            val item = item(ready(sdk).without(*BLUETOOTH_RUNTIME.toTypedArray()), ReadinessItemId.BLUETOOTH_PERMISSIONS)
            assertEquals(ReadinessStatus.MISSING, item.status)
            assertEquals(ReadinessAction.RequestPermissions(BLUETOOTH_RUNTIME), item.action)
            assertEquals(3, (item.action as ReadinessAction.RequestPermissions).permissions.size)
            assertEquals(both, item.blocks)
            assertTrue(item.required)
        }
    }

    // 2
    @Test fun missingScanAloneIsMissingAndRequestsAllThree() {
        val item = item(ready(34).without(BLUETOOTH_SCAN), ReadinessItemId.BLUETOOTH_PERMISSIONS)
        assertEquals(ReadinessStatus.MISSING, item.status)
        assertEquals(ReadinessAction.RequestPermissions(listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_SCAN, BLUETOOTH_CONNECT)), item.action)
    }

    @Test fun permanentlyDeniedBluetoothOpensAppDetails() {
        val item = item(ready(34).without(BLUETOOTH_SCAN), ReadinessItemId.BLUETOOTH_PERMISSIONS, setOf(BLUETOOTH_SCAN))
        assertEquals(settings(SettingsTarget.APP_DETAILS), item.action)
    }

    @Test fun grantedBluetoothIsReadyAndStillRequired() {
        val item = item(ready(34), ReadinessItemId.BLUETOOTH_PERMISSIONS)
        assertEquals(ReadinessStatus.READY, item.status)
        assertTrue(item.blocks.isEmpty())
        assertTrue(item.required)
    }

    // 3
    @Test fun radioOffWithConnectRequestsEnable() {
        val item = item(ready(34).radio(RadioState.OFF), ReadinessItemId.BLUETOOTH_RADIO)
        assertEquals(ReadinessStatus.MISSING, item.status)
        assertEquals(userOnly, item.blocks)
        assertEquals(settings(SettingsTarget.BLUETOOTH_ENABLE_REQUEST), item.action)
    }

    @Test fun radioOffWithoutConnectOpensBluetoothSettings() {
        val item = item(ready(34).radio(RadioState.OFF).without(BLUETOOTH_CONNECT), ReadinessItemId.BLUETOOTH_RADIO)
        assertEquals(settings(SettingsTarget.BLUETOOTH_SETTINGS), item.action)
    }

    @Test fun radioOffBeforeApi31RequestsEnableWithoutRuntimeConnect() {
        val item = item(ready(30).radio(RadioState.OFF).without(BLUETOOTH_CONNECT), ReadinessItemId.BLUETOOTH_RADIO)
        assertEquals(settings(SettingsTarget.BLUETOOTH_ENABLE_REQUEST), item.action)
    }

    @Test fun radioTransitionsAreMissing() {
        for (state in listOf(RadioState.TURNING_ON, RadioState.TURNING_OFF)) {
            assertEquals(ReadinessStatus.MISSING, item(ready().radio(state), ReadinessItemId.BLUETOOTH_RADIO).status)
        }
    }

    @Test fun unreadableRadioIsUnknownAndDoesNotBlock() {
        val report = eval(ready().radio(RadioState.UNKNOWN))
        assertEquals(ReadinessStatus.UNKNOWN, report.item(ReadinessItemId.BLUETOOTH_RADIO).status)
        assertTrue(report.item(ReadinessItemId.BLUETOOTH_RADIO).blocks.isEmpty())
        assertEquals(ReadinessStatus.UNKNOWN, report.item(ReadinessItemId.BLE_ADVERTISER).status)
    }

    // 4
    @Test fun noAdapterMakesRadioNotApplicableAndAdvertiserUnsupported() {
        val report = eval(ready().radio(RadioState.NO_ADAPTER))
        val radio = report.item(ReadinessItemId.BLUETOOTH_RADIO)
        assertEquals(ReadinessStatus.NOT_APPLICABLE, radio.status)
        assertEquals(ItemDetail.NO_ADAPTER, radio.detail)
        assertTrue(radio.blocks.isEmpty())
        val adv = report.item(ReadinessItemId.BLE_ADVERTISER)
        assertEquals(ReadinessStatus.WARNING, adv.status)
        assertEquals(ItemDetail.ADVERTISER_UNSUPPORTED, adv.detail)
        assertEquals(userOnly, adv.blocks)
    }

    @Test fun noLeFeatureIsUnsupported() {
        val facts = ready().copy(bluetooth = ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(hasLeFeature = false))
        val adv = item(facts, ReadinessItemId.BLE_ADVERTISER)
        assertEquals(ReadinessStatus.WARNING, adv.status)
        assertEquals(ItemDetail.ADVERTISER_UNSUPPORTED, adv.detail)
        assertEquals(userOnly, adv.blocks)
    }

    // 5
    @Test fun advertiserIsUnknownWhileRadioIsNotOn() {
        for (state in listOf(RadioState.OFF, RadioState.TURNING_ON)) {
            val adv = item(ready().radio(state), ReadinessItemId.BLE_ADVERTISER)
            assertEquals(ReadinessStatus.UNKNOWN, adv.status)
            assertEquals(ItemDetail.RADIO_OFF, adv.detail)
            assertTrue(adv.blocks.isEmpty())
        }
    }

    @Test fun radioOnWithoutAdvertiserIsUnsupported() {
        val facts = ready().copy(bluetooth = ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(advertiserPresent = false))
        val adv = item(facts, ReadinessItemId.BLE_ADVERTISER)
        assertEquals(ReadinessStatus.WARNING, adv.status)
        assertEquals(ItemDetail.ADVERTISER_UNSUPPORTED, adv.detail)
        assertEquals(userOnly, adv.blocks)
    }

    @Test fun radioOnWithAdvertiserButNoMultiAdvertisementIsUncertain() {
        val facts = ready().copy(
            bluetooth = ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(multipleAdvertisementSupported = false),
        )
        val adv = item(facts, ReadinessItemId.BLE_ADVERTISER)
        assertEquals(ReadinessStatus.WARNING, adv.status)
        assertEquals(ItemDetail.ADVERTISER_UNCERTAIN, adv.detail)
        assertTrue(adv.blocks.isEmpty())
        assertTrue(adv.required)
    }

    @Test fun radioOnWithAdvertiserAndMultiAdvertisementIsReady() {
        val adv = item(ready(), ReadinessItemId.BLE_ADVERTISER)
        assertEquals(ReadinessStatus.READY, adv.status)
        assertEquals(ItemDetail.ADVERTISER_READY, adv.detail)
    }

    @Test fun unreadableAdvertiserSaysSoInsteadOfAskingToTurnOnBluetooth() {
        val cases = listOf(
            ready().copy(bluetooth = ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(advertiserPresent = null)),
            ready().copy(bluetooth = ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(hasLeFeature = null)),
            ready().radio(RadioState.UNKNOWN),
        )
        for (facts in cases) {
            val adv = item(facts, ReadinessItemId.BLE_ADVERTISER)
            assertEquals(ReadinessStatus.UNKNOWN, adv.status)
            assertEquals(ItemDetail.ADVERTISER_UNREADABLE, adv.detail)
            assertTrue(adv.blocks.isEmpty())
        }
    }

    /**
     * "Nöbet için gerekli" etiketi ([ReadinessItem.required]) gerçek engelleme kuralıyla aynı olmalı:
     * engelleyen her madde gereklidir ve her gerekli madde bir durumda engeller.
     */
    @Test fun requiredLabelMatchesTheBlockingRule() {
        val bluetoothVariants = RadioState.entries.map { ready().radio(it).bluetooth } + listOf(
            ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(hasLeFeature = false),
            ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(advertiserPresent = false),
            ReadinessTestFacts.HEALTHY_BLUETOOTH.copy(multipleAdvertisementSupported = false),
        )
        val everBlocking = mutableSetOf<ReadinessItemId>()
        for (sdk in listOf(26, 30, 31, 33, 34, 37)) {
            for (granted in listOf(ReadinessPermissions.PROBED.toSet(), emptySet())) {
                for (bt in bluetoothVariants) {
                    for (notifications in listOf(true, false, null)) {
                        for (channel in listOf(true, false, null)) {
                            val facts = ready(sdk).copy(
                                grantedPermissions = granted,
                                bluetooth = bt,
                                notificationsEnabled = notifications,
                                sosAlertChannelBlocked = channel,
                                notificationListenerEnabled = false,
                                canUseFullScreenIntent = false,
                                ignoringBatteryOptimizations = false,
                                hibernation = HibernationFact.API_31,
                            )
                            for (it in eval(facts).items) {
                                if (it.blocks.isNotEmpty()) {
                                    assertTrue("${it.id} engelliyor ama gerekli değil", it.required)
                                    everBlocking += it.id
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(ReadinessEvaluator.REQUIRED, everBlocking)
    }

    // 6
    @Test fun locationIsNotApplicableFromApi31() {
        for (sdk in listOf(31, 34, 37)) {
            val loc = item(ready(sdk).without(ACCESS_FINE_LOCATION), ReadinessItemId.LOCATION)
            assertEquals(ReadinessStatus.NOT_APPLICABLE, loc.status)
            assertEquals(ItemDetail.LOCATION_NOT_APPLICABLE, loc.detail)
            assertEquals(ReadinessAction.None, loc.action)
            assertTrue(loc.blocks.isEmpty())
            assertFalse(loc.required)
        }
    }

    @Test fun locationIsARealItemOnApi26To30() {
        for (sdk in listOf(26, 30)) {
            val missing = item(ready(sdk).without(ACCESS_FINE_LOCATION), ReadinessItemId.LOCATION)
            assertEquals(ReadinessStatus.MISSING, missing.status)
            assertEquals(ItemDetail.LOCATION_LEGACY, missing.detail)
            assertEquals(ReadinessAction.RequestPermissions(listOf(ACCESS_FINE_LOCATION)), missing.action)
            assertTrue(missing.blocks.isEmpty())

            val granted = item(ready(sdk), ReadinessItemId.LOCATION)
            assertEquals(ReadinessStatus.READY, granted.status)
            assertEquals(ItemDetail.LOCATION_LEGACY, granted.detail)
            assertTrue(granted.blocks.isEmpty())
        }
    }

    @Test fun permanentlyDeniedLocationOpensAppDetails() {
        val loc = item(ready(30).without(ACCESS_FINE_LOCATION), ReadinessItemId.LOCATION, setOf(ACCESS_FINE_LOCATION))
        assertEquals(settings(SettingsTarget.APP_DETAILS), loc.action)
        assertTrue(loc.blocks.isEmpty())
    }

    // 7
    @Test fun notificationsOn33WithoutPermissionRequestIt() {
        val facts = ready(33).without(POST_NOTIFICATIONS).copy(notificationsEnabled = false)
        val n = item(facts, ReadinessItemId.NOTIFICATIONS)
        assertEquals(ReadinessStatus.MISSING, n.status)
        assertEquals(userOnly, n.blocks)
        assertEquals(ReadinessAction.RequestPermissions(listOf(POST_NOTIFICATIONS)), n.action)
    }

    @Test fun notificationsOffOn32OpenAppNotificationSettings() {
        val facts = ready(32).without(POST_NOTIFICATIONS).copy(notificationsEnabled = false)
        assertEquals(settings(SettingsTarget.APP_NOTIFICATION_SETTINGS), item(facts, ReadinessItemId.NOTIFICATIONS).action)
    }

    @Test fun notificationsPermanentlyDeniedOpenAppNotificationSettings() {
        val facts = ready(34).without(POST_NOTIFICATIONS).copy(notificationsEnabled = false)
        val n = item(facts, ReadinessItemId.NOTIFICATIONS, setOf(POST_NOTIFICATIONS))
        assertEquals(settings(SettingsTarget.APP_NOTIFICATION_SETTINGS), n.action)
    }

    @Test fun notificationsDisabledWithPermissionOpenAppNotificationSettings() {
        val facts = ready(34).copy(notificationsEnabled = false)
        assertEquals(settings(SettingsTarget.APP_NOTIFICATION_SETTINGS), item(facts, ReadinessItemId.NOTIFICATIONS).action)
    }

    @Test fun unreadableNotificationsAreUnknownAndDoNotBlock() {
        val n = item(ready(34).copy(notificationsEnabled = null), ReadinessItemId.NOTIFICATIONS)
        assertEquals(ReadinessStatus.UNKNOWN, n.status)
        assertTrue(n.blocks.isEmpty())
        assertTrue(n.required)
        assertEquals(settings(SettingsTarget.APP_NOTIFICATION_SETTINGS), n.action)
    }

    // D1
    @Test fun mutedSosChannelIsMissingAndBlocksUserStart() {
        val n = item(ready(34).copy(sosAlertChannelBlocked = true), ReadinessItemId.NOTIFICATIONS)
        assertEquals(ReadinessStatus.MISSING, n.status)
        assertEquals(ItemDetail.SOS_CHANNEL_OFF, n.detail)
        assertEquals(userOnly, n.blocks)
        assertEquals(settings(SettingsTarget.SOS_ALERT_CHANNEL_SETTINGS), n.action)
    }

    @Test fun appLevelNotificationsOffWinsOverMutedChannel() {
        val facts = ready(34).without(POST_NOTIFICATIONS).copy(notificationsEnabled = false, sosAlertChannelBlocked = true)
        val n = item(facts, ReadinessItemId.NOTIFICATIONS)
        assertEquals(ItemDetail.DEFAULT, n.detail)
        assertEquals(ReadinessAction.RequestPermissions(listOf(POST_NOTIFICATIONS)), n.action)
    }

    @Test fun missingOrUnreadableSosChannelIsNotMuted() {
        for (blocked in listOf(false, null)) {
            val n = item(ready(34).copy(sosAlertChannelBlocked = blocked), ReadinessItemId.NOTIFICATIONS)
            assertEquals(ReadinessStatus.READY, n.status)
            assertTrue(n.blocks.isEmpty())
        }
    }

    @Test fun sosChannelIdMatchesTheNotifier() {
        assertEquals(SosAlertNotifier.CHANNEL_ID, ReadinessPermissions.SOS_ALERT_CHANNEL_ID)
    }

    // 8
    @Test fun missingListenerDoesNotBlockAndTargetsByApi() {
        val off29 = item(ready(29).copy(notificationListenerEnabled = false), ReadinessItemId.NOTIFICATION_LISTENER)
        assertEquals(ReadinessStatus.MISSING, off29.status)
        assertTrue(off29.blocks.isEmpty())
        assertFalse(off29.required)
        assertEquals(settings(SettingsTarget.NOTIFICATION_LISTENER_SETTINGS), off29.action)
        val off30 = item(ready(30).copy(notificationListenerEnabled = false), ReadinessItemId.NOTIFICATION_LISTENER)
        assertEquals(settings(SettingsTarget.NOTIFICATION_LISTENER_DETAIL), off30.action)
        assertEquals(ReadinessStatus.UNKNOWN, item(ready().copy(notificationListenerEnabled = null), ReadinessItemId.NOTIFICATION_LISTENER).status)
    }

    // 9
    @Test fun fullScreenIntentIsInstallTimeBefore34() {
        val fsi = item(ready(33).copy(canUseFullScreenIntent = false), ReadinessItemId.FULL_SCREEN_INTENT)
        assertEquals(ReadinessStatus.READY, fsi.status)
    }

    @Test fun fullScreenIntentDeniedOn34OpensManagePage() {
        val fsi = item(ready(34).copy(canUseFullScreenIntent = false), ReadinessItemId.FULL_SCREEN_INTENT)
        assertEquals(ReadinessStatus.MISSING, fsi.status)
        assertTrue(fsi.blocks.isEmpty())
        assertEquals(settings(SettingsTarget.MANAGE_FULL_SCREEN_INTENT), fsi.action)
    }

    // 10
    @Test fun optimizedBatteryRequestsIgnore() {
        val b = item(ready().copy(ignoringBatteryOptimizations = false), ReadinessItemId.BATTERY_OPTIMIZATION)
        assertEquals(ReadinessStatus.MISSING, b.status)
        assertTrue(b.blocks.isEmpty())
        assertEquals(settings(SettingsTarget.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS), b.action)
        assertEquals(ReadinessStatus.UNKNOWN, item(ready().copy(ignoringBatteryOptimizations = null), ReadinessItemId.BATTERY_OPTIMIZATION).status)
    }

    // 11
    @Test fun hibernationConstantsMapToTheRightStatus() {
        val expected = mapOf(
            UnusedAppRestrictionsConstants.ERROR to ReadinessStatus.UNKNOWN,
            UnusedAppRestrictionsConstants.FEATURE_NOT_AVAILABLE to ReadinessStatus.NOT_APPLICABLE,
            UnusedAppRestrictionsConstants.DISABLED to ReadinessStatus.READY,
            UnusedAppRestrictionsConstants.API_30_BACKPORT to ReadinessStatus.MISSING,
            UnusedAppRestrictionsConstants.API_30 to ReadinessStatus.MISSING,
            UnusedAppRestrictionsConstants.API_31 to ReadinessStatus.MISSING,
        )
        assertEquals((0..5).toSet(), expected.keys)
        for ((constant, status) in expected) {
            val h = item(ready().copy(hibernation = HibernationFact.fromConstant(constant)), ReadinessItemId.APP_HIBERNATION)
            assertEquals("sabit $constant", status, h.status)
            assertTrue(h.blocks.isEmpty())
            val action = if (status == ReadinessStatus.MISSING) {
                settings(SettingsTarget.MANAGE_UNUSED_APP_RESTRICTIONS)
            } else {
                ReadinessAction.None
            }
            assertEquals(action, h.action)
        }
        assertEquals(HibernationFact.ERROR, HibernationFact.fromConstant(42))
        val notRead = item(ready().copy(hibernation = HibernationFact.NOT_READ), ReadinessItemId.APP_HIBERNATION)
        assertEquals(ReadinessStatus.UNKNOWN, notRead.status)
    }

    // 12
    @Test fun microphoneIsAlwaysDeferred() {
        for (sdk in listOf(26, 30, 31, 34, 37)) {
            val mic = item(ready(sdk), ReadinessItemId.MICROPHONE)
            assertEquals(ReadinessStatus.DEFERRED, mic.status)
            assertEquals(ReadinessAction.None, mic.action)
            assertTrue(mic.blocks.isEmpty())
        }
    }

    @Test fun itemsAreInTableOrderAndEachAppearsOnce() {
        val ids = eval(ready()).items.map { it.id }
        assertEquals(ReadinessItemId.entries.toList(), ids)
        assertEquals(
            listOf(
                ReadinessItemId.BLUETOOTH_PERMISSIONS, ReadinessItemId.BLUETOOTH_RADIO, ReadinessItemId.LOCATION,
                ReadinessItemId.NOTIFICATIONS, ReadinessItemId.NOTIFICATION_LISTENER, ReadinessItemId.FULL_SCREEN_INTENT,
                ReadinessItemId.BATTERY_OPTIMIZATION, ReadinessItemId.BLE_ADVERTISER, ReadinessItemId.APP_HIBERNATION,
                ReadinessItemId.MICROPHONE,
            ),
            ids,
        )
    }

    @Test fun unknownNotApplicableAndDeferredNeverBlock() {
        val worst = ready(37).radio(RadioState.UNKNOWN).copy(
            notificationListenerEnabled = null,
            canUseFullScreenIntent = null,
            ignoringBatteryOptimizations = null,
            hibernation = HibernationFact.FEATURE_NOT_AVAILABLE,
        )
        val quiet = setOf(ReadinessStatus.UNKNOWN, ReadinessStatus.NOT_APPLICABLE, ReadinessStatus.DEFERRED)
        for (it in eval(worst).items.filter { it.status in quiet }) {
            assertTrue("${it.id} engellememeli", it.blocks.isEmpty())
        }
    }

    @Test fun healthyDeviceIsAllReadyExceptDeferredAndLocation() {
        val report = eval(ready(34))
        for (it in report.items) {
            val expected = when (it.id) {
                ReadinessItemId.MICROPHONE -> ReadinessStatus.DEFERRED
                ReadinessItemId.LOCATION -> ReadinessStatus.NOT_APPLICABLE
                else -> ReadinessStatus.READY
            }
            assertEquals(it.id.name, expected, it.status)
        }
    }
}
