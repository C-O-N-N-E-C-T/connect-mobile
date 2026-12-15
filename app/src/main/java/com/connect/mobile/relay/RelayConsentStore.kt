package com.connect.mobile.relay

import kotlinx.coroutines.flow.Flow

/**
 * OSP-104 (S6-5): onay metninin sürümü. Açıklama metni ANLAMCA değişirse artırılır; eski sürümle verilmiş
 * onay geçersiz sayılır ve kullanıcı onay sayfasını yeniden görür (K12).
 */
const val RELAY_CONSENT_VERSION = 1

/**
 * OSP-104 (S6-5): kullanıcının aktarıcı tercihleri. Varsayılan: onay yok, kapalı (AC-08: onaysız etkinleşme
 * %0). [consentVersion] / [consentAtMs] yalnızca onay verildiğinde dolar.
 */
data class RelaySettings(
    val consentVersion: Int? = null,
    val consentAtMs: Long? = null,
    val enabled: Boolean = false,
) {
    /** Onay, güncel açıklama sürümüyle verildiyse true. */
    val hasConsent: Boolean get() = consentVersion == RELAY_CONSENT_VERSION

    companion object {
        /** İlk kurulum ve okunamayan depo için. */
        val DEFAULT = RelaySettings()
    }
}

/**
 * OSP-104 (S6-5): aktarıcı onayının ve anahtarının kalıcı deposu. Yazma işlemleri hata durumunda
 * istisna fırlatır (ör. IOException); çağıran (ViewModel) denetleyiciye ancak yazma başarılıysa haber verir.
 */
interface RelayConsentStore {
    /** Güncel tercihler; okuma hatasında [RelaySettings.DEFAULT] yayar, asla çökmez. */
    val settings: Flow<RelaySettings>

    /**
     * Güncel sürümle onay verir ve anahtarı KAPALI yazar: yeni (ya da yenilenmiş) onay aktarımı kendiliğinden
     * başlatmaz; kullanıcı anahtarı ayrıca açar (açık rıza). Eski sürümden kalan `enabled = true` böylece silinir.
     */
    suspend fun giveConsent(nowMs: Long)

    /** Onayı geri çeker ve anahtarı da kapatır (H4 / S5). */
    suspend fun withdrawConsent()

    /**
     * Anahtarı yazar. Onay yokken `true` yazılamaz: [IllegalStateException] (FR-RL-01).
     * `false` her zaman yazılabilir.
     */
    suspend fun setEnabled(enabled: Boolean)
}
