package com.connect.mobile.ble.scan.system

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.util.AppLogger

/**
 * OSP-89 / OSP-107: Donanım `ScanFilter` (üretici kimliği `0xFFFF` + `"CN"` maskesi) kullanarak
 * ekran açık ve kilitliyken çalışan ortak Android BLE tarayıcısı (kurtarıcı ve aktarıcı tarafından paylaşılır).
 *
 * `startScan` / `stopScan` çağrıları öncesinde çağıran katman (ör. `RescuerScanGate`) tarafından
 * izin ön koşulları doğrulanır ve ayrıca `SecurityException` / `IllegalStateException` yakalanarak çökme önlenir.
 *
 * @param scanMode Android `ScanSettings.SCAN_MODE_*` değeri (varsayılan `SCAN_MODE_BALANCED`).
 */
class AndroidBleScanner(
    context: Context,
    private val logger: AppLogger = AppLogger.NONE,
    private val scanMode: Int = ScanSettings.SCAN_MODE_BALANCED,
) : BleScannerPort {

    init {
        require(scanMode in VALID_SCAN_MODES) { "Geçersiz BLE scanMode: $scanMode" }
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null

    @SuppressLint("MissingPermission")
    override fun start(
        onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
        onError: (errorCode: Int) -> Unit,
    ): Boolean {
        stop()

        val adapter = try {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter
        } catch (e: RuntimeException) {
            logger.debug("OSP-89 BLE adapter read failed: ${e.javaClass.simpleName}")
            return false
        }
        if (adapter == null || !adapter.isEnabled) return false

        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (e: RuntimeException) {
            logger.debug("OSP-89 BLE scanner unavailable: ${e.javaClass.simpleName}")
            return false
        } ?: return false

        val filter = ScanFilter.Builder()
            .setManufacturerData(
                SosProtocol.COMPANY_ID,
                SosProtocol.magic(),
                SosProtocol.magicMask(),
            )
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0L)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(SosProtocol.COMPANY_ID)?.copyOf()
                onFrame(SosProtocol.COMPANY_ID, data, result.rssi)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) {
                    val data = result.scanRecord?.getManufacturerSpecificData(SosProtocol.COMPANY_ID)?.copyOf()
                    onFrame(SosProtocol.COMPANY_ID, data, result.rssi)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                logger.debug("OSP-89 BLE scan failed with errorCode=$errorCode")
                onError(errorCode)
            }
        }

        return try {
            synchronized(lock) {
                activeScanner = scanner
                activeCallback = callback
            }
            scanner.startScan(listOf(filter), settings, callback)
            logger.debug("OSP-89/OSP-107 BLE scan started with hardware ScanFilter (0xFFFF + CN), scanMode=$scanMode")
            true
        } catch (e: SecurityException) {
            logger.debug("OSP-89 BLE scan denied: ${e.javaClass.simpleName}")
            clearActiveIfMatching(callback)
            false
        } catch (e: IllegalStateException) {
            logger.debug("OSP-89 BLE scan illegal state: ${e.javaClass.simpleName}")
            clearActiveIfMatching(callback)
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        val (scanner, callback) = synchronized(lock) {
            val s = activeScanner
            val c = activeCallback
            activeScanner = null
            activeCallback = null
            s to c
        }
        if (scanner != null && callback != null) {
            try {
                scanner.stopScan(callback)
                logger.debug("OSP-89 BLE scan stopped")
            } catch (_: SecurityException) {
                // İzin kaldırılmış veya adaptör kapanmışsa sessizce temizle.
            } catch (_: IllegalStateException) {
                // Bluetooth adaptörü durduysa Android stopScan IllegalStateException atabilir.
            }
        }
    }

    private fun clearActiveIfMatching(callback: ScanCallback) {
        synchronized(lock) {
            if (activeCallback === callback) {
                activeScanner = null
                activeCallback = null
            }
        }
    }

    private companion object {
        val VALID_SCAN_MODES = setOf(
            ScanSettings.SCAN_MODE_OPPORTUNISTIC,
            ScanSettings.SCAN_MODE_LOW_POWER,
            ScanSettings.SCAN_MODE_BALANCED,
            ScanSettings.SCAN_MODE_LOW_LATENCY,
        )
    }
}
