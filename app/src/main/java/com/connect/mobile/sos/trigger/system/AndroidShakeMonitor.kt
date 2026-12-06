package com.connect.mobile.sos.trigger.system

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.connect.mobile.sos.trigger.ShakeDetectionResult
import com.connect.mobile.sos.trigger.ShakeDetector
import com.connect.mobile.sos.trigger.ShakeMonitorPort
import com.connect.mobile.util.AppLogger

/**
 * OSP-90 (`FR-V-07`): `TYPE_ACCELEROMETER` (50 Hz, 0.5 sn donanım batching) üzerinden
 * çalışan ivmeölçer sarsıntı izleyicisi.
 *
 * - Yalnızca `SosState.Standby` durumunda başlatılır; diğer durumlarda sensörü serbest bırakır.
 * - Sensör olaylarını özel bir arka plan `HandlerThread`'inde işler (ana thread yükü sıfırdır).
 * - Sistem `SensorManager` IPC çağrılarını `lock` dışında yapar ve ivmeölçersiz cihazda güvenli
 *   biçimde no-op davranır.
 */
class AndroidShakeMonitor(
    context: Context,
    private val detector: ShakeDetector,
    private val onShakeTriggered: () -> Unit,
    private val logger: AppLogger = AppLogger.NONE,
) : ShakeMonitorPort {

    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var running = false
    private var activeManager: SensorManager? = null
    private var activeListener: SensorEventListener? = null
    private var activeThread: HandlerThread? = null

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
        val sensor = try {
            manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } catch (_: RuntimeException) {
            null
        }
        if (manager == null || sensor == null) {
            synchronized(lock) { running = false }
            logger.debug("OSP-90 accelerometer unavailable; shake monitor stays inactive")
            return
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

        val cancelledBeforeRegister = synchronized(lock) {
            if (!running) {
                true
            } else {
                activeManager = manager
                activeListener = listener
                activeThread = thread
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
                sensor,
                SAMPLING_PERIOD_US,
                MAX_REPORT_LATENCY_US,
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
        logger.debug("OSP-90 shake monitor started (50Hz, 500ms FIFO batch)")
    }

    override fun stop() {
        val (manager, listener, thread) = synchronized(lock) {
            running = false
            val snapshot = Triple(activeManager, activeListener, activeThread)
            activeManager = null
            activeListener = null
            activeThread = null
            snapshot
        }
        if (manager != null && listener != null) {
            try {
                manager.unregisterListener(listener)
            } catch (_: RuntimeException) {
                // Sensör servisi kapanmışsa sessizce geç.
            }
        }
        thread?.quitSafely()
        detector.reset()
        if (listener != null) {
            logger.debug("OSP-90 shake monitor stopped")
        }
    }

    private companion object {
        const val THREAD_NAME = "ConnectShakeMonitor"
        const val SAMPLING_PERIOD_US = 20_000
        const val MAX_REPORT_LATENCY_US = 500_000
        const val NS_PER_MS = 1_000_000L
    }
}
