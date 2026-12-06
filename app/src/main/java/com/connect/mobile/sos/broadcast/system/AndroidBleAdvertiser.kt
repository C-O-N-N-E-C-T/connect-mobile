package com.connect.mobile.sos.broadcast.system

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.PeriodicAdvertisingParameters
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.system.radioStateOf
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import com.connect.mobile.util.AppLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * OSP-88 (#9): `AdvertisingSet` sarmalayıcısı (tasarım §4.1, §4.6.3). Her kuşak için ayrı bir
 * [AdvertisingSetCallback]; geri çağrılar ana iş parçacığında gelir (Handler'sız aşırı yükleme) ve yalnızca yayıncının
 * kuyruğuna aktarılır. Kuşak tablosu ana iş parçacığında yazılıp yayıncı aktöründe okunduğu için eşzamanlı
 * haritadır. Hiçbir yöntem istisna atmaz: her SDK çağrısının istisnası [BleFailure]'a çevrilir.
 *
 * Set her zaman legacy, bağlanılamaz ve taranamazdır; ad ve TX gücü reklama eklenmez. Yük baytları asla
 * loglanmaz.
 */
class AndroidBleAdvertiser(context: Context, private val log: AppLogger) : BleAdvertiserPort {
    private val appContext = context.applicationContext
    private val sets = ConcurrentHashMap<Int, SetCallback>()

    private inner class SetCallback(val generation: Int, val callbacks: BleCallbacks) : AdvertisingSetCallback() {
        @Volatile var set: AdvertisingSet? = null

        override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            set = advertisingSet
            log.debug("ble onAdvertisingSetStarted gen=$generation status=$status tx=$txPower")
            callbacks.onStarted(generation, bleStatusOf(status), txPower)
        }

        override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
            sets.remove(generation, this)
            set = null
            log.debug("ble onAdvertisingSetStopped gen=$generation")
            callbacks.onStopped(generation)
        }

        override fun onAdvertisingEnabled(advertisingSet: AdvertisingSet?, enable: Boolean, status: Int) {
            log.debug("ble onAdvertisingEnabled gen=$generation enable=$enable status=$status")
            callbacks.onEnabled(generation, enable, bleStatusOf(status))
        }

        override fun onAdvertisingDataSet(advertisingSet: AdvertisingSet?, status: Int) {
            log.debug("ble onAdvertisingDataSet gen=$generation status=$status")
            callbacks.onDataSet(generation, bleStatusOf(status))
        }

        override fun onAdvertisingParametersUpdated(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
            log.debug("ble onAdvertisingParametersUpdated gen=$generation status=$status tx=$txPower")
            callbacks.onParamsUpdated(generation, bleStatusOf(status))
        }
    }

    override fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure? {
        val adapter = try {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter
        } catch (e: RuntimeException) {
            return BleFailure.Other
        } ?: return BleFailure.NoAdapter
        if (!radioOn(adapter)) return BleFailure.RadioNotOn
        if (!advertisePermissionGranted()) return BleFailure.PermissionDenied
        val advertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (e: SecurityException) {
            return BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            null
        }
        // Q5: radyo açıkken null yayıncı geçicidir; radyo arada kapandıysa BLUETOOTH_OFF (AndroidReadinessProbe deseni).
        if (advertiser == null) return if (radioOn(adapter)) BleFailure.NoAdvertiser else BleFailure.RadioNotOn
        prune(generation)
        val callback = SetCallback(generation, callbacks)
        sets[generation] = callback
        val failure = try {
            advertiser.startAdvertisingSet(
                parameters(params),
                advertiseData(manufacturerData),
                null as AdvertiseData?,
                null as PeriodicAdvertisingParameters?,
                null as AdvertiseData?,
                0,
                0,
                // Handler'sız aşırı yükleme: platform geri çağrıları ana döngüye (main looper) gönderir. Açık bir
                // null Handler verilmez; platform ona doğrudan post edeceği için geri çağrılar hiç gelmeyebilir.
                callback,
            )
            null
        } catch (e: SecurityException) {
            BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            failureOf(e)
        }
        if (failure != null) sets.remove(generation, callback)
        return failure
    }

    override fun setData(generation: Int, manufacturerData: ByteArray): BleFailure? {
        val set = sets[generation]?.set ?: return BleFailure.Other
        return try {
            set.setAdvertisingData(advertiseData(manufacturerData))
            null
        } catch (e: SecurityException) {
            BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            failureOf(e)
        }
    }

    override fun setEnabled(generation: Int, enabled: Boolean): BleFailure? {
        val set = sets[generation]?.set ?: return BleFailure.Other
        return try {
            set.enableAdvertising(enabled, 0, 0)
            null
        } catch (e: SecurityException) {
            BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            failureOf(e)
        }
    }

    override fun setParams(generation: Int, params: AdvParams): BleFailure? {
        val set = sets[generation]?.set ?: return BleFailure.Other
        return try {
            set.setAdvertisingParameters(parameters(params))
            null
        } catch (e: SecurityException) {
            BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            failureOf(e)
        }
    }

    /** En iyi çaba: BT kapanırken istisna atabilir; kayıt, geç gelen başarıda yeniden durdurulabilsin diye tutulur. */
    override fun stop(generation: Int): BleFailure? {
        val callback = sets[generation] ?: return null
        try {
            advertiser()?.stopAdvertisingSet(callback)
        } catch (e: SecurityException) {
            log.debug("ble stopAdvertisingSet gen=$generation failed: SecurityException")
        } catch (e: RuntimeException) {
            log.debug("ble stopAdvertisingSet gen=$generation failed: ${e.javaClass.simpleName}")
        }
        return null
    }

    private fun advertiser(): BluetoothLeAdvertiser? = try {
        appContext.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser
    } catch (e: RuntimeException) {
        null
    }

    private fun radioOn(adapter: BluetoothAdapter): Boolean = try {
        radioStateOf(adapter.state) == RadioState.ON
    } catch (e: RuntimeException) {
        false
    }

    private fun advertisePermissionGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            ContextCompat.checkSelfPermission(appContext, ReadinessPermissions.BLUETOOTH_ADVERTISE) ==
                PackageManager.PERMISSION_GRANTED
        } catch (e: RuntimeException) {
            false
        }
    }

    /** Durması hiç onaylanmamış eski kuşak kayıtları sınırsız birikmesin. */
    private fun prune(current: Int) {
        sets.keys.filter { it < current - KEEP_GENERATIONS }.forEach { sets.remove(it) }
    }

    /** SecurityException her çağrıda ayrıca yakalanır (lint MissingPermission onu çağrının yanında görmeli). */
    private fun failureOf(e: RuntimeException): BleFailure = when (e) {
        is IllegalArgumentException -> BleFailure.IllegalArgument
        is IllegalStateException -> BleFailure.IllegalState
        else -> BleFailure.Other
    }

    private fun parameters(params: AdvParams): AdvertisingSetParameters = AdvertisingSetParameters.Builder()
        .setLegacyMode(true)
        .setConnectable(false)
        .setScannable(false)
        .setInterval(params.phase.interval)
        .setTxPowerLevel(params.txPowerLevel)
        .setIncludeTxPower(false)
        .build()

    private fun advertiseData(manufacturerData: ByteArray): AdvertiseData = AdvertiseData.Builder()
        .addManufacturerData(SosProtocol.COMPANY_ID, manufacturerData)
        .setIncludeDeviceName(false)
        .setIncludeTxPowerLevel(false)
        .build()

    private companion object {
        const val KEEP_GENERATIONS = 16
    }
}

/** `AdvertisingSetCallback` durum kodu → [BleStatus] (sabitler gömülür; JVM'de test edilir). */
internal fun bleStatusOf(code: Int): BleStatus = when (code) {
    AdvertisingSetCallback.ADVERTISE_SUCCESS -> BleStatus.SUCCESS
    AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> BleStatus.DATA_TOO_LARGE
    AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> BleStatus.TOO_MANY_ADVERTISERS
    AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED -> BleStatus.ALREADY_STARTED
    AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> BleStatus.INTERNAL_ERROR
    AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> BleStatus.FEATURE_UNSUPPORTED
    else -> BleStatus.UNKNOWN
}
