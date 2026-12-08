package com.connect.mobile.victim.profile

import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.connect.mobile.data.session.AeadSupplier
import com.connect.mobile.data.session.EncryptedPreferencesSerializer
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException

/** Afetzede profilinin kalıcı deposu. Silme, geri çekme ve güncelleme bu arayüz üzerinden yapılır. */
interface VictimProfileStore {
    /** Kayıt yoksa null (ilk kurulum). */
    suspend fun read(): VictimProfile?
    suspend fun write(profile: VictimProfile)
    suspend fun clear()
}

/**
 * Profilin şifreli DataStore'daki hâli (OSP-75 Tink deseni). Her alan ayrı anahtarda; "değer yok" ile
 * "değer var" anahtarın varlığıyla ayrılır. Rıza bitleri ayrı tutulur: rıza açık ama değer boşsa bile doğru
 * temsil edilir. Dosya ilk kurulumda yoktur; bozuk dosya boş sayılır (ReplaceFileCorruptionHandler).
 */
class DataStoreVictimProfileStore(
    private val dataStore: DataStore<Preferences>,
    private val produceFile: (() -> File)? = null,
) : VictimProfileStore {

    /**
     * Şifreli silme başarısız olup dosya doğrudan silindiğinde true. DataStore'un bellekteki eski kopyası
     * bu durumda geri dönmesin (ör. yayıncı okurken) diye sonraki başarılı yazmaya kadar okuma "kayıt yok" döner.
     */
    @Volatile private var wipedOutsideDataStore = false

    override suspend fun read(): VictimProfile? {
        if (wipedOutsideDataStore) return null
        val p = dataStore.data.first()
        val headcount = p[HEADCOUNT] ?: return null
        val shareBits = p[SHARE_BITS] ?: 0
        return VictimProfile(
            headcount = headcount,
            bloodType = p[BLOOD_TYPE]?.let { BloodType.fromCode(it) },
            ageGroup = p[AGE_GROUP]?.let { AgeGroup.fromCode(it) },
            gender = p[GENDER]?.let { Gender.fromCode(it) },
            allergies = Allergy.entries.filter { (p[ALLERGY_FLAGS] ?: 0) and it.bit != 0 }.toSet(),
            chronicConditions = ChronicCondition.entries.filter { (p[CHRONIC_FLAGS] ?: 0) and it.bit != 0 }.toSet(),
            emergencyContact = p[EMERGENCY_CONTACT].orEmpty(),
            share = ShareSettings(
                bloodType = shareBits and BIT_BLOOD != 0,
                ageGroup = shareBits and BIT_AGE != 0,
                gender = shareBits and BIT_GENDER != 0,
                allergies = shareBits and BIT_ALLERGIES != 0,
                chronic = shareBits and BIT_CHRONIC != 0,
            ),
        )
    }

    override suspend fun write(profile: VictimProfile) {
        dataStore.edit { p ->
            p[HEADCOUNT] = profile.headcount
            profile.bloodType?.let { p[BLOOD_TYPE] = it.code } ?: p.remove(BLOOD_TYPE)
            profile.ageGroup?.let { p[AGE_GROUP] = it.code } ?: p.remove(AGE_GROUP)
            profile.gender?.let { p[GENDER] = it.code } ?: p.remove(GENDER)
            p[ALLERGY_FLAGS] = profile.allergies.fold(0) { acc, a -> acc or a.bit }
            p[CHRONIC_FLAGS] = profile.chronicConditions.fold(0) { acc, c -> acc or c.bit }
            p[EMERGENCY_CONTACT] = profile.emergencyContact
            p[SHARE_BITS] = shareBits(profile.share)
        }
        // Yazma her anahtarı baştan belirler; DataStore'daki eski kopyadan veri sızmaz.
        wipedOutsideDataStore = false
    }

    /**
     * KVKK silme hakkı. Önce şifreli DataStore üzerinden silinir. Bu, mevcut dosyanın şifresini çözmeyi ve
     * yeniden şifrelemeyi gerektirir; Keystore geçici hatasında (IOException) başarısız olur. O durumda okunamayan
     * dosya doğrudan silinir. Dosya da silinemezse hata çağırana iletilir (ekran "silinemedi" gösterir).
     */
    override suspend fun clear() {
        try {
            dataStore.edit { it.clear() }
            wipedOutsideDataStore = false
        } catch (e: IOException) {
            val file = produceFile?.invoke() ?: throw e
            if (file.exists() && !file.delete()) throw e
            wipedOutsideDataStore = true
        }
    }

    private fun shareBits(s: ShareSettings): Int {
        var bits = 0
        if (s.bloodType) bits = bits or BIT_BLOOD
        if (s.ageGroup) bits = bits or BIT_AGE
        if (s.gender) bits = bits or BIT_GENDER
        if (s.allergies) bits = bits or BIT_ALLERGIES
        if (s.chronic) bits = bits or BIT_CHRONIC
        return bits
    }

    companion object {
        /** -> files/datastore/connect_victim_profile.enc */
        const val FILE_NAME = "connect_victim_profile.enc"
        val ASSOCIATED_DATA: ByteArray = "connect_victim_profile.v1".toByteArray(Charsets.UTF_8)

        private val HEADCOUNT = intPreferencesKey("profile_headcount")
        private val BLOOD_TYPE = intPreferencesKey("profile_blood_type")
        private val AGE_GROUP = intPreferencesKey("profile_age_group")
        private val GENDER = intPreferencesKey("profile_gender")
        private val ALLERGY_FLAGS = intPreferencesKey("profile_allergy_flags")
        private val CHRONIC_FLAGS = intPreferencesKey("profile_chronic_flags")
        private val EMERGENCY_CONTACT = stringPreferencesKey("profile_emergency_contact")
        private val SHARE_BITS = intPreferencesKey("profile_share_bits")

        private const val BIT_BLOOD = 0x01
        private const val BIT_AGE = 0x02
        private const val BIT_GENDER = 0x04
        private const val BIT_ALLERGIES = 0x08
        private const val BIT_CHRONIC = 0x10

        fun create(
            produceFile: () -> File,
            aeadSupplier: AeadSupplier,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ): DataStoreVictimProfileStore = DataStoreVictimProfileStore(
            dataStore = PreferenceDataStoreFactory.create(
                storage = FileStorage(
                    serializer = EncryptedPreferencesSerializer(aeadSupplier, ASSOCIATED_DATA),
                    produceFile = produceFile,
                ),
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ),
            produceFile = produceFile,
        )
    }
}
