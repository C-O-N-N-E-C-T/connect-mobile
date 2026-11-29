package com.connect.mobile.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.mode.AppMode
import com.connect.mobile.mode.AppModeStore
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** OSP-84 (#1): kök ekranın durumu (navigasyon kütüphanesi yok; MainActivity bu duruma göre çizer). */
sealed interface RootUiState {
    /** Kayıtlı mod okunuyor. */
    data object Loading : RootUiState

    /** Mod seçimi ekranı. */
    data object ChooseMode : RootUiState

    data class InMode(val mode: AppMode) : RootUiState
}

/**
 * OSP-84 (#1): mod seçimi ve kalıcılığı. Onaylı kurallar:
 * - Mod seçimi kalıcıdır ([AppModeStore]).
 * - SOS durumu Off değilse (açılışta ya da sonradan) kayıttan ve mevcut moddan bağımsız Afetzede
 *   moduna geçilir (aktif SOS gizlenmez).
 * - Depo okunamazsa mod seçimi ekranı gösterilir: Afetzede erişimi hiçbir hata yüzünden engellenmez.
 * - Afetzede modundan çıkış yalnızca SOS durumu Off iken mümkündür ([changeMode] false döner).
 * - Kurtarıcı modundan çıkış yalnızca giriş ekranındayken (LoginIdle) sunulur; bu kural UI'dadır
 *   (RescuerAuthRoute düğmeyi yalnızca orada gösterir), çünkü oturum durumu bu ViewModel'in dışındadır.
 * - Yazma hatası geçişi engellemez: hata loglanır, geçiş bellekte uygulanır.
 */
class AppModeViewModel(
    private val store: AppModeStore,
    private val sosState: StateFlow<SosState>,
    private val log: AppLogger = AppLogger.NONE,
) : ViewModel() {
    private val _state = MutableStateFlow<RootUiState>(RootUiState.Loading)
    val state: StateFlow<RootUiState> = _state.asStateFlow()

    /** Yazmalar sırayla uygulansın diye son kalıcılık işi (seç → değiştir hızlı art arda gelebilir). */
    private var persistJob: Job? = null

    init {
        viewModelScope.launch {
            val stored = try {
                store.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Okuma hatası: seçim ekranına düş (Afetzede erişimi açık kalır). Hata ayrıntısı loglanmaz
                // çünkü dosya yolu dışında yararlı bilgi taşımaz; yalnızca türü yeterli.
                log.debug("AppMode okunamadı: ${e.javaClass.simpleName}")
                null
            }
            _state.value = when {
                sosState.value !is SosState.Off -> {
                    if (stored != AppMode.VICTIM) persist(AppMode.VICTIM)
                    RootUiState.InMode(AppMode.VICTIM)
                }
                // OSP-102: uygulama her açılışta mod seçimiyle başlar; kayıtlı mod otomatik açılmaz.
                // Seçim yine kaydedilir (selectMode), ama açılışta kullanılmaz.
                else -> RootUiState.ChooseMode
            }
            // SOS durumu Off dışına çıkarsa mod ne olursa olsun (seçim ekranı ya da Kurtarıcı) Afetzede'ye geç:
            // aktif bir SOS hiçbir ekranın arkasında gizli kalmamalı. Normal akışta Kurtarıcı modundan çıkış
            // yalnızca giriş ekranında mümkün olduğundan bu, pratikte #4 servisinin durumu asenkron geri
            // yüklemesiyle oluşan yarışta (önce Off, sonra SosActive yayını) devreye girer.
            sosState.collect { sos ->
                if (sos !is SosState.Off && _state.value != RootUiState.InMode(AppMode.VICTIM)) {
                    _state.value = RootUiState.InMode(AppMode.VICTIM)
                    persist(AppMode.VICTIM)
                }
            }
        }
    }

    /** Mod seçimi ekranından çağrılır; diğer durumlarda yok sayılır. */
    fun selectMode(mode: AppMode) {
        if (_state.value != RootUiState.ChooseMode) return
        _state.value = RootUiState.InMode(mode)
        persist(mode)
    }

    /**
     * "Mod değiştir": seçim ekranına döner ve kaydı siler. Afetzede modunda SOS durumu Off değilse
     * reddedilir ve false döner (önce SOS/nöbetçi durdurulmalı).
     */
    fun changeMode(): Boolean {
        val current = _state.value as? RootUiState.InMode ?: return false
        if (current.mode == AppMode.VICTIM && sosState.value !is SosState.Off) return false
        _state.value = RootUiState.ChooseMode
        persist(null)
        return true
    }

    /**
     * Kaydı arka planda yazar (null = sil); önceki yazma bitmeden yenisi başlamaz.
     *
     * Yazma, ViewModel temizlense (Activity kapanırken viewModelScope iptal edilse) bile tamamlanır:
     * UNDISPATCHED başlatma gövdeyi çağıran iş parçacığında hemen çalıştırır, böylece iş kuyrukta
     * beklerken iptal edilip hiç başlamama durumu olmaz; gövde ilk iş olarak NonCancellable bağlama
     * girer ve önceki yazmayı beklerken ya da yazmanın ortasında gelen iptali yok sayar. Aksi halde kullanıcının
     * seçtiği mod kaybolur ve sonraki açılışta yanlış ekran gelirdi. Yazma kısa bir DataStore
     * işlemidir, bu yüzden iptali beklemek güvenlidir.
     */
    private fun persist(mode: AppMode?) {
        val previous = persistJob
        persistJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                previous?.join()
                try {
                    if (mode == null) store.clear() else store.write(mode)
                } catch (e: Exception) {
                    log.debug("AppMode yazılamadı: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
