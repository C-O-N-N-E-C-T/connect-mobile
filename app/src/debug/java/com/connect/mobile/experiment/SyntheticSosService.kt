package com.connect.mobile.experiment

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.connect.mobile.ConnectApplication
import com.connect.mobile.R
import com.connect.mobile.sos.broadcast.system.AndroidBleAdvertiser
import com.connect.mobile.sos.broadcast.system.AndroidBluetoothStateSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom
import kotlin.random.asKotlinRandom

/**
 * OSP-108 (S6-9 madde 4): YALNIZCA debug derlemesindeki sentetik SOS üreteci (src/debug/AndroidManifest.xml:
 * connectedDevice, exported=false). Bildirim 9104. Yayın, kurbanınkinden ve aktarıcınınkinden ayrı bir
 * [AndroidBleAdvertiser] örneğiyle yapılır; zamanlama [SyntheticSchedule]'dadır. durationMin dolunca ya da Stop ile
 * durur; her iki durumda da yayın kapatılır ve `stop` satırları yazılır.
 *
 * OSP-103: çalışırken kısmi uyandırma kilidi tutulur (ekran kapalıyken CPU uyursa seq'ler zamanında çıkmaz). Telefonun
 * kendi SOS'u ya da aktarıcı başlarsa, Bluetooth kapanırsa çalışma [SyntheticOutcome.Aborted] ile biter.
 */
class SyntheticSosService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val hooks = container.experimentHooks as? DebugExperimentHooks
        if (intent?.action == ACTION_STOP || hooks == null) return stopNow()

        // startForegroundService sözleşmesi: önce ön plan, sonra karar (izin yoksa kapı zaten reddetti).
        if (!enterForeground()) {
            hooks.onSyntheticRefused(SyntheticRefusal.START_REFUSED)
            return stopNow()
        }
        if (job?.isActive == true) return START_NOT_STICKY

        hooks.refusalAtServiceStart()?.let { refusal ->
            hooks.onSyntheticRefused(refusal)
            return stopNow()
        }
        val env = hooks.environment()
        val config = hooks.syntheticConfig()
        val schedule = SyntheticSchedule(
            config = config,
            advertiser = AndroidBleAdvertiser(applicationContext, env.log),
            log = SyntheticLog(
                append = SyntheticLog.fileAppender(File(filesDir, SyntheticLog.FILE_NAME)) {
                    env.log.debug("OSP-108 synthetic_log write failed: ${it.javaClass.simpleName}")
                },
                wallClock = env::wallClockMs,
                elapsedClock = env::elapsedRealtimeMs,
            ),
            clock = env::elapsedRealtimeMs,
            random = SecureRandom().asKotlinRandom(),
            abortSignals = syntheticAbortSignals(
                sos = container.sosController.state,
                relayRunning = container.relayRunner.running,
                radio = AndroidBluetoothStateSource(applicationContext).states(),
            ),
            onFailures = hooks::onSyntheticFailures,
        )
        hooks.onSyntheticStarted(schedule.sessions.map { it.sessionId })
        env.log.debug("OSP-108 synthetic start sessions=${schedule.sessions.size} rate=${config.ratePerMin}")
        job = scope.launch {
            val outcome = awake(config.durationMs + WAKE_LOCK_MARGIN_MS) { schedule.run() }
            // OSP-108 düzeltmesi: bitiş ana iş parçacığında, onStartCommand ile sırayla. Durum "Finished" olmadan yeni
            // Start verilemez (kapı Running'i reddeder). Sonra gelen Start bu adımdan sonra işlenir: job boşaltıldığı
            // için "zaten çalışıyor" sayılmaz ve stopSelf(startId) daha yeni bir başlatmayı durdurmaz (stopSelf()
            // durdururdu ve yeni çalışma sessizce kaybolurdu).
            withContext(Dispatchers.Main.immediate) {
                hooks.onSyntheticFinished(outcome)
                env.log.debug("OSP-108 synthetic finished: $outcome")
                job = null
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // İptal: SyntheticSchedule.run'ın finally'si yayını durdurur ve stop satırlarını yazar.
        scope.cancel()
        (application as ConnectApplication).container.experimentHooks.let { (it as? DebugExperimentHooks)?.onServiceGone() }
        removeForeground()
        super.onDestroy()
    }

    /** [block] bitince, iptal edilince ya da en geç [timeoutMs] sonra kilit bırakılır. */
    private suspend fun <T> awake(timeoutMs: Long, block: suspend () -> T): T {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
        lock.acquire(timeoutMs)
        try {
            return block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun stopNow(): Int {
        removeForeground()
        stopSelf()
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), foregroundServiceType())
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun removeForeground() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: RuntimeException) {
            // Ön planda değilse sessizce geç.
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.experiment_channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_relay)
            .setContentTitle(getString(R.string.experiment_notification_title))
            .setContentText(getString(R.string.experiment_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    companion object {
        const val ACTION_START = "com.connect.mobile.experiment.action.SYNTHETIC_START"
        const val ACTION_STOP = "com.connect.mobile.experiment.action.SYNTHETIC_STOP"
        const val CHANNEL_ID = "experiment_debug"
        private const val WAKE_LOCK_TAG = "connect:synthetic-sos"
        private const val WAKE_LOCK_MARGIN_MS = 60_000L

        /** Jira S6-9 madde 4; e4-relay-contracts §6 (9101/9102 kurban, 9103 aktarıcı). */
        const val NOTIFICATION_ID = 9104

        fun intent(context: Context, action: String): Intent =
            Intent(context, SyntheticSosService::class.java).setAction(action)
    }
}
