package com.connect.mobile.relay

/** Servise gelen komut (Android intent eylemi saf karşılığı; relay/ relay.system'i içe aktaramaz). */
enum class RelayServiceCommand {
    /** ACTION_START (ya da bilinmeyen eylem): startForegroundService ile geldi, startForeground ŞART. */
    START,

    /** ACTION_STOP: startService ile geldi, startForeground gerekmez. */
    STOP,

    /** null intent: süreç ölümünden sonra yapışkan yeniden başlatma; startForeground gerekmez. */
    STICKY_RESTART,
}

/** Servisin onStartCommand'da yapacağı iş. */
enum class RelayServiceAction {
    /** startForeground çağırmadan durur. */
    STOP_QUIETLY,

    /**
     * OSP-103: yapışkan yeniden başlatma; startForeground'dan ÖNCE denetleyiciye sorulur
     * (DefaultRelayController.onServiceRestarted). Sözleşme süresi yoktur: startForegroundService çağrılmadı.
     */
    ASK_CONTROLLER,

    /** startForeground çağırır (startForegroundService sözleşmesi), sonra durur. */
    FOREGROUND_THEN_STOP,

    /** startForeground çağırır ve motoru bağlar (RelayRunner.attach). */
    FOREGROUND_THEN_RUN,
}

/**
 * OSP-102 (review R1/R2/R3/R5): aktarıcı servisinin başlatma/durdurma kararları, saf ve JVM testli. Başlatıcı
 * (AndroidRelayServiceLauncher) ve servis (RelayService) aynı örneği [RelayRunner.serviceLifecycle] üzerinden
 * kullanır. OSP-87 HostLiveness (L2, N9) deseninin aktarıcı karşılığıdır (o dosyaya dokunulmadı).
 *
 * - **R1:** `startForegroundService` istendi ama servis henüz onStartCommand'a gelmediyse [requestStop]
 *   `stopService` ÇAĞIRMAZ (startForeground'dan önce durdurmak Android'de uygulamayı çökertir). Servis
 *   startForeground'ı çağırır, istenmediğini görür ve kendini durdurur.
 * - **R2:** yalnızca [requestStop], ACTION_STOP ve izin/ön plan hatası yolları "istenmiyor" yazar. Servis
 *   örneğinin onDestroy'u yalnız kendini temizler ([onDestroy]); durdurma beklerken gelen yeni başlatma varsa
 *   [requestStop] `stopService` çağırmaz.
 * - **R3:** reddedilen başlatma yalnızca kendi want'ını geri alır (öncesinde istenmiyorduysa); çalışan motoru
 *   asla iptal etmez.
 * - **R5:** yapışkan yeniden başlatmada istenmiyorsa denetleyiciye sorulur (OSP-103); o "hayır" derse
 *   startForeground hiç çağrılmaz (bildirim yanıp sönmez). startForegroundService ile gelen START'ta ise sözleşme
 *   gereği önce startForeground, sonra durma.
 *
 * Android çağrıları (startForegroundService / stopService) kilit altında, karar ile aynı atomik adımda yapılır:
 * eşzamanlı bir başlatma ile durdurma birbirinin kararını eskitmez.
 */
class RelayServiceLifecycle internal constructor(private val runner: RelayRunner) {
    private val lock = Any()

    /** startForegroundService'i istenmiş ama START onStartCommand'ı henüz gelmemiş başlatmalar. */
    private var pendingStarts = 0
    private var nextInstance = 0
    private var liveInstance = 0

    /**
     * Başlatıcı: want + [startForegroundService]. Sistem reddederse (API 31+ arka plan yasağı = IllegalStateException,
     * SecurityException) false döner ve yalnızca bu çağrının want'ı geri alınır (R3).
     */
    fun requestStart(startForegroundService: () -> Unit): Boolean = synchronized(lock) {
        val wasWanted = runner.isWanted()
        runner.want()
        pendingStarts++
        try {
            startForegroundService()
            true
        } catch (_: IllegalStateException) {
            startFailed(wasWanted)
            false
        } catch (_: SecurityException) {
            startFailed(wasWanted)
            false
        }
    }

    private fun startFailed(wasWanted: Boolean) {
        pendingStarts--
        if (!wasWanted) runner.withdrawWant()
    }

    /**
     * Başlatıcı: motoru EŞZAMANLI durdurur ([RelayRunner.stop], K4), sonra servisi — ama yalnızca bekleyen bir
     * başlatma (R1) ya da arada gelmiş yeni bir başlatma (R2) yoksa.
     */
    suspend fun requestStop(stopService: () -> Unit) {
        runner.stop()
        synchronized(lock) {
            if (!runner.isWanted() && pendingStarts == 0) stopService()
        }
    }

    /** Servis onCreate: örnek kimliği ([onDestroy]'a verilir). */
    fun onCreate(): Int = synchronized(lock) {
        liveInstance = ++nextInstance
        liveInstance
    }

    /** Servis onStartCommand: ne yapılacağı. [sdk] Build.VERSION.SDK_INT. */
    fun onStartCommand(command: RelayServiceCommand, bluetoothGranted: Boolean, sdk: Int): RelayServiceAction =
        synchronized(lock) {
            if (command == RelayServiceCommand.START && pendingStarts > 0) pendingStarts--
            when {
                command == RelayServiceCommand.STOP -> {
                    runner.detach()
                    RelayServiceAction.STOP_QUIETLY
                }
                !bluetoothGranted -> {
                    // OSP-87 L2: 34+'da BT izni olmadan connectedDevice startForeground SecurityException atar.
                    runner.detach()
                    if (command == RelayServiceCommand.START && sdk < SDK_UPSIDE_DOWN_CAKE) {
                        RelayServiceAction.FOREGROUND_THEN_STOP
                    } else {
                        RelayServiceAction.STOP_QUIETLY
                    }
                }
                !runner.isWanted() ->
                    if (command == RelayServiceCommand.STICKY_RESTART) {
                        RelayServiceAction.ASK_CONTROLLER
                    } else {
                        RelayServiceAction.FOREGROUND_THEN_STOP
                    }
                else -> RelayServiceAction.FOREGROUND_THEN_RUN
            }
        }

    /** startForeground reddedildi: istenmez yapılır (servis durur). */
    fun onForegroundFailed() {
        runner.detach()
    }

    /**
     * Servis onDestroy: YALNIZCA bu örneğin kaydı silinir (R2). Runner'a dokunulmaz; örneğin kendi motor işi servis
     * kapsamı iptal edilince durur.
     */
    fun onDestroy(instance: Int) {
        synchronized(lock) { if (liveInstance == instance) liveInstance = 0 }
    }

    /** Bu süreçte canlı bir servis örneği var mı. */
    fun hasLiveService(): Boolean = synchronized(lock) { liveInstance != 0 }

    private companion object {
        /** Android 14 (Build.VERSION_CODES.UPSIDE_DOWN_CAKE); saf paket Build'i içe aktaramaz. */
        const val SDK_UPSIDE_DOWN_CAKE = 34
    }
}
