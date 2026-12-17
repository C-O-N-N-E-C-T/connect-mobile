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
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.system.radioStateOf
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import com.connect.mobile.sos.broadcast.LegacyAdvertisement
import com.connect.mobile.util.AppLogger

/**
 * OSP-88 (#9): `AdvertisingSet` sarmalayıcısı (tasarım §4.1, §4.6.3). Her kuşak için ayrı bir
 * [AdvertisingSetCallback]; geri çağrılar süreç boyu tek, adanmış bir BLE iş parçacığında ([HandlerThread]) gelir
 * (review R13: ana iş parçacığındaki takılma işlem bekçisini tetiklemesin) ve yalnızca yayıncının kuyruğuna
 * aktarılır. Kuşak tablosu o iş parçacığında yazılıp yayıncı aktöründe okunduğu için eşzamanlıdır. Hiçbir yöntem
 * istisna atmaz: her SDK çağrısının istisnası [BleFailure]'a çevrilir.
 *
 * Set her zaman legacy, bağlanılamaz ve taranamazdır; ad ve TX gücü reklama eklenmez ([LegacyAdvertisement]
 * tanımı alan alan uygulanır). Kararlar `BleAdvertiserRules.kt`'de saftır (JVM testli). Yük baytları asla loglanmaz.
 */
class AndroidBleAdvertiser(context: Context, private val log: AppLogger) : BleAdvertiserPort {
    private val appContext = context.applicationContext
    private val sets = GenerationTable<SetCallback>()

    /** R13: ilk start'ta kurulur ve süreç boyunca yaşar (örnek başına; kurban StandbyModule'deki, aktarıcı AppContainer'daki ayrı örneği kullanır). */
    private val callbackHandler: Handler by lazy {
        Handler(HandlerThread(CALLBACK_THREAD).apply { start() }.looper)
    }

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
        var adapter: BluetoothAdapter? = null
        var advertiser: BluetoothLeAdvertiser? = null
        // Q5 ve izin sırası startPreflight'ta (saf, test edilir); burada yalnızca Android okumaları verilir.
        startPreflight(
            adapterPresent = {
                adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
                adapter != null
            },
            radioOn = { adapter?.let(::radioOn) == true },
            permissionGranted = ::advertisePermissionGranted,
            advertiserPresent = {
                advertiser = adapter?.bluetoothLeAdvertiser
                advertiser != null
            },
        )?.let { return it }
        val le = advertiser ?: return BleFailure.Other
        val callback = SetCallback(generation, callbacks)
        sets.put(generation, callback)
        val failure = try {
            le.startAdvertisingSet(
                parameters(params),
                advertiseData(manufacturerData),
                null as AdvertiseData?,
                null as PeriodicAdvertisingParameters?,
                null as AdvertiseData?,
                0,
                0,
                callback,
                // R13: Handler'lı aşırı yükleme, adanmış BLE iş parçacığıyla. Asla null verilmez (platform doğrudan
                // post eder). 88.7'deki Handler'sız aşırı yükleme ana döngüye gönderiyordu.
                callbackHandler,
            )
            null
        } catch (e: SecurityException) {
            BleFailure.PermissionDenied
        } catch (e: RuntimeException) {
            bleFailureOf(e)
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
            bleFailureOf(e)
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
            bleFailureOf(e)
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
            bleFailureOf(e)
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

    /** K1 tanımı ([LegacyAdvertisement.parameters]) Builder'a birebir uygulanır; hiçbir alan burada seçilmez. */
    private fun parameters(params: AdvParams): AdvertisingSetParameters {
        val spec = LegacyAdvertisement.parameters(params)
        return AdvertisingSetParameters.Builder()
            .setLegacyMode(spec.legacyMode)
            .setConnectable(spec.connectable)
            .setScannable(spec.scannable)
            .setInterval(spec.interval)
            .setTxPowerLevel(spec.txPowerLevel)
            .setIncludeTxPower(spec.includeTxPower)
            .build()
    }

    private fun advertiseData(manufacturerData: ByteArray): AdvertiseData {
        val spec = LegacyAdvertisement.data(manufacturerData)
        return AdvertiseData.Builder()
            .addManufacturerData(spec.companyId, spec.manufacturerData)
            .setIncludeDeviceName(spec.includeDeviceName)
            .setIncludeTxPowerLevel(spec.includeTxPowerLevel)
            .build()
    }

    private companion object {
        const val CALLBACK_THREAD = "connect-ble-callbacks"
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
