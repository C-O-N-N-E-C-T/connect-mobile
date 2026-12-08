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
import kotlinx.coroutines.withContext

/** Paylaşım anahtarlarının hangisinin değiştiğini belirtir. */
enum class ShareField { BLOOD_TYPE, AGE_GROUP, GENDER, ALLERGIES, CHRONIC }

/**
 * OSP-91: profil ekranının durumu ve eylemleri. Her değişiklik hemen depoya yazılır.
 *
 * SOS aktifken yayına giden içerik (kişi sayısı ya da rıza verilmiş sağlık alanları) değişirse, yazma bittikten
 * SONRA [SosEvent.ProfileChanged] gönderilir; yayıncı yeni seq'in paketini o anda depodan okur (OSP-88). Yayına
 * girmeyen değişiklikler (ör. acil durum kişisi) bildirim üretmez, seq boşuna artmaz.
 *
 * Hatalar: okuma ya da yazma hatası (ör. şifreleme anahtarı) uygulamayı çökertmez; [storageError] true olur.
 * Okuma başarısızsa kayıtlı profilin üzerine yazılmasın diye düzenleme kapalı kalır.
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

    private val _storageError = MutableStateFlow(false)

    /** Profil okunamadı ya da kaydedilemedi; ekran uyarı gösterir. */
    val storageError: StateFlow<Boolean> = _storageError.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                _profile.value = store.read() ?: VictimProfile.DEFAULT
                _loaded.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Okunamayan kaydın üzerine yazılmaz: loaded false kalır, düzenleme kapalıdır.
                _storageError.value = true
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

    /** Profili tamamen sil: yerel kayıt silinir, ekran varsayılana döner. */
    fun deleteProfile() {
        if (!_loaded.value) return
        val before = _profile.value
        _profile.value = VictimProfile.DEFAULT
        persistThenNotify(before, VictimProfile.DEFAULT) { store.clear() }
    }

    private fun update(transform: (VictimProfile) -> VictimProfile) {
        if (!_loaded.value) return
        val before = _profile.value
        val next = transform(before)
        if (next == before) return
        _profile.value = next
        persistThenNotify(before, next) { store.write(next) }
    }

    /**
     * Önce depoya yaz, SONRA (yayına giden içerik değiştiyse) SOS kontrolcüsüne bildir.
     *
     * Yazma ve bildirim [NonCancellable] içinde birlikte tamamlanır: ekran kapanıp ViewModel temizlense bile
     * "yazıldı ama bildirilmedi" durumu oluşmaz. Süreç tamamen öldürülürse OSP-87 denetleyicisi geri yüklemede seq'i
     * artırır ve yayıncı profili depodan yeniden okur; geri çekilen veri yeni pakete girmez.
     */
    private fun persistThenNotify(before: VictimProfile, after: VictimProfile, write: suspend () -> Unit) {
        val packetChanged = before.headcount != after.headcount || before.toHealthInfo() != after.toHealthInfo()
        viewModelScope.launch {
            withContext(NonCancellable) {
                val written = try {
                    write()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = true
                    false
                }
                if (written && packetChanged) notifySosIfActive()
            }
        }
    }

    private fun notifySosIfActive() {
        if (sos.state.value is SosState.SosActive) sos.send(SosEvent.ProfileChanged)
    }
}
