package com.connect.mobile.sos.broadcast.system

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.system.radioStateOf
import com.connect.mobile.sos.broadcast.BluetoothStateSource

/**
 * OSP-88 (K5): Bluetooth radyo durumu. [observe] bir `ACTION_STATE_CHANGED` alıcısını
 * `RECEIVER_NOT_EXPORTED` ile kaydeder (ReadinessScreen ile aynı çağrı); yayıncı onu yalnızca SosActive'de
 * açık tutar. Yayın yapışkan değildir: yayıncı açtıktan sonra [current] ile bir kez okur.
 */
class AndroidBluetoothStateSource(context: Context) : BluetoothStateSource {
    private val appContext = context.applicationContext

    override fun current(): RadioState {
        val adapter = try {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter
        } catch (e: RuntimeException) {
            return RadioState.UNKNOWN
        } ?: return RadioState.NO_ADAPTER
        return try {
            radioStateOf(adapter.state)
        } catch (e: RuntimeException) {
            RadioState.UNKNOWN
        }
    }

    override fun observe(listener: (RadioState) -> Unit): AutoCloseable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val state = intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) ?: return
                listener(radioStateOf(state))
            }
        }
        val registered = try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            true
        } catch (e: RuntimeException) {
            // Kayıt olmazsa kalp atışındaki yeniden okuma yedektir.
            false
        }
        return AutoCloseable {
            if (registered) {
                try {
                    appContext.unregisterReceiver(receiver)
                } catch (e: IllegalArgumentException) {
                    // Zaten kaldırılmış.
                }
            }
        }
    }
}
