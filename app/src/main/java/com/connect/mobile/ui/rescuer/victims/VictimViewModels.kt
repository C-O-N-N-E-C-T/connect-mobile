package com.connect.mobile.ui.rescuer.victims

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.rescuer.victims.VictimListRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Canlı süre ve sinyal kaybı bu aralıkla yenilenir (dakika çözünürlüğü yeterli). */
private const val TICK_MS = 30_000L

/** Ekrandaki bir afetzede kartı. Tüm türetilmiş değerler (canlı süre, rozet) burada hesaplanır. */
data class VictimCardUi(
    val sessionId: Long,
    val shortId: String,
    val headcount: Int,
    val batteryPct: Int,
    val lastSeenAtMs: Long,
    val liveDurationMin: Long,
    val relayed: Boolean,
    val signalLost: Boolean,
    val activity: ActivityState,
)

data class VictimListUiState(
    val items: List<VictimCardUi> = emptyList(),
    /** İlk veri gelene kadar false; boş liste uyarısı yalnızca yüklendikten sonra gösterilir. */
    val loaded: Boolean = false,
)

data class VictimDetailUiState(
    val card: VictimCardUi,
    /** Yalnızca rıza verilmiş sağlık alanları dolu gelir; diğerleri null (ekranda gösterilmez). */
    val health: HealthInfo,
    val notes: List<FieldNote>,
)

/** Saat akışı: ilk değer hemen, sonra her [TICK_MS] milisaniyede bir. Testlerde sahte akışla değiştirilir. */
fun clockTicks(nowMs: () -> Long): Flow<Long> = flow {
    while (true) {
        emit(nowMs())
        delay(TICK_MS)
    }
}

private fun DiscoveredVictim.toCard(nowMs: Long) = VictimCardUi(
    sessionId = sessionId,
    shortId = VictimListRules.shortSessionId(sessionId),
    headcount = headcount,
    batteryPct = batteryPct,
    lastSeenAtMs = lastSeenAtMs,
    liveDurationMin = VictimListRules.liveSosDurationMin(this, nowMs),
    relayed = VictimListRules.isRelayed(this),
    signalLost = VictimListRules.isSignalLost(this, nowMs),
    activity = activityState,
)

/** Kurtarıcı afetzede listesi: DB akışından canlı; her kart için türetilmiş değerler. */
class VictimListViewModel(
    repository: VictimRepository,
    nowMs: () -> Long = System::currentTimeMillis,
    ticks: Flow<Long> = clockTicks(nowMs),
) : ViewModel() {

    val state: StateFlow<VictimListUiState> = combine(repository.observeVictims(), ticks) { victims, now ->
        VictimListUiState(
            items = VictimListRules.sortForList(victims).map { it.toCard(now) },
            loaded = true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VictimListUiState())
}

/**
 * Tek afetzede detayı: kart, rıza verilmiş sağlık alanları ve saha notları. Afetzede silinmişse durum null olur.
 */
class VictimDetailViewModel(
    private val sessionId: Long,
    private val repository: VictimRepository,
    nowMs: () -> Long = System::currentTimeMillis,
    ticks: Flow<Long> = clockTicks(nowMs),
) : ViewModel() {

    val state: StateFlow<VictimDetailUiState?> = combine(
        repository.observeVictim(sessionId),
        repository.observeFieldNotes(sessionId),
        ticks,
    ) { victim, notes, now ->
        victim?.let { VictimDetailUiState(card = it.toCard(now), health = it.health, notes = notes) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Notu doğrular ve kaydeder. Geçersizse (boş ya da sınır aşımı) false döner ve hiçbir şey yazılmaz. */
    fun addNote(text: String): Boolean {
        val valid = VictimListRules.validNote(text) ?: return false
        viewModelScope.launch { repository.addFieldNote(sessionId, valid) }
        return true
    }
}
