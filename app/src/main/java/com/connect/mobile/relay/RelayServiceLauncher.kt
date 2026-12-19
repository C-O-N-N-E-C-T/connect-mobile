package com.connect.mobile.relay

/**
 * OSP-102 (S6-3): aktarıcı ön plan servisini başlatıp durduran kapı. Android gerçeği relay/system/ altındadır
 * (AndroidRelayServiceLauncher); S6-4 denetleyicisi yalnızca bu arayüzü görür.
 */
interface RelayServiceLauncher {
    /** Servisi başlatır. İzin yoksa ya da sistem ön plan servisini reddederse false döner (çökme yok). */
    fun start(): Boolean

    /**
     * OSP-103: sistemin yapışkan yeniden başlattığı, zaten çalışan servis sahiplenilir: `startForegroundService`
     * çağrılmadan "istenen" yapılır. Denetleyici bunu kararıyla AYNI adımda çağırır; servis kendisi yapsaydı, arada
     * başlayan SOS'un [stop]'u bu isteği göremez ve motor kurbanın yayını sırasında açılabilirdi (K4).
     */
    fun adoptRestartedService()

    /**
     * Motoru EŞZAMANLI durdurur, sonra servisi: döndüğünde tarama ve yayın stop çağrıları yapılmış, son canlı
     * setin onStopped'ı en çok [RelayRunner.STOP_CONFIRM_MS] beklenmiştir (K4: kurbanın SOS yayını ancak bundan
     * sonra başlar). stopService tek başına yetmez, çünkü onDestroy eşzamansızdır.
     */
    suspend fun stop()
}
