package com.connect.mobile.relay.system

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.ReadinessPermissions

/**
 * OSP-102 (S6-3): aktarıcı servisinin Bluetooth izni ön denetimi. Android 14+'da connectedDevice ön plan servisi
 * BT çalışma zamanı izni olmadan `startForeground`'da SecurityException atar; başlatıcı ve servis bu yüzden
 * önce burayı sorar. Bildirim izni (POST_NOTIFICATIONS) burada yok: o eksikken servis yine çalışır.
 */
internal object RelayServiceGate {

    /** Tarama + yayın için gereken izinler: 31+ "Yakındaki cihazlar", ≤ 30 ince konum (ui RelayPermissions ile aynı küme). */
    fun requiredPermissions(sdk: Int): List<String> =
        if (sdk >= ReadinessPermissions.SDK_S) {
            ReadinessPermissions.BLUETOOTH_RUNTIME
        } else {
            listOf(ReadinessPermissions.ACCESS_FINE_LOCATION)
        }

    fun bluetoothGranted(context: Context): Boolean = requiredPermissions(Build.VERSION.SDK_INT).all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}
