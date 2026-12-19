package com.connect.mobile.sos.standby

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.datastore.preferences.preferencesDataStoreFile
import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.readiness.StandbyReadiness
import com.connect.mobile.sos.broadcast.BleSosBroadcaster
import com.connect.mobile.sos.broadcast.JsonlBroadcastLog
import com.connect.mobile.sos.broadcast.JsonlBroadcastLogWriter
import com.connect.mobile.sos.broadcast.PacketInputsSource
import com.connect.mobile.sos.broadcast.system.AndroidBatteryReader
import com.connect.mobile.sos.broadcast.system.AndroidBleAdvertiser
import com.connect.mobile.sos.broadcast.system.AndroidBroadcastWakeAlarm
import com.connect.mobile.sos.broadcast.system.AndroidBroadcastWakeLock
import com.connect.mobile.sos.broadcast.system.AndroidBluetoothStateSource
import com.connect.mobile.sos.standby.system.AndroidCountdownWakeLock
import com.connect.mobile.sos.standby.system.AppForegroundCallbacks
import com.connect.mobile.sos.standby.system.AndroidStandbyHost
import com.connect.mobile.sos.standby.system.DataStoreSosStateStore
import com.connect.mobile.sos.standby.system.NotificationHealthAlerts
import com.connect.mobile.sos.standby.system.NotifierCountdownAlert
import com.connect.mobile.sos.standby.system.StandbyNotifications
import com.connect.mobile.sos.standby.system.WorkManagerSelfCheckScheduler
import com.connect.mobile.ui.sos.SosAlertNotifier
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * OSP-87 (#4, D1): gerçek SOS denetleyicisinin bağlantıları. AppContainer yalnızca [createController]'ı
 * çağırır (tasarım §6.2: AppContainer'da üç satır değişir, bağlamanın tamamı burada).
 *
 * Bu dosya `sos/standby/` içindeki tek Android bağımlı dosyadır (StandbyPurityTest onu adıyla hariç tutar);
 * iş kuralı içermez.
 */
object StandbyModule {

    /**
     * Süreç başına bir kez (AppContainer'ın `by lazy` alanından) çağrılır. Kalıcı kaydı en çok 300 ms
     * bekleyerek okur (D2), bu yüzden ilk erişim ana iş parçacığını kısa süre bloklayabilir.
     */
    fun createController(
        context: Context,
        monotonicClock: MonotonicClock,
        readinessProbe: ReadinessProbe,
        standbyReadiness: StandbyReadiness,
        log: AppLogger,
        // OSP-91 (K3): paketin kişi sayısı ve rıza verilmiş sağlık alanları (afetzede profili).
        packetInputs: PacketInputsSource,
        // OSP-103 (K4): yeni SOS yayına çıkmadan önce aktarıcının durması beklenir (en çok 3 sn).
        beforeSosBroadcast: suspend () -> Unit,
    ): StandbySosController {
        val appContext = context.applicationContext
        val store = DataStoreSosStateStore(produceFile = { appContext.preferencesDataStoreFile(DataStoreSosStateStore.FILE_NAME) })
        // OSP-88 (§3.5): yayıncı havuzsuz kurulur; denetleyici kurulduktan sonra attach() ile bağlanır. O ana
        // kadar gelen start (ör. SosActive geri yüklemesi) kanalda bekler.
        val broadcaster = BleSosBroadcaster(
            // Denetleyiciden ayrı tek yazar: iki aktör birbirini bekletmez (§3.3).
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
            radio = AndroidBleAdvertiser(appContext, log),
            btState = AndroidBluetoothStateSource(appContext),
            battery = AndroidBatteryReader(appContext),
            // K3: afetzede profilinden (OSP-91); her pakette güncel profil okunur.
            inputs = packetInputs,
            broadcastLog = JsonlBroadcastLog(
                writer = JsonlBroadcastLogWriter(
                    dir = appContext.filesDir,
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
                    log = log,
                ),
                wallClock = System::currentTimeMillis,
                clock = monotonicClock,
            ),
            clock = monotonicClock,
            wallClock = System::currentTimeMillis,
            log = log,
            // Review R1 (b): yalnızca tek bir yayın işlemi sürerken, en çok 10 sn'lik alışlarla.
            wakeLock = AndroidBroadcastWakeLock(appContext),
            // Q3 takibi (§12.5): kalp atışı/evre için kesin olmayan allow-while-idle alarmı; izin ve manifest yok.
            wakeAlarm = AndroidBroadcastWakeAlarm(appContext, log),
            beforeSession = beforeSosBroadcast,
        )
        val controller = StandbySosController(
            // Tek yazar: aktör ve zamanlayıcı aynı tek iş parçacıklı görünümde sırayla çalışır (§3.3).
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
            store = store,
            clock = monotonicClock,
            wallClock = System::currentTimeMillis,
            settings = store,
            host = AndroidStandbyHost(appContext, standbyReadiness),
            wakeLock = AndroidCountdownWakeLock(appContext),
            alert = NotifierCountdownAlert(SosAlertNotifier(appContext)),
            broadcaster = broadcaster,
            selfCheck = WorkManagerSelfCheckScheduler(appContext),
            log = log,
            // Review N3: tam hazırlık okuması yerine tek PowerManager çağrısı; okunamazsa probe'a düşülür.
            batteryExemptNow = { batteryExempt(appContext) ?: readinessProbe.snapshot().ignoringBatteryOptimizations },
            healthAlerts = NotificationHealthAlerts(StandbyNotifications(appContext)),
        )
        broadcaster.attach(controller::send)
        // Review M2: ekran ön plana gelince servis yoksa yeniden başlatılır (applicationContext = Application).
        (appContext as? Application)?.registerActivityLifecycleCallbacks(AppForegroundCallbacks(controller))
        return controller
    }

    private fun batteryExempt(context: Context): Boolean? = try {
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
    } catch (e: RuntimeException) {
        null
    }
}
