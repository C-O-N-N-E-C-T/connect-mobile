package com.connect.mobile.readiness

/**
 * OSP-86: test için "her şey hazır" gerçekleri; testler yalnızca değiştirdikleri alanı `copy` ile verir.
 */
object ReadinessTestFacts {
    val HEALTHY_BLUETOOTH = BluetoothFact(
        hasLeFeature = true,
        radio = RadioState.ON,
        advertiserPresent = true,
        multipleAdvertisementSupported = true,
        extendedAdvertisingSupported = true,
    )

    fun ready(sdkInt: Int = 34): ReadinessFacts = ReadinessFacts(
        sdkInt = sdkInt,
        grantedPermissions = ReadinessPermissions.PROBED.toSet(),
        bluetooth = HEALTHY_BLUETOOTH,
        notificationsEnabled = true,
        sosAlertChannelBlocked = false,
        notificationListenerEnabled = true,
        canUseFullScreenIntent = true,
        ignoringBatteryOptimizations = true,
        hibernation = HibernationFact.DISABLED,
        device = DeviceInfo("Google", "google", "Pixel", "14", sdkInt),
    )

    fun ReadinessFacts.without(vararg permissions: String): ReadinessFacts =
        copy(grantedPermissions = grantedPermissions - permissions.toSet())

    fun ReadinessFacts.radio(state: RadioState): ReadinessFacts = copy(
        bluetooth = if (state == RadioState.ON) {
            HEALTHY_BLUETOOTH
        } else {
            BluetoothFact(hasLeFeature = bluetooth.hasLeFeature, radio = state)
        },
    )
}
