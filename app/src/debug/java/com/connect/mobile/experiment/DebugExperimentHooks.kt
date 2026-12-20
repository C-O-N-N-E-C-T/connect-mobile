package com.connect.mobile.experiment

import android.content.Intent
import android.util.Log
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.connect.mobile.R
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.system.RelayServiceGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.io.File

/** Sentetik üretecin ekranda gösterilen durumu. */
sealed interface SyntheticStatus {
    data object Idle : SyntheticStatus

    /** Servis istendi ya da yayın sürüyor; [sessionIds] yayın başlayınca dolar. [failures]: başarısız setData sayısı. */
    data class Running(val sessionIds: List<Long>, val failures: Int = 0) : SyntheticStatus

    data class Refused(val reason: SyntheticRefusal) : SyntheticStatus

    data class Finished(val outcome: SyntheticOutcome, val failures: Int = 0) : SyntheticStatus
}

/**
 * OSP-108 (S6-9): debug derlemesinin gerçek [ExperimentHooks]'u.
 *
 * - Yapılandırma `files/experiment_config.json`'dan [reloadConfig] ile okunur: aktarıcı motoru kurulurken, kurtarıcı
 *   taraması başlarken ve "Experiment tools" penceresi açılırken (Jira S6-9 madde 2). Hata/uyarı logcat'e yazılır ve
 *   pencerede gösterilir; hata varsa varsayılanlar kullanılır.
 * - Hop süzgeçleri yapılandırmadaki kümeye bakar (null = hepsi kabul); reddedilenler sayılır (pencere gösterir).
 * - Sentetik üreteç [startSynthetic] / [stopSynthetic]; işi `SyntheticSosService` (9104) yürütür.
 */
class DebugExperimentHooks(
    private val env: ExperimentEnvironment,
    /** Testte geçici dosya verilir; uygulamada `files/experiment_config.json`. */
    private val configFileProvider: () -> File = { File(env.appContext.filesDir, ExperimentConfigParser.FILE_NAME) },
    /** S2 "logcat warning": WARN düzeyinde (Log.w). JVM testinde yakalanır (android.util.Log JVM'de yok). */
    private val warn: (String) -> Unit = { Log.w(LOG_TAG, it) },
) : ExperimentHooks {

    private val configFile: File get() = configFileProvider()

    private val _loaded = MutableStateFlow(LoadedExperimentConfig.DEFAULTS)

    /** Son okunan yapılandırma (hata/uyarı satırlarıyla). */
    val loaded: StateFlow<LoadedExperimentConfig> = _loaded.asStateFlow()

    private val _relayFiltered = MutableStateFlow(0L)
    private val _rescuerFiltered = MutableStateFlow(0L)

    /** exp_filter ile düşürülen aktarıcı çerçeveleri (bu süreçte). */
    val relayFiltered: StateFlow<Long> = _relayFiltered.asStateFlow()

    /** Hop süzgecinin saklamadığı kurtarıcı çerçeveleri (bu süreçte). */
    val rescuerFiltered: StateFlow<Long> = _rescuerFiltered.asStateFlow()

    private val _synthetic = MutableStateFlow<SyntheticStatus>(SyntheticStatus.Idle)
    val synthetic: StateFlow<SyntheticStatus> = _synthetic.asStateFlow()

    override fun reloadConfig() {
        val result = ExperimentConfigParser.load(configFile)
        _loaded.value = result
        // Dosya yoksa normal (deney yok): logcat'i yalnız dosya varken uyarılarla doldur.
        if (configFile.isFile) {
            result.errors.forEach { warn("OSP-108 experiment_config: $it") }
            result.warnings.forEach { warn("OSP-108 experiment_config: $it") }
        }
    }

    override fun relayAccepts(hop: Int): Boolean {
        val accepted = _loaded.value.config.relayAcceptHop?.contains(hop) ?: true
        if (!accepted) _relayFiltered.update { it + 1 }
        return accepted
    }

    override fun rescuerAccepts(hop: Int): Boolean {
        val accepted = _loaded.value.config.rescuerAcceptHop?.contains(hop) ?: true
        if (!accepted) _rescuerFiltered.update { it + 1 }
        return accepted
    }

    /** Ayrıştırıcı aralıkları denetledi; yine de güvenli: aralık dışıysa varsayılan (AC-S6-9.4). */
    override fun relayConfig(default: RelayConfig): RelayConfig {
        val override = _loaded.value.config.relayConfig ?: return default
        return try {
            override.applyTo(default)
        } catch (_: IllegalArgumentException) {
            default
        }
    }

    override val debugEntries: List<DebugEntry> = listOf(
        DebugEntry(
            label = { stringResource(R.string.experiment_tools_title) },
            content = { onClose -> ExperimentToolsScreen(hooks = this, onClose = onClose) },
        ),
    )

    // --- sentetik üreteç ---

    /**
     * Ekrandaki Start: yapılandırmayı yeniden okur, kapıyı denetler (S6-9 madde 7), sonra servisi başlatır.
     * Reddedilirse durum [SyntheticStatus.Refused] olur; hiçbir şey yayına çıkmaz.
     */
    fun startSynthetic() {
        reloadConfig()
        val refusal = SyntheticStartGate.check(
            sosState = env.sosState(),
            relayActive = env.relayActive(),
            running = _synthetic.value is SyntheticStatus.Running,
            permissionGranted = RelayServiceGate.bluetoothGranted(env.appContext),
        )
        if (refusal != null) {
            _synthetic.value = SyntheticStatus.Refused(refusal)
            return
        }
        _synthetic.value = SyntheticStatus.Running(emptyList())
        try {
            ContextCompat.startForegroundService(env.appContext, SyntheticSosService.intent(env.appContext, SyntheticSosService.ACTION_START))
        } catch (_: IllegalStateException) {
            _synthetic.value = SyntheticStatus.Refused(SyntheticRefusal.START_REFUSED)
        } catch (_: SecurityException) {
            _synthetic.value = SyntheticStatus.Refused(SyntheticRefusal.START_REFUSED)
        }
    }

    fun stopSynthetic() {
        try {
            env.appContext.startService(SyntheticSosService.intent(env.appContext, SyntheticSosService.ACTION_STOP))
        } catch (_: RuntimeException) {
            env.appContext.stopService(Intent(env.appContext, SyntheticSosService::class.java))
        }
    }

    /** Servis: yayın başlamadan hemen önce kapıyı yeniden denetler (arada SOS ya da aktarıcı başlamış olabilir). */
    internal fun refusalAtServiceStart(): SyntheticRefusal? = SyntheticStartGate.check(
        sosState = env.sosState(),
        relayActive = env.relayActive(),
        running = false,
        permissionGranted = RelayServiceGate.bluetoothGranted(env.appContext),
    )

    internal fun syntheticConfig(): SyntheticConfig = _loaded.value.config.synthetic

    internal fun environment(): ExperimentEnvironment = env

    internal fun onSyntheticStarted(sessionIds: List<Long>) {
        _synthetic.value = SyntheticStatus.Running(sessionIds)
    }

    internal fun onSyntheticFinished(outcome: SyntheticOutcome) {
        _synthetic.update { SyntheticStatus.Finished(outcome, (it as? SyntheticStatus.Running)?.failures ?: 0) }
    }

    /** Geri çağrılar sırasız gelebilir: sayı geri gitmez. */
    internal fun onSyntheticFailures(total: Int) {
        _synthetic.update { if (it is SyntheticStatus.Running) it.copy(failures = maxOf(it.failures, total)) else it }
    }

    internal fun onSyntheticRefused(reason: SyntheticRefusal) {
        _synthetic.value = SyntheticStatus.Refused(reason)
    }

    /** Servis sonuç bildirmeden yok edildiyse (ör. Stop) ekran "çalışıyor"da kalmasın. */
    /**
     * Çalışan (ya da istenmiş) üreteç bitene kadar bekler. Üreteç SOS'u görünce durur ([SyntheticAbort.SOS_STARTED]);
     * "Finished" yayın kapatıldıktan SONRA yazılır. Servis henüz başlamadıysa kendi kapısı SOS'u görüp reddeder.
     */
    override suspend fun yieldToOwnSos() {
        _synthetic.first { it !is SyntheticStatus.Running }
    }

    internal fun onServiceGone() {
        _synthetic.update { if (it is SyntheticStatus.Running) SyntheticStatus.Idle else it }
    }

    private companion object {
        const val LOG_TAG = "CONNECT"
    }
}
