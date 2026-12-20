package com.connect.mobile.relay.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.relay.RelayEnvironment
import com.connect.mobile.sos.broadcast.BatteryReader
import com.connect.mobile.sos.broadcast.BluetoothStateSource
import com.connect.mobile.ui.victim.relay.RelayPermissions

/**
 * OSP-103 (D4): pil yüzdesi yapışkan `ACTION_BATTERY_CHANGED`'den. AndroidBatteryReader kullanılmaz: o önce
 * `BATTERY_PROPERTY_CAPACITY` okur ve S24+'da `dumpsys battery set level` oraya yansımaz; değişiklik yayınıyla poll
 * farklı değer görür, %15/%20 testi (T-4.19) hemen geri dönerdi. Aktarıcı ekranı da bunu kullanır ki ikisi aynı değeri
 * görsün.
 */
class StickyBatteryReader(context: Context) : BatteryReader {
    private val appContext = context.applicationContext

    override fun percent(): Int? = try {
        ContextCompat.registerReceiver(appContext, null, BATTERY_FILTER, ContextCompat.RECEIVER_NOT_EXPORTED)?.batteryPercent()
    } catch (e: RuntimeException) {
        null
    }
}

/** OSP-103: [RelayEnvironment]'ın Android gerçeği. Alıcılar yalnızca [observe] açıkken kayıtlıdır. */
class AndroidRelayEnvironment(
    context: Context,
    private val battery: BatteryReader,
    private val bluetooth: BluetoothStateSource,
    private val probe: ReadinessProbe,
) : RelayEnvironment {
    private val appContext = context.applicationContext

    override fun batteryPct(): Int? = battery.percent()

    override fun bluetoothOn(): Boolean = relayBluetoothOn(bluetooth.current())

    override fun permissionsGranted(): Boolean =
        probe.snapshot().let { RelayPermissions.missing(it.sdkInt, it.grantedPermissions).isEmpty() }

    override fun observe(onBattery: (Int?) -> Unit, onBluetooth: (Boolean) -> Unit): AutoCloseable {
        val radio = bluetooth.observe { onBluetooth(relayBluetoothOn(it)) }
        val level = observeBattery(onBattery)
        return AutoCloseable {
            radio.close()
            level.close()
        }
    }

    /** Yayın sıcaklık, gerilim vb. için de gelir; yalnızca yüzde değişince iletilir. */
    private fun observeBattery(onBattery: (Int?) -> Unit): AutoCloseable {
        val receiver = object : BroadcastReceiver() {
            private var last: Int? = battery.percent()

            override fun onReceive(context: Context?, intent: Intent?) {
                val pct = intent?.batteryPercent()
                if (pct == last) return
                last = pct
                onBattery(pct)
            }
        }
        try {
            ContextCompat.registerReceiver(appContext, receiver, BATTERY_FILTER, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: RuntimeException) {
            return AutoCloseable { } // denetleyicinin dakikalık örneklemesi yedektir
        }
        return AutoCloseable {
            try {
                appContext.unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                // Zaten kaldırılmış.
            }
        }
    }
}

private val BATTERY_FILTER get() = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

private fun Intent.batteryPercent(): Int? =
    batteryPercentOf(getIntExtra(BatteryManager.EXTRA_LEVEL, -1), getIntExtra(BatteryManager.EXTRA_SCALE, -1))

/** Geçersiz değerde null (aktarım "pil bilinmiyor" ile durur). */
internal fun batteryPercentOf(level: Int, scale: Int): Int? =
    if (level < 0 || scale <= 0) null else (level * 100 / scale).coerceIn(0, 100)

/**
 * UNKNOWN açık sayılır: okunamayan durum aktarımı engellemesin, radyo gerçekten kapalıysa motor hata verir. TURNING_ON
 * kapalı sayılır; hemen ardından ON yayını gelir.
 */
internal fun relayBluetoothOn(radio: RadioState): Boolean = radio == RadioState.ON || radio == RadioState.UNKNOWN
