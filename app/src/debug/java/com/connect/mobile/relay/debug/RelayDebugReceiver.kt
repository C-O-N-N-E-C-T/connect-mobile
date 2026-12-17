package com.connect.mobile.relay.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.connect.mobile.ConnectApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * OSP-102 (S6-3, Q5 a): yalnızca debug derlemesi. S6-4/S6-5 aktarıcıyı sürene kadar T-3.13/T-3.14 için aktarıcı
 * servisini adb ile başlatır/durdurur (AppContainer.relayServiceLauncher). Release'te ne bu sınıf ne de manifest
 * kaydı vardır (main'de ona başvuru yok, bu yüzden release taslağı da gerekmez).
 *
 * ```
 * adb shell am broadcast -a com.connect.mobile.debug.RELAY_START -n com.connect.mobile/.relay.debug.RelayDebugReceiver
 * adb shell am broadcast -a com.connect.mobile.debug.RELAY_STOP  -n com.connect.mobile/.relay.debug.RelayDebugReceiver
 * ```
 * Sonuç `am broadcast` çıktısındaki `data=` alanındadır. Android 12+ arka plandan ön plan servisi başlatmayı
 * reddedebilir: başlatırken uygulama ön planda tutulur (aksi halde `data="started=false"`).
 *
 * Onay (rıza) bu alıcıda denetlenmez: onay deposu AppContainer'da özeldir (Cansu) ve aynı dosyaya ikinci bir
 * DataStore açılamaz. Alıcı yalnızca adb (DUMP izni) ile tetiklenir; T-3.14 prosedürü onayı önce ekrandan verir.
 */
class RelayDebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as ConnectApplication).container
        val launcher = container.relayServiceLauncher
        when (intent.action) {
            ACTION_START -> {
                val started = launcher.start()
                container.log.debug("relay debug start -> $started")
                resultData = "started=$started"
            }
            ACTION_STOP -> {
                // stop() askıya alınır (motor durması + en çok 2 sn onStopped beklemesi): goAsync ile bitirilir.
                val pending = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        launcher.stop()
                        container.log.debug("relay debug stop -> done")
                        pending.resultData = "stopped=true"
                    } finally {
                        pending.finish()
                    }
                }
            }
            else -> resultData = "unknown action: ${intent.action}"
        }
    }

    companion object {
        const val ACTION_START = "com.connect.mobile.debug.RELAY_START"
        const val ACTION_STOP = "com.connect.mobile.debug.RELAY_STOP"
    }
}
