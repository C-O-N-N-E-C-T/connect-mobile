package com.connect.mobile.relay

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import java.io.IOException

// OSP-103: denetleyici testlerinin ortak sahteleri.

internal class FakeConsentStore(consent: Boolean, enabled: Boolean = false) : RelayConsentStore {
    val state = MutableStateFlow(RelaySettings(if (consent) RELAY_CONSENT_VERSION else null, if (consent) 1L else null, enabled))
    var unreadable = false
    var readTakesMs = 0L
    override val settings: Flow<RelaySettings> = flow {
        delay(readTakesMs)
        if (unreadable) throw IOException("unreadable")
        emit(state.value)
    }

    override suspend fun giveConsent(nowMs: Long) {
        state.value = RelaySettings(RELAY_CONSENT_VERSION, nowMs, false)
    }

    override suspend fun withdrawConsent() {
        state.value = RelaySettings.DEFAULT
    }

    override suspend fun setEnabled(enabled: Boolean) {
        check(!enabled || state.value.hasConsent) { "relay consent missing" }
        state.value = state.value.copy(enabled = enabled)
    }
}

internal class FakeEnvironment : RelayEnvironment {
    var battery: () -> Int? = { 50 }
    var bluetooth = true
    var permissions = true
    var observers = 0
    private var onBattery: ((Int?) -> Unit)? = null
    private var onBluetooth: ((Boolean) -> Unit)? = null
    override fun batteryPct(): Int? = battery()
    override fun bluetoothOn(): Boolean = bluetooth
    override fun permissionsGranted(): Boolean = permissions
    override fun observe(onBattery: (Int?) -> Unit, onBluetooth: (Boolean) -> Unit): AutoCloseable {
        observers++
        this.onBattery = onBattery
        this.onBluetooth = onBluetooth
        return AutoCloseable {
            observers--
            this.onBattery = null
            this.onBluetooth = null
        }
    }

    /** ACTION_BATTERY_CHANGED. */
    fun batteryChanged(pct: Int?) = checkNotNull(onBattery)(pct)

    /** ACTION_STATE_CHANGED: hem güncel değer hem yayın. */
    fun bluetoothChanged(on: Boolean) {
        bluetooth = on
        checkNotNull(onBluetooth)(on)
    }
}
