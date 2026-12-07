package com.connect.mobile.sos.broadcast

import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.readiness.RadioState

// OSP-88 (#9): BLE yayıncısının dış dünyaya açılan kapıları (tasarım §6.1). Android gerçekleri
// `sos/broadcast/system/` altındadır; JVM testlerinde sahteleri kullanılır. Bu dosya saf Kotlin'dir.

/**
 * Yayın seti parametreleri. Legacy, bağlanılamaz ve taranamaz olma kuralları bağdaştırıcıda sabittir.
 * [txPowerLevel] `AdvertisingSetParameters.TX_POWER_*` değeridir (Q1: her evrede HIGH = 1 dBm).
 */
data class AdvParams(val phase: AdvPhase, val txPowerLevel: Int)

/** `AdvertisingSetCallback` durum kodlarının saf karşılığı (eşleme: `system/AndroidBleAdvertiser.kt`). */
enum class BleStatus {
    SUCCESS,
    DATA_TOO_LARGE,
    TOO_MANY_ADVERTISERS,
    ALREADY_STARTED,
    INTERNAL_ERROR,
    FEATURE_UNSUPPORTED,
    UNKNOWN,
}

/** Bir Android çağrısında ters gidebilecek her şey (tasarım §4.6.3); [RetryPolicy.map] hataya çevirir. */
sealed interface BleFailure {
    /** Geri çağrıdan ya da eşzamanlı olarak gelen başarısız durum kodu. */
    data class Status(val status: BleStatus) : BleFailure

    /** Cihazda BluetoothAdapter yok (kalıcı, Q5). */
    data object NoAdapter : BleFailure

    /** Radyo açıkken `bluetoothLeAdvertiser` null (geçici, Q5). */
    data object NoAdvertiser : BleFailure

    /** Radyo açık değil. */
    data object RadioNotOn : BleFailure

    /** Ön denetimde izin yok ya da SecurityException. */
    data object PermissionDenied : BleFailure

    /** IllegalArgumentException (ör. "Legacy advertising data too big", OEM parametre reddi); geçici (R4). */
    data object IllegalArgument : BleFailure

    /** IllegalStateException (adaptör açık değil). */
    data object IllegalState : BleFailure

    /** İşlemin geri çağrısı süresinde gelmedi. */
    data object Watchdog : BleFailure

    /** Başka her RuntimeException. */
    data object Other : BleFailure
}

/**
 * Tek bir setin geri çağrıları. Bağdaştırıcı bunları herhangi bir iş parçacığından çağırabilir; yayıncı
 * yalnızca kuyruğa ekler. [generation] çağrının ait olduğu seti söyler (eski setinkiler atılır).
 */
interface BleCallbacks {
    fun onStarted(generation: Int, status: BleStatus, txDbm: Int)
    fun onDataSet(generation: Int, status: BleStatus)
    fun onParamsUpdated(generation: Int, status: BleStatus)
    fun onEnabled(generation: Int, enabled: Boolean, status: BleStatus)
    fun onStopped(generation: Int)
}

/**
 * İnce `AdvertisingSet` sarmalayıcısı. Her yöntem eşzamanlı bir hata ya da null döner (null = istendi,
 * sonuç [BleCallbacks] ile gelir). Hiçbir yöntem istisna atmaz.
 */
interface BleAdvertiserPort {
    fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure?
    fun setData(generation: Int, manufacturerData: ByteArray): BleFailure?
    fun setEnabled(generation: Int, enabled: Boolean): BleFailure?
    fun setParams(generation: Int, params: AdvParams): BleFailure?

    /** Asla istisna atmaz; bilinmeyen kuşak için etkisizdir. */
    fun stop(generation: Int): BleFailure?
}

/** K5: radyo durumu. [observe] yalnızca SosActive'de açık tutulur; dönen nesne kapatılınca alıcı kalkar. */
fun interface BluetoothStateSource {
    fun current(): RadioState
    fun observe(listener: (RadioState) -> Unit): AutoCloseable = AutoCloseable { }
}

/** Pil yüzdesi 0..100 (yuvarlanmamış) ya da okunamazsa null (tasarım §4.5.2). */
fun interface BatteryReader {
    fun percent(): Int?
}

/** K3: pakete giren profil girdileri. Kişi sayısı ve sağlık bilgisi asla loglanmaz. */
data class PacketInputs(val headcount: Int, val health: HealthInfo) {
    companion object {
        /** Profil yok: 1 kişi, sağlık baytları 00 00 00. */
        val NO_PROFILE = PacketInputs(headcount = 1, health = HealthInfo.NONE)
    }
}

/** K3: profil girdileri kapısı. OSP-91 birleşene kadar [NO_PROFILE]. */
fun interface PacketInputsSource {
    /** Güncel profil girdileri; yoksa NO_PROFILE. Asla önbellekten eski sağlık verisi döndürmez. */
    suspend fun current(): PacketInputs

    companion object {
        val NO_PROFILE = PacketInputsSource { PacketInputs.NO_PROFILE }
    }
}

/**
 * OSP-88 review R1 (b): yayıncının çok adımlı ya da eşzamansız bir işlemi (oturum başlangıcı, kurtarma
 * başlatması, K1 evre değişimi, veri güncellemesi, her yeniden deneme) sürerken CPU uykuya dalmasın diye süreli
 * kilit (Android'de PARTIAL_WAKE_LOCK, referans sayımsız). İşlemler arasında tutulmaz (tek istisna: kalp atışı
 * olayından #4'ün güncellemesine kadarki gidiş-dönüş, re-review F1); SosActive boyunca kilit yoktur (D18). Her
 * alış en çok [MAX_TIMEOUT_MS] sürer; yeniden almak süreyi yeniler. Hiçbir yöntem
 * yayıncıyı durduracak istisna atmamalıdır (yine de yayıncı yakalar).
 */
interface BroadcastWakeLock {
    fun acquire(timeoutMs: Long)
    fun release()

    companion object {
        /** Tek alışın üst sınırı (kullanıcı kararı R1 b: en çok 10 sn). */
        const val MAX_TIMEOUT_MS = 10_000L

        /** Kilitsiz (yalnızca kilidin konu olmadığı testler için). */
        val NONE = object : BroadcastWakeLock {
            override fun acquire(timeoutMs: Long) = Unit
            override fun release() = Unit
        }
    }
}

/**
 * OSP-88 Q3 takibi (kullanıcı, 2026-12-07; tasarım §12.5): derin Doze'da `delay` tabanlı zamanlayıcılar CPU
 * uyanana kadar ilerlemez. Bu kapı kalp atışı ve evre zamanlayıcılarının en erkeni için bir uyandırma ister
 * (Android'de kesin olmayan `setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)`, izin gerektirmez). Aynı anda en
 * çok bir alarm bekler: [schedule] öncekinin yerini alır. Alarm çalınca [schedule]'a verilen `onWake` herhangi
 * bir iş parçacığından (Android'de ana iş parçacığı) çağrılır ve kısa sürmelidir. Hiçbir yöntem istisna
 * atmamalıdır (yine de yayıncı yakalar).
 */
interface BroadcastWakeAlarm {
    /** [atElapsedMs] (elapsedRealtime) için tek alarmı kurar ya da yerini alır. */
    fun schedule(atElapsedMs: Long, onWake: () -> Unit)

    /** Bekleyen alarmı ve (varsa) alıcı kaydını kaldırır; alarm yoksa etkisizdir. */
    fun cancel()

    companion object {
        /** Alarmsız (yalnızca alarmın konu olmadığı testler için). */
        val NONE = object : BroadcastWakeAlarm {
            override fun schedule(atElapsedMs: Long, onWake: () -> Unit) = Unit
            override fun cancel() = Unit
        }
    }
}
