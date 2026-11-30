package com.connect.mobile.ui.sos

import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-92 (#7, AC): tam ekran intent / bildirim yedeği kararı. */
class SosAlertDeliveryTest {

    @Test fun usesFullScreenIntentWhenPermissionIsGranted() {
        assertEquals(
            SosAlertDelivery.FULL_SCREEN_INTENT,
            chooseSosAlertDelivery(sdkInt = 34, canUseFullScreenIntent = true),
        )
    }

    @Test fun fallsBackToNotificationWhenFullScreenIsDeniedOnAndroid14Plus() {
        assertEquals(
            SosAlertDelivery.HIGH_PRIORITY_NOTIFICATION,
            chooseSosAlertDelivery(sdkInt = 34, canUseFullScreenIntent = false),
        )
        assertEquals(
            SosAlertDelivery.HIGH_PRIORITY_NOTIFICATION,
            chooseSosAlertDelivery(sdkInt = 36, canUseFullScreenIntent = false),
        )
    }

    @Test fun olderAndroidGrantsFullScreenAtInstallSoDenialDoesNotApply() {
        assertEquals(
            SosAlertDelivery.FULL_SCREEN_INTENT,
            chooseSosAlertDelivery(sdkInt = 33, canUseFullScreenIntent = false),
        )
        assertEquals(
            SosAlertDelivery.FULL_SCREEN_INTENT,
            chooseSosAlertDelivery(sdkInt = 26, canUseFullScreenIntent = false),
        )
    }
}
