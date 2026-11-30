package com.connect.mobile.ui.sos

import androidx.lifecycle.ViewModel
import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import kotlinx.coroutines.flow.StateFlow

/**
 * OSP-92 (#7): afetzede SOS ekranlarının ViewModel'i. Durumu [SosController]'dan (şu an FakeSosController,
 * ileride #4 servisi) okur, düğmeleri olaylara çevirir. Zaman hesapları ekranın gösterdiği saatle aynı
 * kaynaktan (monoton ve duvar saati) yapılır.
 */
class SosViewModel(
    private val controller: SosController,
    private val monotonicClock: MonotonicClock,
    private val wallClock: () -> Long,
) : ViewModel() {

    val state: StateFlow<SosState> = controller.state

    /** "İyiyim": Countdown → Standby. */
    fun imOk() = controller.send(SosEvent.ImOk)

    /** "Yardım lazım": Countdown → SosActive. */
    fun needHelp() = controller.send(SosEvent.NeedHelp)

    /** Tek dokunuşlu manuel SOS: nöbetçi kapalıyken de SosActive'e geçer. */
    fun manualSos() = controller.send(SosEvent.ManualSos)

    /** Basılı tutularak onaylanan "Yayını durdur". */
    fun stopSos() = controller.send(SosEvent.StopSos)

    /**
     * Geliştirme yardımcısı: nöbetçiyi açıp sarsıntı tetikleyicisini gönderir (gerçek sensör #5'te bağlanacak).
     * Yalnızca debug derlemesindeki düğmeden çağrılır.
     */
    fun debugTriggerCountdown() {
        controller.send(SosEvent.StartStandby)
        controller.send(SosEvent.Trigger(TriggerSource.SHAKE))
    }

    /** Geliştirme yardımcısı: nöbeti kapatır (mod değiştirme kilidini açar). */
    fun debugStopStandby() = controller.send(SosEvent.StopStandby)

    /** Şu anki monoton saat (ms); geri sayım kalanını hesaplamak için. */
    fun elapsedRealtimeNow(): Long = monotonicClock.elapsedRealtimeMillis()

    /** Şu anki duvar saati (epoch ms); aktif SOS süresi için. */
    fun wallNow(): Long = wallClock()
}
