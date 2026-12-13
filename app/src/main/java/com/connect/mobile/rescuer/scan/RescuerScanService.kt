package com.connect.mobile.rescuer.scan

import android.app.Notification
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.connect.mobile.ConnectApplication
import com.connect.mobile.rescuer.scan.system.RescuerScanNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * OSP-89 (FR-R-03, AC-18): Ekran açık ve kilitliyken çalışan kurtarıcı BLE tarama ön plan
 * servisi (`foregroundServiceType="connectedDevice"`).
 *
 * `startForeground` çağrısı öncesinde Android sürümüne göre [RescuerScanGate] (`SERVICE_START`)
 * kontrolünü çalıştırır; Android 14+ (`API 34+`) cihazlarda BT izni eksikse `startForeground`
 * çağrılmadan güvenli biçimde durur (`SecurityException` çökmesi olmaz).
 */
class RescuerScanService : Service() {

    private var scope: CoroutineScope? = null
    private var stateUpdates: Job? = null
    private var btReceiverRegistered = false

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            val app = application as? ConnectApplication ?: return
            when (state) {
                BluetoothAdapter.STATE_ON -> app.container.rescuerScanController.onBluetoothStateChanged(true)
                BluetoothAdapter.STATE_OFF -> app.container.rescuerScanController.onBluetoothStateChanged(false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            ContextCompat.registerReceiver(
                this,
                bluetoothReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            btReceiverRegistered = true
        } catch (_: RuntimeException) {
            btReceiverRegistered = false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val controller = container.rescuerScanController
        val notifications = RescuerScanNotifications(this).also { it.ensureChannel() }

        val gate = RescuerScanGate.check(
            container.rescuerScanProbe.snapshot(),
            ScanGatePurpose.SERVICE_START,
        )
        if (gate is RescuerScanGateResult.Blocked) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                enterForeground(notifications.foreground(RescuerScanState.Idle))
            }
            controller.onServiceBlocked(gate.reason)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!enterForeground(notifications.foreground(controller.state.value))) {
            controller.onServiceBlocked(RescuerScanError.SCAN_START_FAILED)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!controller.isDesiredActive()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val serviceScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
            scope = it
        }
        controller.onServiceStarted(serviceScope)

        if (stateUpdates == null) {
            stateUpdates = serviceScope.launch {
                controller.state
                    .distinctUntilChanged { old, new -> notificationKey(old) == notificationKey(new) }
                    .collect { notifications.updateForeground(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (btReceiverRegistered) {
            try {
                unregisterReceiver(bluetoothReceiver)
            } catch (_: IllegalArgumentException) {
                // Zaten kaldırılmışsa sessizce geç.
            }
            btReceiverRegistered = false
        }
        (application as? ConnectApplication)?.container?.rescuerScanController?.let {
            it.onServiceDestroyed()
        }
        scope?.cancel()
        scope = null
        stateUpdates = null
        super.onDestroy()
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(
            this,
            RescuerScanNotifications.NOTIFICATION_ID,
            notification,
            foregroundServiceType(),
        )
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun notificationKey(state: RescuerScanState): Any = when (state) {
        is RescuerScanState.Scanning -> "scanning"
        is RescuerScanState.Error -> state.reason
        RescuerScanState.Idle -> "idle"
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
}
