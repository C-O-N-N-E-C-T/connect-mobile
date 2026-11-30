package com.connect.mobile.ui.readiness

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.SettingsTarget
import com.connect.mobile.sos.trigger.EarthquakeNotificationListener

/**
 * Zincirin tek adımı. [forResult]: sonuç `StartActivityForResult` ile beklenir (BT açma, hibernation);
 * diğerleri düz `startActivity` ile açılır ve dönüşte `onResume` yenilemesi yeter. [make] tembeldir: bazı
 * Intent'ler oluşturulurken istisna atar (ör. hibernation özelliği yoksa UnsupportedOperationException).
 */
private class SettingsStep(val forResult: Boolean = false, val make: () -> Intent)

/**
 * OSP-86 (#3): saf [SettingsTarget]'ı sırayla denenecek Intent'lere çevirir ve ilk açılabileni açar
 * (`BiometricGate` deseni; `resolveActivity` kullanılmaz, bu yüzden `<queries>` gerekmez).
 *
 * `ActivityNotFoundException` (üretici ROM'unda sayfa yok), `SecurityException` (CONNECT'siz BT açma
 * isteği) ve `UnsupportedOperationException` (hibernation özelliği yok) yakalanır ve sonraki hedefe
 * geçilir. Hiçbiri açılmazsa false döner; ekran `readiness_action_failed` gösterir.
 *
 * @param context Activity bağlamı (Compose `LocalContext`); yeni görev bayrağı gerekmez.
 * @param startForResult `rememberLauncherForActivityResult(StartActivityForResult())` başlatıcısı.
 */
internal fun launchSettings(context: Context, target: SettingsTarget, startForResult: (Intent) -> Unit): Boolean {
    for (step in settingsChain(context, target)) {
        try {
            val intent = step.make()
            if (step.forResult) startForResult(intent) else context.startActivity(intent)
            return true
        } catch (e: ActivityNotFoundException) {
            // Sonraki hedef.
        } catch (e: SecurityException) {
            // Sonraki hedef.
        } catch (e: UnsupportedOperationException) {
            // Sonraki hedef.
        }
    }
    return false
}

private fun settingsChain(context: Context, target: SettingsTarget): List<SettingsStep> {
    val pkg = context.packageName
    val appDetails = SettingsStep { appDetailsIntent(pkg) }
    val appNotifications = SettingsStep {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
    }
    val listenerSettings = SettingsStep { Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
    return when (target) {
        SettingsTarget.APP_DETAILS -> listOf(appDetails)
        SettingsTarget.BLUETOOTH_ENABLE_REQUEST -> listOf(
            SettingsStep(forResult = true) { bluetoothEnableIntent(context) },
            SettingsStep { Intent(Settings.ACTION_BLUETOOTH_SETTINGS) },
        )
        SettingsTarget.BLUETOOTH_SETTINGS -> listOf(SettingsStep { Intent(Settings.ACTION_BLUETOOTH_SETTINGS) })
        SettingsTarget.APP_NOTIFICATION_SETTINGS -> listOf(appNotifications, appDetails)
        // OSP-86 (D1): SOS uyarı kanalının sayfası → uygulama bildirim ayarları → uygulama ayrıntıları.
        SettingsTarget.SOS_ALERT_CHANNEL_SETTINGS -> listOf(
            SettingsStep {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, ReadinessPermissions.SOS_ALERT_CHANNEL_ID)
            },
            appNotifications,
            appDetails,
        )
        SettingsTarget.NOTIFICATION_LISTENER_DETAIL -> buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(
                    SettingsStep {
                        val component = ComponentName(context, EarthquakeNotificationListener::class.java)
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
                    },
                )
            }
            add(listenerSettings)
            add(appDetails)
        }
        SettingsTarget.NOTIFICATION_LISTENER_SETTINGS -> listOf(listenerSettings, appDetails)
        SettingsTarget.MANAGE_FULL_SCREEN_INTENT -> buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(SettingsStep { Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri(pkg)) })
            }
            add(appNotifications)
            add(appDetails)
        }
        SettingsTarget.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS -> listOf(
            SettingsStep { ignoreBatteryOptimizationsRequestIntent(pkg) },
            SettingsStep { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
            appDetails,
        )
        SettingsTarget.MANAGE_UNUSED_APP_RESTRICTIONS -> listOf(
            // 31+ uygulama ayrıntıları, 30 AUTO_REVOKE_PERMISSIONS; özellik yoksa UnsupportedOperationException.
            SettingsStep(forResult = true) { IntentCompat.createManageUnusedAppRestrictionsIntent(context, pkg) },
            appDetails,
        )
    }
}

private fun packageUri(pkg: String): Uri = "package:$pkg".toUri()

private fun appDetailsIntent(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(pkg))

/**
 * `ACTION_REQUEST_ENABLE` 31+'da BLUETOOTH_CONNECT ister. İzin istekten hemen önce yeniden kontrol edilir;
 * yoksa SecurityException atılır ve zincir Bluetooth ayarlarına geçer. `adapter.enable()` hiç çağrılmaz
 * (33+'da uygulamalara kapalı).
 */
private fun bluetoothEnableIntent(context: Context): Intent {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException("BLUETOOTH_CONNECT verilmedi")
    }
    return Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
}

/**
 * Doğrudan "pil optimizasyonunu yoksay" diyaloğu. Play politikası bu isteği yalnızca gerekçeli
 * uygulamalara izin verir; CONNECT Play'de yayınlanmayan bir bitirme projesi ve deprem sonrası saatlerce
 * süren SOS yayını Doze'da durmamalı (OSP-84 manifest kararı, `tools:ignore="BatteryLife"`). Play'e
 * çıkılırsa yalnızca `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` kullanılır (tasarım §2).
 */
@SuppressLint("BatteryLife")
private fun ignoreBatteryOptimizationsRequestIntent(pkg: String) =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(pkg))
