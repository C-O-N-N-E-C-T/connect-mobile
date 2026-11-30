package com.connect.mobile.victim.profile

import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo

/**
 * OSP-91 (E1, FR-V-01..03, AC-21, AC-27): afetzede profili. Yerel, hesap gerektirmez; şifreli DataStore'da
 * saklanır. UI bu temiz modeli kullanır; bit paketleme #1 kodlayıcıdadır ([toHealthInfo]).
 *
 * Kurallar:
 * - Her paylaşılabilir (BLE) alanın ayrı rıza anahtarı vardır ve varsayılanı KAPALIDIR ([ShareSettings]).
 * - Rıza kapalıysa alan BLE'ye hiç girmez (null). Alan değeri olmadan rıza açılırsa "işaretsiz" olarak gider.
 * - Acil durum kişisi asla BLE ile paylaşılmaz; yalnızca yerelde tutulur.
 */
data class VictimProfile(
    val headcount: Int = HEADCOUNT_DEFAULT,
    val bloodType: BloodType? = null,
    val ageGroup: AgeGroup? = null,
    val gender: Gender? = null,
    val allergies: Set<Allergy> = emptySet(),
    val chronicConditions: Set<ChronicCondition> = emptySet(),
    val emergencyContact: String = "",
    val share: ShareSettings = ShareSettings(),
) {
    /** BLE'ye giden sağlık bilgisi. Rıza kapalıysa ilgili alan null kalır (bit ve veri 0). */
    fun toHealthInfo(): HealthInfo = HealthInfo(
        bloodType = if (share.bloodType) bloodType ?: BloodType.UNSPECIFIED else null,
        ageGroup = if (share.ageGroup) ageGroup ?: AgeGroup.UNSPECIFIED else null,
        gender = if (share.gender) gender ?: Gender.UNSPECIFIED else null,
        allergies = if (share.allergies) allergies else null,
        chronicConditions = if (share.chronic) chronicConditions else null,
    )

    /**
     * Rıza geri çekildi: tüm paylaşım anahtarları kapanır ve paylaşılmış sağlık değerleri yerelden silinir.
     * Kişi sayısı ve acil durum kişisi korunur (bunlar sağlık verisi değildir; acil durum kişisi BLE'ye
     * gitmez). Geri çekilen veri bir daha BLE'ye gitmez; önceden yayınlanmış kopyalar geri alınamaz (AC-27).
     */
    fun withdrawConsents(): VictimProfile = copy(
        bloodType = null,
        ageGroup = null,
        gender = null,
        allergies = emptySet(),
        chronicConditions = emptySet(),
        share = ShareSettings(),
    )

    companion object {
        const val HEADCOUNT_MIN = 1
        const val HEADCOUNT_MAX = 255
        const val HEADCOUNT_DEFAULT = 1

        /** Hiç veri yok: kişi sayısı 1, tüm rızalar kapalı. Silme ve ilk kurulum bu değeri kullanır. */
        val DEFAULT = VictimProfile()

        fun isValidHeadcount(value: Int): Boolean = value in HEADCOUNT_MIN..HEADCOUNT_MAX
    }
}

/** Her BLE alanı için bağımsız rıza. Hepsi varsayılan olarak kapalıdır. */
data class ShareSettings(
    val bloodType: Boolean = false,
    val ageGroup: Boolean = false,
    val gender: Boolean = false,
    val allergies: Boolean = false,
    val chronic: Boolean = false,
) {
    /** Herhangi bir rıza açık mı; geri çekme ve silme için kullanılır. */
    val anyEnabled: Boolean
        get() = bloodType || ageGroup || gender || allergies || chronic
}
