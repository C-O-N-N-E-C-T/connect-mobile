package com.connect.mobile.sos.broadcast

import com.connect.mobile.sos.AdvertisingError

/** K5 hata sınıfları (tasarım §4.6.4). */
enum class ErrorClass {
    /** TOO_MANY_ADVERTISERS, INTERNAL_ERROR: 5 sn / 15 sn / 60 sn, sonra her kalp atışında; asla vazgeçilmez. */
    TRANSIENT,

    /** PERMISSION_MISSING: zamanlayıcı yok, her kalp atışında yeniden denenir. */
    PERMISSION,

    /** BLUETOOTH_OFF: radyo ON olunca denenir. */
    WAIT_FOR_RADIO,

    /** NOT_SUPPORTED, DATA_TOO_LARGE: bu oturumda yeniden denenmez; gösterilir ve loglanır. */
    PERMANENT,
}

/**
 * OSP-88 (K5): hata eşlemesi ve yeniden deneme merdiveni (saf). §12.3 Q5: radyo açıkken yayıncının null
 * olması geçicidir (INTERNAL_ERROR); BluetoothAdapter'ın hiç olmaması kalıcıdır (NOT_SUPPORTED). §12.4 R4:
 * Android'in eşzamanlı IllegalArgumentException'ı geçicidir (INTERNAL_ERROR).
 */
object RetryPolicy {
    val LADDER_MS = longArrayOf(5_000L, 15_000L, 60_000L)

    fun map(f: BleFailure): AdvertisingError = when (f) {
        is BleFailure.Status -> when (f.status) {
            BleStatus.DATA_TOO_LARGE -> AdvertisingError.DATA_TOO_LARGE
            BleStatus.TOO_MANY_ADVERTISERS -> AdvertisingError.TOO_MANY_ADVERTISERS
            BleStatus.FEATURE_UNSUPPORTED -> AdvertisingError.NOT_SUPPORTED
            // ALREADY_STARTED için ayrı hata yok; SUCCESS buraya hata olarak gelmemeli (savunma amaçlı).
            BleStatus.ALREADY_STARTED, BleStatus.INTERNAL_ERROR, BleStatus.UNKNOWN, BleStatus.SUCCESS ->
                AdvertisingError.INTERNAL_ERROR
        }
        BleFailure.NoAdapter -> AdvertisingError.NOT_SUPPORTED
        BleFailure.NoAdvertiser -> AdvertisingError.INTERNAL_ERROR
        BleFailure.RadioNotOn, BleFailure.IllegalState -> AdvertisingError.BLUETOOTH_OFF
        BleFailure.PermissionDenied -> AdvertisingError.PERMISSION_MISSING
        // Review R4: Android'in IllegalArgumentException'ı (boyut dışında da atılır: geri çağrı zaten bağlı, OEM
        // parametre reddi) geçicidir; gerçek boyut aşımını yayıncı Android'e gitmeden kendisi yakalar (kalıcı).
        BleFailure.IllegalArgument, BleFailure.Watchdog, BleFailure.Other -> AdvertisingError.INTERNAL_ERROR
    }

    fun classify(e: AdvertisingError): ErrorClass = when (e) {
        AdvertisingError.TOO_MANY_ADVERTISERS, AdvertisingError.INTERNAL_ERROR -> ErrorClass.TRANSIENT
        AdvertisingError.PERMISSION_MISSING -> ErrorClass.PERMISSION
        AdvertisingError.BLUETOOTH_OFF -> ErrorClass.WAIT_FOR_RADIO
        AdvertisingError.NOT_SUPPORTED, AdvertisingError.DATA_TOO_LARGE -> ErrorClass.PERMANENT
    }

    /** Art arda n'inci başarısızlıktan (1'den başlar) sonraki zamanlayıcı gecikmesi; null = kalp atışı/ON bekle. */
    fun ladderDelayMs(cls: ErrorClass, consecutiveFailures: Int): Long? =
        if (cls == ErrorClass.TRANSIENT && consecutiveFailures in 1..LADDER_MS.size) {
            LADDER_MS[consecutiveFailures - 1]
        } else {
            null
        }
}
