package com.connect.mobile.rescuer.scan.system

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.rescuer.scan.RescuerScanFacts
import com.connect.mobile.rescuer.scan.RescuerScanProbe

/**
 * OSP-89: Kurtarıcı BLE tarama ön koşullarını (Android SDK sürümü, çalışma zamanı
 * izinleri, BLE donanımı, Bluetooth radyo durumu ve API < 31 konum servisi) güvenli
 * şekilde okur. Hiçbir çağrı istisna sızdırıp uygulamayı çökertmez.
 */
class AndroidRescuerScanProbe(context: Context) : RescuerScanProbe {
    private val appContext = context.applicationContext

    override fun snapshot(): RescuerScanFacts {
        val granted = CHECKED_PERMISSIONS.filterTo(linkedSetOf()) { permission ->
            readOrDefault(false) {
                ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
            }
        }
        val hasBleFeature = readOrDefault(false) {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        }
        val bluetoothEnabled = readOrDefault(false) {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        }
        val locationEnabled = readOrDefault(false) {
            val lm = appContext.getSystemService(LocationManager::class.java)
            lm != null && LocationManagerCompat.isLocationEnabled(lm)
        }
        return RescuerScanFacts(
            sdkInt = Build.VERSION.SDK_INT,
            grantedPermissions = granted,
            hasBleFeature = hasBleFeature,
            bluetoothEnabled = bluetoothEnabled,
            locationEnabled = locationEnabled,
        )
    }

    private inline fun <T> readOrDefault(default: T, block: () -> T): T = try {
        block()
    } catch (_: RuntimeException) {
        default
    }

    private companion object {
        val CHECKED_PERMISSIONS = listOf(
            ReadinessPermissions.BLUETOOTH_SCAN,
            ReadinessPermissions.BLUETOOTH_CONNECT,
            ReadinessPermissions.ACCESS_FINE_LOCATION,
            ReadinessPermissions.POST_NOTIFICATIONS,
        )
    }
}
