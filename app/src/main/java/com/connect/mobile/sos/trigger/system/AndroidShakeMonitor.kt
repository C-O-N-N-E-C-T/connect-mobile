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
 * OSP-90 (`FR-V-07`): Yapılandırılabilir örnekleme hızına ve ekran-kapalı (Doze) uyandırma
 * desteğine sahip ivmeölçer sarsıntı izleyicisi.
 *
 * Ekran kapalı / CPU uyku stratejisi:
 * 1. Önce donanım uyandırmalı (`wakeUp = true`) `TYPE_ACCELEROMETER` sensörünü dener.
 * 2. Donanımda wake-up ivmeölçer yoksa standart `TYPE_ACCELEROMETER`'a düşer ve düşük güçlü
 *    donanım uyandırma tetikleyicisi olan `TYPE_SIGNIFICANT_MOTION` ile eşler; hareket
 *    uyandırması geldiğinde yalnızca [ShakeMonitorConfig.wakeWindowMs] (varsayılan 15 sn) süre
 *    sınırlı `PARTIAL_WAKE_LOCK` alıp FIFO'yu boşaltır ve süre bitiminde tetikleyiciyi yeniden
 *    kurar (süresiz WakeLock asla tutulmaz).
 *
 * Eşzamanlılık kuralları:
 * - Yalnızca `SosState.Standby` durumunda başlatılır; diğer durumlarda sensör ve WakeLock bırakılır.
 * - Sensör olayları özel bir arka plan `HandlerThread`'inde işlenir (ana thread yükü sıfırdır).
 * - Tüm `SensorManager` / `PowerManager` IPC çağrıları `lock` dışında yapılır.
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
    private var activeSigMotionSensor: Sensor? = null
    private var activeTriggerListener: TriggerEventListener? = null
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
        val wakeUpAccel = try {
            manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        } catch (_: RuntimeException) {
            null
        }
        val accelSensor = wakeUpAccel ?: try {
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

        val sigMotionSensor = if (wakeUpAccel == null) {
            try {
                manager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }

        val wakeLock = if (sigMotionSensor != null) {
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

        var triggerListener: TriggerEventListener? = null
        if (sigMotionSensor != null) {
            val rearmRunnable = Runnable {
                val stillActive = synchronized(lock) { running && activeTriggerListener === triggerListener }
                if (!stillActive) return@Runnable
                val currentTrigger = triggerListener ?: return@Runnable
                try {
                    manager.requestTriggerSensor(currentTrigger, sigMotionSensor)
                } catch (_: RuntimeException) {
                    // Sensör servisi yeniden kurulamadıysa sessizce geç.
                }
            }
            triggerListener = object : TriggerEventListener() {
                override fun onTrigger(event: TriggerEvent?) {
                    if (!running) return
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
        }

        val cancelledBeforeRegister = synchronized(lock) {
            if (!running) {
                true
            } else {
                activeManager = manager
                activeListener = listener
                activeThread = thread
                activeHandler = handler
                activeSigMotionSensor = sigMotionSensor
                activeTriggerListener = triggerListener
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

        var sigMotionArmed = false
        if (sigMotionSensor != null && triggerListener != null) {
            sigMotionArmed = try {
                manager.requestTriggerSensor(triggerListener, sigMotionSensor)
            } catch (_: RuntimeException) {
                false
            }
        }

        val modeLabel = when {
            wakeUpAccel != null -> "wake-up accel"
            sigMotionArmed -> "accel + significant-motion wake"
            else -> "non-wake-up accel"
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
                sigMotionSensor = activeSigMotionSensor,
                triggerListener = activeTriggerListener,
                wakeLock = activeWakeLock,
            )
            activeManager = null
            activeListener = null
            activeThread = null
            activeHandler = null
            activeSigMotionSensor = null
            activeTriggerListener = null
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
        if (snapshot.manager != null && snapshot.sigMotionSensor != null && snapshot.triggerListener != null) {
            try {
                snapshot.manager.cancelTriggerSensor(snapshot.triggerListener, snapshot.sigMotionSensor)
            } catch (_: RuntimeException) {
                // Tetikleyici zaten kapanmışsa sessizce geç.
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

    private data class ActiveResources(
        val manager: SensorManager?,
        val listener: SensorEventListener?,
        val thread: HandlerThread?,
        val handler: Handler?,
        val sigMotionSensor: Sensor?,
        val triggerListener: TriggerEventListener?,
        val wakeLock: PowerManager.WakeLock?,
    )

    private companion object {
        const val THREAD_NAME = "ConnectShakeMonitor"
        const val WAKE_LOCK_TAG = "connect:shake-eval"
        const val REARM_LEAD_MS = 1_000L
        const val NS_PER_MS = 1_000_000L
    }
}
