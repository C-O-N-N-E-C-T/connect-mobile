package com.connect.mobile.sos.broadcast.system

import com.connect.mobile.sos.broadcast.BleFailure

// OSP-88 review R11: AndroidBleAdvertiser'ın Android'siz karar mantığı. Android nesneleri JVM testinde
// kurulamadığı (android.jar taslakları) için kurallar burada saf tutulur ve bağdaştırıcı yalnızca uygular.

/**
 * `startAdvertisingSet` öncesi denetim sırası (tasarım §4.6.3, §12.3 Q5). Her okuma bir lambdadır; ilk başarısız
 * olan sonucu verir, hepsi geçerse null (= çağrı yapılabilir).
 *
 * 1. Adaptör okunamaz → Other; adaptör yok → NoAdapter (kalıcı NOT_SUPPORTED).
 * 2. Radyo açık değil → RadioNotOn.
 * 3. İzin yok (API ≥ 31 BLUETOOTH_ADVERTISE) → PermissionDenied.
 * 4. Yayıncı okunurken SecurityException → PermissionDenied; başka istisna ya da null yayıncı: radyo yeniden
 *    okunur; hâlâ açıksa NoAdvertiser (geçici, Q5), değilse RadioNotOn.
 */
internal fun startPreflight(
    adapterPresent: () -> Boolean,
    radioOn: () -> Boolean,
    permissionGranted: () -> Boolean,
    advertiserPresent: () -> Boolean,
): BleFailure? {
    val adapter = try {
        adapterPresent()
    } catch (e: RuntimeException) {
        return BleFailure.Other
    }
    if (!adapter) return BleFailure.NoAdapter
    if (!radioOn()) return BleFailure.RadioNotOn
    if (!permissionGranted()) return BleFailure.PermissionDenied
    val advertiser = try {
        advertiserPresent()
    } catch (e: SecurityException) {
        return BleFailure.PermissionDenied
    } catch (e: RuntimeException) {
        false
    }
    if (advertiser) return null
    return if (radioOn()) BleFailure.NoAdvertiser else BleFailure.RadioNotOn
}

/** Bir SDK çağrısının eşzamanlı istisnası → [BleFailure] (§4.6.3; R4: IAE geçici olarak eşlenir). */
internal fun bleFailureOf(e: RuntimeException): BleFailure = when (e) {
    is SecurityException -> BleFailure.PermissionDenied
    is IllegalArgumentException -> BleFailure.IllegalArgument
    is IllegalStateException -> BleFailure.IllegalState
    else -> BleFailure.Other
}

/**
 * Kuşak → geri çağrı tablosu. Ana/BLE iş parçacığında yazılır, yayıncı aktöründe okunur (eşzamanlı harita).
 * Durdurulan kuşağın kaydı onAdvertisingSetStopped'a kadar tutulur (geç başarı yeniden durdurulabilsin); onayı hiç
 * gelmeyen eski kayıtlar [keep] kuşaktan eskiyse yeni başlatmada budanır.
 */
internal class GenerationTable<T : Any>(private val keep: Int = KEEP_GENERATIONS) {
    private val map = java.util.concurrent.ConcurrentHashMap<Int, T>()

    operator fun get(generation: Int): T? = map[generation]

    /** Yeni kuşak eklenir; önce [keep] kuşaktan eski kayıtlar budanır. */
    fun put(generation: Int, value: T) {
        map.keys.filter { it < generation - keep }.forEach { map.remove(it) }
        map[generation] = value
    }

    /** Yalnızca kayıt hâlâ [value] ise siler. */
    fun remove(generation: Int, value: T) {
        map.remove(generation, value)
    }

    val generations: Set<Int> get() = map.keys.toSet()

    companion object {
        const val KEEP_GENERATIONS = 16
    }
}
