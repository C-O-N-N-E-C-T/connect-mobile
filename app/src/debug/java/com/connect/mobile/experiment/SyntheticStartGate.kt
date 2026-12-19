package com.connect.mobile.experiment

import com.connect.mobile.sos.SosState

/** Sentetik üretecin başlamayı reddetme nedenleri (debug ekranında İngilizce metin). */
enum class SyntheticRefusal {
    /** Telefonun kendi SOS'u geri sayımda ya da aktif. */
    SOS_ACTIVE,

    /** Aynı telefonda aktarıcı motoru çalışıyor. */
    RELAY_ACTIVE,

    /** Üreteç zaten çalışıyor. */
    ALREADY_RUNNING,

    /** Bluetooth çalışma zamanı izni yok (connectedDevice ön plan servisi 34+'da başlamaz). */
    PERMISSION_MISSING,

    /** Sistem ön plan servisini reddetti (ör. arka plandan başlatma). */
    START_REFUSED,
}

/**
 * OSP-108 (S6-9 madde 7): bir seferde tek yayıncı kullanıcısı. Sentetik üreteç, telefonun kendi SOS'u
 * Countdown / SosActive iken ya da aktarıcı çalışırken başlamaz. Off ve Standby'da (henüz yayın yok) başlar.
 */
object SyntheticStartGate {
    fun check(sosState: SosState, relayActive: Boolean, running: Boolean, permissionGranted: Boolean): SyntheticRefusal? =
        when {
            running -> SyntheticRefusal.ALREADY_RUNNING
            sosState is SosState.Countdown || sosState is SosState.SosActive -> SyntheticRefusal.SOS_ACTIVE
            relayActive -> SyntheticRefusal.RELAY_ACTIVE
            !permissionGranted -> SyntheticRefusal.PERMISSION_MISSING
            else -> null
        }
}
