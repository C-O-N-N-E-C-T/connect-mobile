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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Paylaşım anahtarlarının hangisinin değiştiğini belirtir. */
enum class ShareField { BLOOD_TYPE, AGE_GROUP, GENDER, ALLERGIES, CHRONIC }

/**
 * OSP-91: profil ekranının durumu ve eylemleri. Her değişiklik hemen depoya yazılır. SOS aktifken yapılan
 * değişiklik (ve geri çekme/silme) [SosEvent.ProfileChanged] olarak nöbetçi kontrolcüsüne bildirilir;
 * böylece bir sonraki paket kaldırılan alanları sıfırlar ve seqNum artar (K2).
 */
class VictimProfileViewModel(
    private val store: VictimProfileStore,
    private val sos: SosController,
) : ViewModel() {

    private val _profile = MutableStateFlow(VictimProfile.DEFAULT)
    val profile: StateFlow<VictimProfile> = _profile.asStateFlow()

    init {
        viewModelScope.launch {
            _profile.value = store.read() ?: VictimProfile.DEFAULT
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
    fun withdrawConsents() {
        val next = _profile.value.withdrawConsents()
        _profile.value = next
        persistThenNotify { store.write(next) }
    }

    /** Profili tamamen sil: yerel kayıt silinir, ekran varsayılana döner. */
    fun deleteProfile() {
        _profile.value = VictimProfile.DEFAULT
        persistThenNotify { store.clear() }
    }

    private fun update(transform: (VictimProfile) -> VictimProfile) {
        val next = transform(_profile.value)
        _profile.value = next
        persistThenNotify { store.write(next) }
    }

    /**
     * Önce depoya yaz, SONRA SOS kontrolcüsüne bildir. Yayıncı her yeni seq için paketi bir kez kurar ve profili
     * o anda depodan okur (OSP-88); bildirim yazmadan önce giderse yeni seq'in paketi eski profille donar ve
     * geri çekilen bir alan bir paket daha yayınlanabilirdi (AC-27).
     */
    private fun persistThenNotify(write: suspend () -> Unit) {
        viewModelScope.launch {
            write()
            notifySosIfActive()
        }
    }

    private fun notifySosIfActive() {
        if (sos.state.value is SosState.SosActive) sos.send(SosEvent.ProfileChanged)
    }
}
