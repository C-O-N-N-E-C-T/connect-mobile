package com.connect.mobile.ui.rescuer.victims

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.rescuer.victims.VictimListRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Canlı süre, sinyal kaybı ve doğrudan/aktarılmış durumu bu aralıkla yenilenir. OSP-106 (K11): 15 sn; doğrudan
 * kopyalar kesildikten sonra "Aktarılmış"a geçiş 60–75 sn içinde görünür (tazelik 60 sn + en çok bir tik).
 */
internal const val TICK_MS = 15_000L

/** Ekrandaki bir afetzede kartı. Tüm türetilmiş değerler (canlı süre, rozet) burada hesaplanır. */
data class VictimCardUi(
    val sessionId: Long,
    val shortId: String,
    val headcount: Int,
    val batteryPct: Int,
    val lastSeenAtMs: Long,
    val liveDurationMin: Long,
    val relayed: Boolean,
    /** Son yakalamanın hop sayısı; detayda "Aktarıldı – N atlama" için (yalnızca [relayed] iken gösterilir). */
    val hopCount: Int,
    val signalLost: Boolean,
    val activity: ActivityState,
)

/** Liste durumu. [error] true ise veritabanı okunamadı; ekran hata ve "Yeniden dene" gösterir. */
data class VictimListUiState(
    val items: List<VictimCardUi> = emptyList(),
    /** İlk veri (ya da hata) gelene kadar false; boş liste uyarısı yalnızca yüklendikten sonra gösterilir. */
    val loaded: Boolean = false,
    val error: Boolean = false,
)

/** Detay ekranının durumu: yükleniyor, bulunamadı (silinmiş), hata ya da yüklü içerik. */
sealed interface VictimDetailUi {
    data object Loading : VictimDetailUi
    data object NotFound : VictimDetailUi
    data object Failed : VictimDetailUi
    data class Loaded(
        val card: VictimCardUi,
        /** Yalnızca rıza verilmiş sağlık alanları dolu gelir; diğerleri null (ekranda gösterilmez). */
        val health: HealthInfo,
        val notes: List<FieldNote>,
    ) : VictimDetailUi
}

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
    relayed = VictimListRules.isRelayed(this, nowMs),
    hopCount = lastHopCount,
    signalLost = VictimListRules.isSignalLost(this, nowMs),
    activity = activityState,
)

/**
 * Veritabanı akışı hata verirse (Keystore meşgul, bozuk DB) uygulamayı çökertmek yerine hata durumuna düşer.
 * İptal istisnası yeniden fırlatılır; yalnızca gerçek hatalar yakalanır.
 */
private fun <T> Flow<T>.catchAsError(errorValue: T): Flow<T> = catch { e ->
    if (e is CancellationException) throw e
    emit(errorValue)
}

/** Kurtarıcı afetzede listesi: DB akışından canlı; her kart için türetilmiş değerler; hata ve yeniden deneme. */
class VictimListViewModel(
    repository: VictimRepository,
    nowMs: () -> Long = System::currentTimeMillis,
    ticks: Flow<Long> = clockTicks(nowMs),
) : ViewModel() {

    private val reload = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1).apply { tryEmit(Unit) }

    val state: StateFlow<VictimListUiState> = reload
        .flatMapLatest {
            combine(repository.observeVictims(), ticks) { victims, now ->
                VictimListUiState(
                    items = VictimListRules.sortForList(victims).map { it.toCard(now) },
                    loaded = true,
                )
            }.catchAsError(VictimListUiState(loaded = true, error = true))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VictimListUiState())

    /** Hata sonrası kullanıcının "Yeniden dene" düğmesi: akışı baştan kurar. */
    fun retry() {
        reload.tryEmit(Unit)
    }
}

/**
 * Tek afetzede detayı: kart, rıza verilmiş sağlık alanları ve saha notları. Afetzede yoksa [VictimDetailUi.NotFound].
 */
class VictimDetailViewModel(
    private val sessionId: Long,
    private val repository: VictimRepository,
    nowMs: () -> Long = System::currentTimeMillis,
    ticks: Flow<Long> = clockTicks(nowMs),
) : ViewModel() {

    val state: StateFlow<VictimDetailUi> = combine(
        repository.observeVictim(sessionId),
        repository.observeFieldNotes(sessionId),
        ticks,
    ) { victim, notes, now ->
        if (victim == null) {
            VictimDetailUi.NotFound
        } else {
            VictimDetailUi.Loaded(card = victim.toCard(now), health = victim.health, notes = notes)
        }
    }
        .catchAsError(VictimDetailUi.Failed)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VictimDetailUi.Loading)

    private val _noteSaveFailed = MutableStateFlow(false)

    /** Son not kaydı başarısız olduysa true; ekran taslağı korur ve hata gösterir. */
    val noteSaveFailed: StateFlow<Boolean> = _noteSaveFailed.asStateFlow()

    private val _noteSaving = MutableStateFlow(false)

    /** Bir not yazılırken true; ekran "Not ekle" düğmesini bu sürece pasif yapar (çift kayıt olmasın). */
    val noteSaving: StateFlow<Boolean> = _noteSaving.asStateFlow()

    /**
     * Notu doğrular ve kaydeder. Geçersizse (boş ya da sınır aşımı) false döner ve hiçbir şey yazılmaz.
     * Geçerliyse yazma tamamlandığında [onSaved] çağrılır (taslağı yalnızca o zaman temizle); yazma başarısızsa
     * [noteSaveFailed] true olur ve [onSaved] çağrılmaz, böylece not sessizce kaybolmaz.
     */
    fun addNote(text: String, onSaved: () -> Unit): Boolean {
        val valid = VictimListRules.validNote(text) ?: return false
        // Önceki yazma bitmeden yeni kayıt başlatılmaz: aynı not iki kez yazılmasın.
        if (_noteSaving.value) return true
        _noteSaveFailed.value = false
        _noteSaving.value = true
        viewModelScope.launch {
            try {
                repository.addFieldNote(sessionId, valid)
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _noteSaveFailed.value = true
            } finally {
                _noteSaving.value = false
            }
        }
        return true
    }
}
