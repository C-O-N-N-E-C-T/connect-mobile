package com.connect.mobile.sos.standby

/**
 * OSP-87 (#4, review L1/L2): nöbetçi servisin bu süreçteki yaşam durumu (saf; servis ve host paylaşır).
 *
 * - L1: durdurma istendikten sonra servis `onDestroy`'a kadar hâlâ "çalışıyor" görünür; bu pencerede
 *   [isRunning] false döner, yani host servisi yeniden başlatır (yok sayıp hiçbir şey başlatmamak yerine).
 * - L2: `startForegroundService` istendi ama servis henüz `onStartCommand`'a gelmediyse [onStopRequested]
 *   `stopService` çağırma der (`startForeground`'dan önce durdurmak çökme riskidir). Servis
 *   `startForeground`'ı çağırır, durumu Off görünce kendini durdurur.
 *
 * Bütün çağrılar iş parçacığı güvenlidir.
 */
class HostLiveness {
    /** Çalışan servis örneğinin kimliği (0 = yok). Review N9: eski örneğin onDestroy'u yenisini silmez. */
    private var liveInstance = 0
    private var nextInstance = 0
    private var startPending = false
    private var stopRequested = false

    /** Yeni servis örneği oluştu; dönen kimlik onDestroy'a verilir. */
    @Synchronized fun onCreate(): Int {
        liveInstance = ++nextInstance
        return liveInstance
    }

    /**
     * Örnek yok edildi. Review N9: yalnızca kendi "çalışıyor" bilgisini siler; arada istenmiş yeni bir başlatmanın
     * (startPending) ya da durdurmanın bayrakları korunur.
     */
    @Synchronized fun onDestroy(instance: Int) {
        if (liveInstance == instance) liveInstance = 0
    }

    /** Servis `onStartCommand`'a ulaştı (bekleyen başlatma tamamlandı). */
    @Synchronized fun onStartCommand() {
        startPending = false
    }

    /** Host `startForegroundService` çağırdı; önceki durdurma isteği geçersizdir. */
    @Synchronized fun onStartRequested() {
        startPending = true
        stopRequested = false
    }

    /**
     * Durdurma istendi. @return true → çağıran `stopService` çağırabilir; false → başlatma beklemede,
     * servis `startForeground`'dan sonra kendini durduracak.
     */
    @Synchronized fun onStopRequested(): Boolean {
        stopRequested = true
        return !startPending
    }

    /** `startForegroundService` istisna attı: bekleyen başlatma yok. */
    @Synchronized fun onStartFailed() {
        startPending = false
    }

    /** Servis çalışıyor ve kalacak (yeniden kullanılabilir; öz denetim de bunu okur). */
    @Synchronized fun isRunning(): Boolean = liveInstance != 0 && !stopRequested
}
