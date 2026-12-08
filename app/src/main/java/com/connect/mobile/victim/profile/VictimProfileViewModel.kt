package com.connect.mobile.victim.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Paylaşım anahtarlarının hangisinin değiştiğini belirtir. */
enum class ShareField { BLOOD_TYPE, AGE_GROUP, GENDER, ALLERGIES, CHRONIC }

/**
 * OSP-91: profil ekranının durumu ve eylemleri. Her değişiklik hemen depoya yazılır.
 *
 * SOS aktifken yayına giden içerik (kişi sayısı ya da rıza verilmiş sağlık alanları) DİSKTE değişirse, yazma
 * bittikten SONRA [SosEvent.ProfileChanged] gönderilir; yayıncı yeni seq'in paketini o anda depodan okur (OSP-88).
 * Yayına girmeyen değişiklikler (ör. acil durum kişisi) bildirim üretmez, seq boşuna artmaz.
 *
 * Hatalar uygulamayı çökertmez:
 * - Kayıt başarısız olursa ekran diskteki son kayda döner (yanlış bilgi göstermez) ve [saveFailed] true olur;
 *   kullanıcı aynı değişikliği yeniden yapabilir. Sonraki başarılı kayıtta uyarı kapanır.
 * - Okuma başarısız olursa [loadFailed] true olur, düzenleme kapalı kalır (okunamayan kayıt boş profille ezilmez).
 *   [retryLoad] yeniden dener. Profili silme (KVKK silme hakkı) okuma başarısızken de yapılabilir.
 */
class VictimProfileViewModel(
    private val store: VictimProfileStore,
    private val sos: SosController,
) : ViewModel() {

    private val _profile = MutableStateFlow(VictimProfile.DEFAULT)
    val profile: StateFlow<VictimProfile> = _profile.asStateFlow()

    private val _loaded = MutableStateFlow(false)

    /** Diskteki profil okunana kadar false. Bu sürede yapılan değişiklikler yok sayılır (kayıt boş profille ezilmesin). */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _loadFailed = MutableStateFlow(false)

    /** Profil okunamadı; ekran "Tekrar dene" düğmesiyle uyarı gösterir. */
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    private val _saveFailed = MutableStateFlow(false)

    /** Son kayıt denemesi başarısız oldu; ekran uyarı gösterir. Sonraki başarılı kayıtta false olur. */
    val saveFailed: StateFlow<Boolean> = _saveFailed.asStateFlow()

    private val _deleteFailed = MutableStateFlow(false)

    /**
     * Profil silinemedi. Okuma hatası uyarısıyla birlikte de gösterilir: kullanıcı silindiğini sanmamalı (KVKK).
     * Sonraki başarılı kayıt ya da silmede false olur.
     */
    val deleteFailed: StateFlow<Boolean> = _deleteFailed.asStateFlow()

    /** Diskte olduğu bilinen son profil. Okuma başarısızken bilinmez (null). */
    private var lastSaved: VictimProfile? = null

    /** Yazmalar sırayla yapılır; [lastSaved] ve bildirimler disk sırasına uyar. */
    private val writeLock = Mutex()

    /** Henüz bitmemiş yazma sayısı. Yalnızca ana iş parçacığında değişir. */
    private var pendingWrites = 0

    private var loading = false

    init {
        load()
    }

    /** Okuma hatasından sonra profili yeniden okumayı dener. */
    fun retryLoad() {
        if (_loaded.value || pendingWrites > 0) return
        load()
    }

    private fun load() {
        if (loading) return
        loading = true
        // Okuma sürerken loaded ve loadFailed ikisi de false: silme düğmesi pasif olur, istek sessizce kaybolmaz.
        _loadFailed.value = false
        viewModelScope.launch {
            try {
                val stored = store.read() ?: VictimProfile.DEFAULT
                lastSaved = stored
                _profile.value = stored
                _loaded.value = true
                _loadFailed.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Okunamayan kaydın üzerine yazılmaz: loaded false kalır, düzenleme kapalıdır.
                _loadFailed.value = true
            } finally {
                loading = false
            }
        }
    }

    fun setHeadcount(value: Int) {
        if (!VictimProfile.isValidHeadcount(value)) return
        update { it.copy(headcount = value) }
    }

    fun setBloodType(value: BloodType?) = update { it.copy(bloodType = value) }
    fun setAgeGroup(value: AgeGroup?) = update { it.copy(ageGroup = value) }
    fun setGender(value: Gender?) = update { it.copy(gender = value) }

    fun toggleAllergy(allergy: Allergy) = update {
        it.copy(allergies = if (allergy in it.allergies) it.allergies - allergy else it.allergies + allergy)
    }

    fun toggleChronic(condition: ChronicCondition) = update {
        it.copy(
            chronicConditions = if (condition in it.chronicConditions) {
                it.chronicConditions - condition
            } else {
                it.chronicConditions + condition
            },
        )
    }

    /** Acil durum kişisi yalnızca yerelde tutulur; BLE'ye gitmediği için kırpma yapılmaz (yazarken boşluk silinmesin). */
    fun setEmergencyContact(value: String) = update { it.copy(emergencyContact = value) }

    /** Tek bir paylaşım anahtarını açar/kapatır. Varsayılan kapalıdır. */
    fun setShare(field: ShareField, enabled: Boolean) = update {
        val s = it.share
        it.copy(
            share = when (field) {
                ShareField.BLOOD_TYPE -> s.copy(bloodType = enabled)
                ShareField.AGE_GROUP -> s.copy(ageGroup = enabled)
                ShareField.GENDER -> s.copy(gender = enabled)
                ShareField.ALLERGIES -> s.copy(allergies = enabled)
                ShareField.CHRONIC -> s.copy(chronic = enabled)
            },
        )
    }

    /** Rıza geri çekme: paylaşılan sağlık verileri yerelden silinir, kişi sayısı korunur. */
    fun withdrawConsents() = update { it.withdrawConsents() }

    /**
     * Profili tamamen sil: yerel kayıt silinir, ekran varsayılana döner. Okuma başarısız olduysa da yapılabilir
     * (KVKK silme hakkı okunamayan kayıt için de geçerlidir); silme başarılı olunca düzenleme açılır.
     */
    fun deleteProfile() {
        if (!_loaded.value && !_loadFailed.value) return
        if (loading) return
        _profile.value = VictimProfile.DEFAULT
        persistThenNotify(VictimProfile.DEFAULT, isDelete = true) { store.clear() }
    }

    private fun update(transform: (VictimProfile) -> VictimProfile) {
        if (!_loaded.value) return
        val next = transform(_profile.value)
        if (next == _profile.value) return
        _profile.value = next
        persistThenNotify(next) { store.write(next) }
    }

    /**
     * Önce depoya yaz, SONRA (diskteki yayın içeriği değiştiyse) SOS kontrolcüsüne bildir.
     *
     * Yazma ve bildirim [NonCancellable] içinde birlikte tamamlanır: ekran kapanıp ViewModel temizlense bile
     * "yazıldı ama bildirilmedi" durumu oluşmaz. Süreç tamamen öldürülürse OSP-87 denetleyicisi geri yüklemede seq'i
     * artırır ve yayıncı profili depodan yeniden okur; geri çekilen veri yeni pakete girmez.
     *
     * Bekleyen başka yazma kalmadığında ekran diskteki son kayda eşitlenir: kayıt başarısızsa ekran eski hâline
     * döner, başarılıysa zaten aynıdır. Her yazma ekrandaki profilin TAMAMINI yazar; bu yüzden başarısız bir
     * değişiklik, o yazma bitmeden yapılan sonraki değişiklikle birlikte diske gidebilir. Ekran, disk ve bildirim
     * yine tutarlı kalır (bildirim diskteki önceki kayda göre hesaplanır).
     */
    private fun persistThenNotify(target: VictimProfile, isDelete: Boolean = false, write: suspend () -> Unit) {
        pendingWrites++
        viewModelScope.launch {
            withContext(NonCancellable) {
                writeLock.withLock {
                    val written = try {
                        write()
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
                    if (written) {
                        val previous = lastSaved
                        lastSaved = target
                        _saveFailed.value = false
                        _deleteFailed.value = false
                        if (!_loaded.value) {
                            // Okunamayan kayıt silindi: artık disk biliniyor, düzenleme açılabilir.
                            _loaded.value = true
                            _loadFailed.value = false
                        }
                        // Önceki disk içeriği bilinmiyorsa (okuma hatası) yayın değişmiş sayılır.
                        if (previous == null || packetDiffers(previous, target)) notifySosIfActive()
                    } else if (isDelete) {
                        _deleteFailed.value = true
                    } else {
                        _saveFailed.value = true
                    }
                }
                pendingWrites--
                if (pendingWrites == 0) _profile.value = lastSaved ?: VictimProfile.DEFAULT
            }
        }
    }

    private fun packetDiffers(a: VictimProfile, b: VictimProfile): Boolean =
        a.headcount != b.headcount || a.toHealthInfo() != b.toHealthInfo()

    private fun notifySosIfActive() {
        if (sos.state.value is SosState.SosActive) sos.send(SosEvent.ProfileChanged)
    }
}
