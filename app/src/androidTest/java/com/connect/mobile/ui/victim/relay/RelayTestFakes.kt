package com.connect.mobile.ui.victim.relay

import com.connect.mobile.readiness.BluetoothFact
import com.connect.mobile.readiness.DeviceInfo
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.relay.FakeRelayController
import com.connect.mobile.relay.RELAY_CONSENT_VERSION
import com.connect.mobile.relay.RelayConsentStore
import com.connect.mobile.relay.RelaySettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException

/** OSP-104 (S6-5): ekran testleri için bellek içi onay deposu; diske dokunmaz. [failNext] > 0: sıradaki yazma IOException. */
class InMemoryRelayConsentStore(initial: RelaySettings = RelaySettings.DEFAULT) : RelayConsentStore {
    val state = MutableStateFlow(initial)

    @Volatile var failNext = 0
    override val settings: Flow<RelaySettings> = state

    private fun write(block: (RelaySettings) -> RelaySettings) {
        if (failNext > 0) {
            failNext--
            throw IOException("disk full")
        }
        state.value = block(state.value)
    }

    override suspend fun giveConsent(nowMs: Long) =
        write { it.copy(consentVersion = RELAY_CONSENT_VERSION, consentAtMs = nowMs, enabled = false) }

    override suspend fun withdrawConsent() =
        write { it.copy(consentVersion = null, consentAtMs = null, enabled = false) }

    override suspend fun setEnabled(enabled: Boolean) = write {
        check(!enabled || it.hasConsent) { "relay consent missing" }
        it.copy(enabled = enabled)
    }

    companion object {
        val CONSENTED = RelaySettings(consentVersion = RELAY_CONSENT_VERSION, consentAtMs = 1L, enabled = false)
    }
}

/** Sahte probe: varsayılan olarak her izin verili ve Bluetooth açık (API 34). */
class FakeRelayProbe(
    @Volatile var granted: Set<String> = ReadinessPermissions.PROBED.toSet(),
    @Volatile var radio: RadioState = RadioState.ON,
) : ReadinessProbe {
    override fun snapshot() = ReadinessFacts(
        sdkInt = 34,
        grantedPermissions = granted,
        bluetooth = BluetoothFact(hasLeFeature = true, radio = radio),
        notificationsEnabled = true,
        sosAlertChannelBlocked = false,
        notificationListenerEnabled = true,
        canUseFullScreenIntent = true,
        ignoringBatteryOptimizations = true,
        hibernation = HibernationFact.NOT_READ,
        device = DeviceInfo("Test", "test", "Device", "14", 34),
    )

    override suspend fun unusedAppRestrictions() = HibernationFact.DISABLED
}

/** Ekran testlerinin kurulumu: sahte denetleyici, bellek içi depo, sabit pil. */
class RelayRig(
    settings: RelaySettings = RelaySettings.DEFAULT,
    batteryPct: Int? = 80,
    val probe: FakeRelayProbe = FakeRelayProbe(),
) {
    val controller = FakeRelayController()
    val store = InMemoryRelayConsentStore(settings)

    @Volatile var battery: Int? = batteryPct
    val viewModel = RelaySettingsViewModel(controller, store, { battery }, probe)
}
