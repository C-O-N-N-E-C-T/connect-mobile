package com.connect.mobile.experiment

import android.content.Context
import androidx.compose.runtime.Composable
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger

/**
 * OSP-108 (S6-9, E11, AC-07): deney kancaları. Üretim kodu (aktarıcı motoru, kurtarıcı işlemcisi, ana ekran) yalnızca
 * bu arayüzü görür. Gerçeği `src/debug/.../experiment/` altındadır (experiment_config.json, hop süzgeçleri, sentetik
 * üreteç, "Experiment tools" kutusu); `src/release/` sürümü geçirgendir: her hop'u kabul eder, varsayılan
 * yapılandırmayı döndürür, kutu listesi boştur (AC-S6-9.5). Örnek [ExperimentHooksProvider] ile kurulur
 * (AppContainer.experimentHooks).
 */
interface ExperimentHooks {
    /** Aktarıcı: ayrıştırmadan sonra, dedup'tan önce gelen hop (S6-3 kancası). false → Dropped(EXP_FILTER). */
    fun relayAccepts(hop: Int): Boolean

    /** Kurtarıcı: çözmeden sonra, dedup'tan önce gelen hop. false → saklanmaz, CSV'ye yazılmaz. */
    fun rescuerAccepts(hop: Int): Boolean

    /** Aktarıcı yapılandırması; debug'da dosyadaki geçerli geçersiz kılmalar [default] üzerine uygulanır. */
    fun relayConfig(default: RelayConfig): RelayConfig

    /** Afetzede ana ekranındaki debug kutuları; release'te boş. */
    val debugEntries: List<DebugEntry>

    /**
     * Jira'daki dört üyeye ek (OSP-108 kararı): yapılandırma dosyasını yeniden okur. Jira "read when relay / rescuer
     * scanning starts" der; AppContainer bunu aktarıcı motoru kurulurken ve kurtarıcı taraması her başladığında
     * çağırır. Release'te hiçbir şey yapmaz.
     */
    fun reloadConfig() = Unit

    /**
     * OSP-108 düzeltmesi (K4, OSP-103 kapısı): telefonun kendi SOS'u yayına çıkmadan hemen önce çağrılır. Debug'da
     * çalışan sentetik üreteç yayını durdurana kadar bekler (üreteç SOS'u görünce kendisi durur). Süre sınırını ÇAĞIRAN
     * koyar (BleSosBroadcaster.GATE_TIMEOUT_MS). Release'te hemen döner.
     */
    suspend fun yieldToOwnSos() = Unit
}

/** Afetzede ana ekranında tam genişlikte bir debug kutusu ve dokununca açılan pencerenin içeriği. */
class DebugEntry(
    val label: @Composable () -> String,
    val content: @Composable (onClose: () -> Unit) -> Unit,
)

/**
 * Kancaların ihtiyaç duyduğu uygulama bilgileri (AppContainer verir). Arayüzdür ki release testi Android
 * Context'i olmadan geçirgen sağlayıcıyı kurabilsin.
 */
interface ExperimentEnvironment {
    val appContext: Context
    val log: AppLogger

    /** Telefonun kendi SOS durumu (sentetik üreteç Countdown / SosActive'te başlamaz, S6-9 madde 7). */
    fun sosState(): SosState

    /** Aynı telefonda aktarıcı motoru çalışıyor mu (RelayRunner.running). */
    fun relayActive(): Boolean

    /** elapsedRealtime (ms); broadcast_log `el` alanıyla aynı taban. */
    fun elapsedRealtimeMs(): Long

    fun wallClockMs(): Long = System.currentTimeMillis()
}
