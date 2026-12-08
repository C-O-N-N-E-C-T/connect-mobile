package com.connect.mobile.sos.broadcast.system

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.connect.mobile.sos.broadcast.BatteryReader

/**
 * OSP-88 (tasarım §4.5.2): yuvarlanmamış pil yüzdesi. Önce `BATTERY_PROPERTY_CAPACITY` (tek binder
 * çağrısı); geçersizse (MIN_VALUE, bazı eski HAL'lerde 0 ya da istisna) yapışkan `ACTION_BATTERY_CHANGED`
 * (`level * 100 / scale`); o da yoksa null. Pil alıcısı kaydedilmez.
 */
class AndroidBatteryReader(context: Context) : BatteryReader {
    private val appContext = context.applicationContext

    override fun percent(): Int? {
        val capacity = try {
            appContext.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (e: RuntimeException) {
            null
        }
        if (capacity != null && capacity in 1..100) return capacity
        return sticky()
    }

    private fun sticky(): Int? {
        val intent: Intent = try {
            ContextCompat.registerReceiver(
                appContext,
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return (level * 100 / scale).coerceIn(0, 100)
    }
}
