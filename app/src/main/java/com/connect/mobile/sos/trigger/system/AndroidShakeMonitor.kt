package com.connect.mobile.sos.trigger.system

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import com.connect.mobile.sos.trigger.ShakeDetectionResult
import com.connect.mobile.sos.trigger.ShakeDetector
import com.connect.mobile.sos.trigger.ShakeMonitorConfig
import com.connect.mobile.sos.trigger.ShakeMonitorPort
import com.connect.mobile.util.AppLogger

/**
 * OSP-90 (`FR-V-07`): Pil dostu, yapılandırılabilir örnekleme hızına ve ekran-kapalı (Doze)
 * uyandırma desteğine sahip ivmeölçer sarsıntı izleyicisi.
 *
 * Pil ve ekran-kapalı stratejisi:
 * - Sürekli wake-up ivmeölçer (`getDefaultSensor(TYPE_ACCELEROMETER, true)`) bilinçli olarak
 *   **kullanılmaz**; aksi hâlde donanım FIFO'su saniyede 1–2 kez CPU'yu uyandırarak telefonun
 *   derin uykuya geçmesini engeller.
 * - Bunun yerine tüm cihazlarda non-wake-up `TYPE_ACCELEROMETER` (uykuda CPU uyandırmadan
 *   sensör-hub tamponuna yazar) + düşük güçlü donanım uyandırma tetikleyicileri
 *   (`TYPE_MOTION_DETECT` wake-up + `TYPE_SIGNIFICANT_MOTION`) birlikte kaydedilir.
 *   `TYPE_MOTION_DETECT` masa üzerindeki sabit bir telefonun sarsılması gibi yerinde hareketlerde
 *   de işlemciyi uyandırırken, `TYPE_SIGNIFICANT_MOTION` bu sensörü sunmayan cihazlarda yedek
 *   uyandırma sağlar; telefon hareketsizken ikisi de sıfır CPU uyandırması üretir.
 * - Herhangi bir uyandırma tetikleyicisi ateşlendiğinde yalnızca [ShakeMonitorConfig.wakeWindowMs]
 *   (varsayılan 15 sn) süre sınırlı `PARTIAL_WAKE_LOCK` (`connect:shake-eval`) alınır,
 *   `manager.flush(listener)` ile biriken FIFO örnekleri [ShakeDetector]'a kronolojik olarak
 *   boşaltılır ve kilit bitmeden 1 sn önce ateşlenen tetikleyici uyanıkken yeniden kurulur.
 * - **Önemli güvenlik kuralı:** Uyandırma anında "öncesinde hareketsizdi" varsayımı **yapılmaz**;
 *   [ShakeDetector] yalnızca gerçek gelen sensör örnekleriyle hareketsizlik ön koşulunu doğrular.
 *
 * Eşzamanlılık kuralları:
 * - Yalnızca `SosState.Standby` durumunda başlatılır; diğer durumlarda sensör ve WakeLock bırakılır.
 * - Sensör olayları özel arka plan `HandlerThread`'inde işlenir; tüm IPC çağrıları `lock` dışındadır.
 */
class AndroidShakeMonitor(
    context: Context,
    private val detector: ShakeDetector,
    private val onShakeTriggered: () -> Unit,
    private val monitorConfig: ShakeMonitorConfig = ShakeMonitorConfig(),
    private val logger: AppLogger = AppLogger.NONE,
) : ShakeMonitorPort {

    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var running = false
    private var activeManager: SensorManager? = null
    private var activeListener: SensorEventListener? = null
    private var activeThread: HandlerThread? = null
    private var activeHandler: Handler? = null
    private var activeWakeTriggers: List<WakeTriggerBinding> = emptyList()
    private var activeWakeLock: PowerManager.WakeLock? = null

    override fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }

        val manager = try {
            appContext.getSystemService(SensorManager::class.java)
        } catch (_: RuntimeException) {
            null
        }
        val accelSensor = try {
            manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, false)
                ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } catch (_: RuntimeException) {
            null
        }
        if (manager == null || accelSensor == null) {
            synchronized(lock) { running = false }
            logger.debug("OSP-90 accelerometer unavailable; shake monitor stays inactive")
            return
        }

        val wakeTriggerSensors = buildList {
            try {
                manager.getDefaultSensor(Sensor.TYPE_MOTION_DETECT, true)?.let {
                    add("motion_detect" to it)
                }
            } catch (_: RuntimeException) {
                // Cihazda wake-up motion_detect yoksa sessizce geç.
            }
            try {
                manager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let {
                    add("significant_motion" to it)
                }
            } catch (_: RuntimeException) {
                // Cihazda significant_motion yoksa sessizce geç.
            }
        }

        val wakeLock = if (wakeTriggerSensors.isNotEmpty()) {
            try {
                appContext.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                    ?.apply { setReferenceCounted(false) }
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }

        val thread = HandlerThread(THREAD_NAME, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        detector.reset()

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (!running) return
                val values = event?.values ?: return
                if (values.size < 3) return
                val timestampMs = event.timestamp / NS_PER_MS
                val result = detector.onSample(values[0], values[1], values[2], timestampMs)
                if (result == ShakeDetectionResult.TRIGGERED) {
                    logger.debug("OSP-90 strong shaking detected")
                    try {
                        onShakeTriggered()
                    } catch (_: Exception) {
                        // Tetikleyici iletim hatası sensör dinleyicisini düşürmemeli.
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        val wakeBindings = wakeTriggerSensors.map { (triggerName, sensor) ->
            var bindingRef: WakeTriggerBinding? = null
            val rearmRunnable = Runnable {
                val currentBinding = bindingRef ?: return@Runnable
                val stillActive = synchronized(lock) {
                    running && activeWakeTriggers.any { it === currentBinding }
                }
                if (!stillActive) return@Runnable
                try {
                    manager.requestTriggerSensor(currentBinding.listener, currentBinding.sensor)
                } catch (_: RuntimeException) {
                    // Sensör servisi yeniden kurulamadıysa sessizce geç.
                }
            }
            val triggerListener = object : TriggerEventListener() {
                override fun onTrigger(event: TriggerEvent?) {
                    if (!running) return
                    logger.debug("OSP-90 wake trigger fired: $triggerName")
                    try {
                        wakeLock?.acquire(monitorConfig.wakeWindowMs)
                    } catch (_: RuntimeException) {
                        // WakeLock alınamazsa mevcut örnekleme ile devam et.
                    }
                    try {
                        manager.flush(listener)
                    } catch (_: RuntimeException) {
                        // FIFO flush desteklenmiyorsa sessizce geç.
                    }
                    val rearmDelayMs = (monitorConfig.wakeWindowMs - REARM_LEAD_MS).coerceAtLeast(1_000L)
                    handler.removeCallbacks(rearmRunnable)
                    handler.postDelayed(rearmRunnable, rearmDelayMs)
                }
            }
            WakeTriggerBinding(triggerName, sensor, triggerListener).also { bindingRef = it }
        }

        val cancelledBeforeRegister = synchronized(lock) {
            if (!running) {
                true
            } else {
                activeManager = manager
                activeListener = listener
                activeThread = thread
                activeHandler = handler
                activeWakeTriggers = wakeBindings
                activeWakeLock = wakeLock
                false
            }
        }
        if (cancelledBeforeRegister) {
            thread.quitSafely()
            return
        }

        val registered = try {
            manager.registerListener(
                listener,
                accelSensor,
                monitorConfig.samplingPeriodUs,
                monitorConfig.maxReportLatencyUs,
                handler,
            )
        } catch (_: RuntimeException) {
            false
        }

        val abortedDuringRegister = synchronized(lock) { !running || activeListener !== listener }
        if (!registered || abortedDuringRegister) {
            try {
                manager.unregisterListener(listener)
            } catch (_: RuntimeException) {
                // Sessizce temizle.
            }
            if (abortedDuringRegister) {
                thread.quitSafely()
            } else {
                stop()
            }
            return
        }

        val armedTriggerNames = buildList {
            for (binding in wakeBindings) {
                if (!running) break
                val armed = try {
                    manager.requestTriggerSensor(binding.listener, binding.sensor)
                } catch (_: RuntimeException) {
                    false
                }
                if (armed) add(binding.name)
            }
        }
        val abortedAfterArm = synchronized(lock) { !running || activeListener !== listener }
        if (abortedAfterArm) {
            for (binding in wakeBindings) {
                try {
                    manager.cancelTriggerSensor(binding.listener, binding.sensor)
                } catch (_: RuntimeException) {
                    // Sessizce temizle.
                }
            }
            return
        }

        val modeLabel = if (armedTriggerNames.isNotEmpty()) {
            "non-wakeup accel + wake triggers [${armedTriggerNames.joinToString(",")}]"
        } else {
            "non-wakeup accel"
        }
        logger.debug(
            "OSP-90 shake monitor started ($modeLabel, period=${monitorConfig.samplingPeriodUs}us, " +
                "batch=${monitorConfig.maxReportLatencyUs}us)",
        )
    }

    override fun stop() {
        val snapshot = synchronized(lock) {
            running = false
            val current = ActiveResources(
                manager = activeManager,
                listener = activeListener,
                thread = activeThread,
                handler = activeHandler,
                wakeTriggers = activeWakeTriggers,
                wakeLock = activeWakeLock,
            )
            activeManager = null
            activeListener = null
            activeThread = null
            activeHandler = null
            activeWakeTriggers = emptyList()
            activeWakeLock = null
            current
        }

        snapshot.handler?.removeCallbacksAndMessages(null)

        if (snapshot.manager != null && snapshot.listener != null) {
            try {
                snapshot.manager.unregisterListener(snapshot.listener)
            } catch (_: RuntimeException) {
                // Sensör servisi kapanmışsa sessizce geç.
            }
        }
        if (snapshot.manager != null) {
            for (binding in snapshot.wakeTriggers) {
                try {
                    snapshot.manager.cancelTriggerSensor(binding.listener, binding.sensor)
                } catch (_: RuntimeException) {
                    // Tetikleyici zaten kapanmışsa sessizce geç.
                }
            }
        }

        snapshot.wakeLock?.let { wl ->
            try {
                if (wl.isHeld) wl.release()
            } catch (_: RuntimeException) {
                // Kilit zaten süre aşımıyla bırakılmış olabilir.
            }
        }

        snapshot.thread?.quitSafely()
        detector.reset()
        if (snapshot.listener != null) {
            logger.debug("OSP-90 shake monitor stopped")
        }
    }

    private class WakeTriggerBinding(
        val name: String,
        val sensor: Sensor,
        val listener: TriggerEventListener,
    )

    private data class ActiveResources(
        val manager: SensorManager?,
        val listener: SensorEventListener?,
        val thread: HandlerThread?,
        val handler: Handler?,
        val wakeTriggers: List<WakeTriggerBinding>,
        val wakeLock: PowerManager.WakeLock?,
    )

    private companion object {
        const val THREAD_NAME = "ConnectShakeMonitor"
        const val WAKE_LOCK_TAG = "connect:shake-eval"
        const val REARM_LEAD_MS = 1_000L
        const val NS_PER_MS = 1_000_000L
    }
}
