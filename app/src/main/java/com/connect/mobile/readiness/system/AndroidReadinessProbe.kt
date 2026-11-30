package com.connect.mobile.readiness.system

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.PackageManagerCompat
import com.connect.mobile.readiness.BluetoothFact
import com.connect.mobile.readiness.DeviceInfo
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.ReadinessProbe
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * OSP-86 (#3): hazırlık gerçeklerinin tek Android bağımlı okuma noktası. Yalnızca uygulama `Context`'i
 * tutar (Activity sızıntısı yok); `snapshot()` her çağrıda taze okur.
 *
 * Her Android çağrısı ayrı `try/catch` içindedir ve hiçbir okuma uygulamayı çökertmez: izin okuması hata
 * verirse izin verilmemiş (MISSING), donanım/ayar okuması (bildirimler dahil) hata verirse `null` (UNKNOWN,
 * hiçbir şeyi engellemez) sayılır. Geniş
 * yakalama bilinçlidir: üretici ROM'ları belgelenmemiş istisnalar atabilir.
 */
class AndroidReadinessProbe(context: Context) : ReadinessProbe {
    private val appContext = context.applicationContext
    private val packageName = appContext.packageName

    override fun snapshot(): ReadinessFacts {
        val sdkInt = Build.VERSION.SDK_INT
        return ReadinessFacts(
            sdkInt = sdkInt,
            grantedPermissions = grantedPermissions(),
            bluetooth = bluetooth(),
            notificationsEnabled = readOrNull { NotificationManagerCompat.from(appContext).areNotificationsEnabled() },
            sosAlertChannelBlocked = readOrNull { sosAlertChannelBlocked() },
            notificationListenerEnabled = readOrNull {
                packageName in NotificationManagerCompat.getEnabledListenerPackages(appContext)
            },
            canUseFullScreenIntent = fullScreenIntent(),
            ignoringBatteryOptimizations = readOrNull {
                appContext.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName)
            },
            hibernation = HibernationFact.NOT_READ,
            device = DeviceInfo(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                model = Build.MODEL.orEmpty(),
                release = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = sdkInt,
            ),
        )
    }

    /**
     * `PackageManagerCompat.getUnusedAppRestrictionsStatus`: 30+'da hemen döner, 26–29'da Play backport
     * servisine bağlanır. Sonuç ana iş parçacığı yürütücüsünde okunur; her hata [HibernationFact.ERROR].
     */
    override suspend fun unusedAppRestrictions(): HibernationFact {
        val future = try {
            PackageManagerCompat.getUnusedAppRestrictionsStatus(appContext)
        } catch (e: Exception) {
            return HibernationFact.ERROR
        }
        return suspendCancellableCoroutine { cont ->
            try {
                future.addListener(
                    {
                        val fact = try {
                            HibernationFact.fromConstant(future.get())
                        } catch (e: Exception) {
                            HibernationFact.ERROR
                        }
                        if (cont.isActive) cont.resume(fact)
                    },
                    ContextCompat.getMainExecutor(appContext),
                )
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(HibernationFact.ERROR)
            }
        }
    }

    private fun grantedPermissions(): Set<String> = ReadinessPermissions.PROBED.filterTo(linkedSetOf()) { permission ->
        read(false) {
            ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * OSP-86 (D1): kullanıcı yalnızca SOS uyarı kanalını kapattıysa (IMPORTANCE_NONE) uygulama bildirimleri
     * açık görünür ama "İyi misiniz?" uyarısı hiç gösterilmez. Kanal henüz yoksa (ilk uyarıda oluşturulur)
     * kapalı sayılmaz.
     */
    private fun sosAlertChannelBlocked(): Boolean {
        val channel = appContext.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(ReadinessPermissions.SOS_ALERT_CHANNEL_ID)
            ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun fullScreenIntent(): Boolean? {
        // 34 öncesinde kurulumda verilir (evaluator bu değeri okumaz).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return readOrNull { appContext.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() }
    }

    /**
     * Radyo durumu her API'de izinsiz okunur (31+'da CONNECT gerekmez; SDK stub'ı yalnızca ≤R için
     * manifestte maxSdkVersion=30 ile var olan BLUETOOTH'u ister). Yayıncı ve çoklu/genişletilmiş yayın
     * yalnızca radyo açıkken ölçülür; kapalıyken false/null döndükleri için yanlış uyarı üretirlerdi.
     */
    private fun bluetooth(): BluetoothFact {
        val hasLe = readOrNull { appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) }
        val adapter = try {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter
        } catch (e: Exception) {
            return BluetoothFact(hasLeFeature = hasLe, radio = RadioState.UNKNOWN)
        } ?: return BluetoothFact(hasLeFeature = hasLe, radio = RadioState.NO_ADAPTER)

        val radio = radioState(adapter)
        if (radio != RadioState.ON) return BluetoothFact(hasLeFeature = hasLe, radio = radio)
        val advertiserPresent = readOrNull { adapter.bluetoothLeAdvertiser != null }
        val multipleAdvertisement = readOrNull { adapter.isMultipleAdvertisementSupported }
        if (advertiserPresent == false || multipleAdvertisement == false) {
            // Radyo iki okuma arasında kapandıysa yayıncı null / çoklu yayın false döner; bu donanım
            // eksikliği değildir. Durum yeniden okunur ve artık açık değilse UNKNOWN'a düşülür (yanlış
            // engelleyici UNSUPPORTED yok).
            val now = radioState(adapter)
            if (now != RadioState.ON) return BluetoothFact(hasLeFeature = hasLe, radio = now)
        }
        return BluetoothFact(
            hasLeFeature = hasLe,
            radio = radio,
            advertiserPresent = advertiserPresent,
            multipleAdvertisementSupported = multipleAdvertisement,
            extendedAdvertisingSupported = readOrNull { adapter.isLeExtendedAdvertisingSupported },
        )
    }

    private fun radioState(adapter: BluetoothAdapter): RadioState = try {
        when (adapter.state) {
            BluetoothAdapter.STATE_ON -> RadioState.ON
            BluetoothAdapter.STATE_OFF -> RadioState.OFF
            BluetoothAdapter.STATE_TURNING_ON -> RadioState.TURNING_ON
            BluetoothAdapter.STATE_TURNING_OFF -> RadioState.TURNING_OFF
            else -> RadioState.UNKNOWN
        }
    } catch (e: Exception) {
        RadioState.UNKNOWN
    }

    private inline fun read(fallback: Boolean, block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        fallback
    }

    private inline fun <T> readOrNull(block: () -> T?): T? = try {
        block()
    } catch (e: Exception) {
        null
    }
}
