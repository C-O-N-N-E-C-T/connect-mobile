package com.connect.mobile.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** OSP-84 (#1): kök ekranın durumu (navigasyon kütüphanesi yok; MainActivity bu duruma göre çizer). */
sealed interface RootUiState {
    /** Mod seçimi ekranı. */
    data object ChooseMode : RootUiState

    data class InMode(val mode: AppMode) : RootUiState
}

/**
 * OSP-108: mod seçimi. Mod kalıcı olarak saklanmaz: uygulama her açılışta mod seçim ekranıyla başlar.
 * Kurallar:
 * - SOS durumu Off değilse (açılışta ya da sonradan) Afetzede moduna geçilir; aktif SOS hiçbir ekranın
 *   arkasında gizli kalmaz.
 * - Afetzede modundan çıkış yalnızca SOS durumu Off iken mümkündür ([changeMode] false döner).
 * - Kurtarıcı modundan çıkış yalnızca giriş ekranındayken (LoginIdle) sunulur; bu kural UI'dadır.
 */
class AppModeViewModel(
    private val sosState: StateFlow<SosState>,
) : ViewModel() {
    private val _state = MutableStateFlow<RootUiState>(initialState())
    val state: StateFlow<RootUiState> = _state.asStateFlow()

    init {
        // SOS başlarsa (açılışta ya da sonradan, #4 asenkron geri yükleme dahil) Afetzede moduna geç.
        viewModelScope.launch {
            sosState.collect { sos ->
                if (sos !is SosState.Off && _state.value != RootUiState.InMode(AppMode.VICTIM)) {
                    _state.value = RootUiState.InMode(AppMode.VICTIM)
                }
            }
        }
    }

    /** Mod seçimi ekranından çağrılır; diğer durumlarda yok sayılır. */
    fun selectMode(mode: AppMode) {
        if (_state.value != RootUiState.ChooseMode) return
        _state.value = RootUiState.InMode(mode)
    }

    /**
     * "Mod değiştir": seçim ekranına döner. Afetzede modunda SOS durumu Off değilse reddedilir ve false döner
     * (önce SOS/nöbetçi durdurulmalı).
     */
    fun changeMode(): Boolean {
        val current = _state.value as? RootUiState.InMode ?: return false
        if (current.mode == AppMode.VICTIM && sosState.value !is SosState.Off) return false
        _state.value = RootUiState.ChooseMode
        return true
    }

    private fun initialState(): RootUiState =
        if (sosState.value is SosState.Off) RootUiState.ChooseMode else RootUiState.InMode(AppMode.VICTIM)
}
