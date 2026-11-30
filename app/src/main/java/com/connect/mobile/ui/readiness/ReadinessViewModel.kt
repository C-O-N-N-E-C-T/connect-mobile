package com.connect.mobile.ui.readiness

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.GateResult
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.ReadinessEvaluator
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessItemId
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.readiness.ReadinessReport
import com.connect.mobile.readiness.StandbyGate
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * @param blockedBy "Nöbeti başlat" reddedildiyse engelleyen maddeler (listede başlık bandı); aksi halde null.
 * @param canStartStandby `USER_START` için engelleyici madde yok.
 */
data class ReadinessUiState(
    val report: ReadinessReport,
    val blockedBy: Set<ReadinessItemId>?,
    val canStartStandby: Boolean,
)

/**
 * OSP-86 (#3): hazırlık kontrol listesinin ve nöbet başlat/durdur düğmelerinin ViewModel'i. Intent,
 * `Context` ve `R` içermez; JVM'de sahte probe ve sahte [SosController] ile test edilir. Tüm çağrılar ana
 * iş parçacığındandır (Compose ve ActivityResult geri çağrıları).
 *
 * Başlat/Durdur `SosViewModel`'de değil buradadır (tasarım §3.4): kapı hazırlık akışına aittir ve OSP-92
 * dosyaları değişmez. OSP-87'de gerçek başlatma servise geçince yalnızca [startStandby] / [stopStandby]
 * gövdeleri değişir.
 */
class ReadinessViewModel(
    private val probe: ReadinessProbe,
    private val sosController: SosController,
) : ViewModel() {

    /**
     * İstek sonucu reddedilen ve rationale'i false olan izinler; o satırların eylemi uygulama ayrıntılarıdır.
     * Bellekte tutulur (süreç yeniden başlayınca ilk dokunuş bir kez boşa gider; tasarım §2 kabul etti).
     */
    private val permanentlyDenied = mutableSetOf<String>()

    /** Son okunan hibernation değeri; `snapshot()` bunu her zaman NOT_READ getirir. */
    private var hibernation = HibernationFact.NOT_READ
    private var lastFacts: ReadinessFacts = probe.snapshot()
    private var blockedBy: Set<ReadinessItemId>? = null
    private var hibernationJob: Job? = null

    private val _state = MutableStateFlow(buildState(lastFacts))
    val state: StateFlow<ReadinessUiState> = _state.asStateFlow()

    /**
     * Taze `snapshot()` + son hibernation değeriyle raporu yeniler, ardından hibernation'ı yeniden okur
     * (asenkron; gelince rapor bir kez daha güncellenir). Ekran her `onResume`'da, Bluetooth durum yayınında
     * ve ActivityResult dönüşünde çağırır.
     */
    fun refresh() {
        publish(probe.snapshot())
        hibernationJob?.cancel()
        hibernationJob = viewModelScope.launch {
            // Zaman aşımında son bilinen değer korunur: tek bir yavaş okuma iyi bir satırı UNKNOWN yapmaz.
            hibernation = withTimeoutOrNull(HIBERNATION_TIMEOUT_MS) { probe.unusedAppRestrictions() }
                ?: hibernation
            publish(lastFacts)
        }
    }

    /**
     * İzin isteği sonucu. [denied]: reddedilenler; [permanentlyDenied]: bunlardan rationale'i false olanlar.
     * Yeniden sorulabilen (rationale true) izinler kalıcı-ret kümesinden çıkar.
     */
    fun onPermissionsResult(denied: Set<String>, permanentlyDenied: Set<String>) {
        this.permanentlyDenied -= denied - permanentlyDenied
        this.permanentlyDenied += permanentlyDenied
        refresh()
    }

    /**
     * "Nöbeti başlat": taze okumayla `StandbyGate.check(USER_START)`. İzin verilirse `StartStandby`
     * gönderilir ve true döner; engellenirse [ReadinessUiState.blockedBy] dolar ve false döner (UI listeye
     * geçer).
     */
    fun startStandby(): Boolean {
        val facts = probe.snapshot()
        return when (val gate = StandbyGate.check(facts, GatePurpose.USER_START)) {
            GateResult.Allowed -> {
                blockedBy = null
                publish(facts)
                sosController.send(SosEvent.StartStandby)
                true
            }
            is GateResult.Blocked -> {
                blockedBy = gate.missing
                publish(facts)
                false
            }
        }
    }

    /**
     * "Nöbeti durdur": Standby → Off. Yalnızca hâlâ Standby'daysa gönderilir; aynı karede başlayan bir geri
     * sayımı (StopStandby onu da iptal eder) kullanıcı görmeden iptal etmesin.
     */
    fun stopStandby() {
        if (sosController.state.value is SosState.Standby) sosController.send(SosEvent.StopStandby)
    }

    /** Liste kapatılınca başlatma reddi bandı kaldırılır (sonraki açılışta eski bant görünmesin). */
    fun clearBlocked() {
        blockedBy = null
        _state.update { it.copy(blockedBy = null) }
    }

    private fun publish(fresh: ReadinessFacts) {
        val facts = fresh.copy(hibernation = hibernation)
        lastFacts = facts
        // Verilmiş izin artık "kalıcı ret" değildir; sonradan geri alınırsa yeniden diyalogla istenir.
        permanentlyDenied.removeAll(facts.grantedPermissions)
        _state.value = buildState(facts)
    }

    private fun buildState(facts: ReadinessFacts): ReadinessUiState {
        val report = ReadinessEvaluator.evaluate(facts, permanentlyDenied.toSet())
        val missing = report.blockers(GatePurpose.USER_START)
        // Bant yalnızca hâlâ eksik madde varken kalır; hepsi tamamlanınca kendiliğinden kalkar.
        blockedBy = blockedBy?.let { missing.takeIf { it.isNotEmpty() } }
        return ReadinessUiState(report = report, blockedBy = blockedBy, canStartStandby = missing.isEmpty())
    }

    internal companion object {
        /** 26–29'da Play backport servisine bağlanma takılırsa okuma bırakılır (son değer korunur). */
        const val HIBERNATION_TIMEOUT_MS = 10_000L
    }
}
