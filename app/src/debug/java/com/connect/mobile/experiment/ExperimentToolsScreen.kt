package com.connect.mobile.experiment

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.R
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-108 (S6-9 madde 6): "Experiment tools" penceresi (yalnızca debug, yalnızca İngilizce; Jira gereği EN/TR
 * eşleşmesinin dışında). Yüklenen yapılandırmayı, hata/uyarı satırlarını, süzgeç sayaçlarını ve sentetik üretecin
 * Start / Stop düğmelerini gösterir. Açılınca yapılandırma dosyası yeniden okunur.
 */
@Composable
fun ExperimentToolsScreen(hooks: DebugExperimentHooks, onClose: () -> Unit) {
    LaunchedEffect(Unit) { hooks.reloadConfig() }
    val loaded by hooks.loaded.collectAsStateWithLifecycle()
    val relayFiltered by hooks.relayFiltered.collectAsStateWithLifecycle()
    val rescuerFiltered by hooks.rescuerFiltered.collectAsStateWithLifecycle()
    val synthetic by hooks.synthetic.collectAsStateWithLifecycle()
    val config = loaded.config
    val relay = hooks.relayConfig(RelayConfig.DEFAULT)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp)
            .testTag(EXPERIMENT_TOOLS_TAG),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.experiment_tools_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )

        Section(stringResource(R.string.experiment_config_title)) {
            Line(
                if (loaded.applied) {
                    stringResource(R.string.experiment_config_applied)
                } else {
                    stringResource(R.string.experiment_config_defaults)
                },
            )
            loaded.errors.forEach { Message(it, error = true) }
            loaded.warnings.forEach { Message(it, error = false) }
            Line(stringResource(R.string.experiment_relay_accept_hop, hops(config.relayAcceptHop)))
            Line(stringResource(R.string.experiment_rescuer_accept_hop, hops(config.rescuerAcceptHop)))
            Line(
                stringResource(
                    R.string.experiment_relay_config,
                    relay.hopLimit,
                    relay.retransmissions,
                    relay.txWindowMs,
                    relay.jitterMinMs,
                    relay.jitterMaxMs,
                    relay.scanMode.name,
                ),
            )
            // Hop süzgeçleri anında, RelayConfig ise aktarıcı motoru bir sonraki başlatılışta kurulurken uygulanır.
            Line(stringResource(R.string.experiment_relay_config_note))
            val s = config.synthetic
            Line(
                stringResource(
                    R.string.experiment_synthetic_config,
                    s.ratePerMin,
                    s.durationMin,
                    s.sessions,
                    s.ttl,
                    s.hop,
                    s.bodies.size,
                ),
            )
        }

        Section(stringResource(R.string.experiment_counters_title)) {
            Line(stringResource(R.string.experiment_relay_filtered, relayFiltered))
            Line(stringResource(R.string.experiment_rescuer_filtered, rescuerFiltered))
        }

        Section(stringResource(R.string.experiment_synthetic_title)) {
            Line(statusText(synthetic))
            val failures = when (val s = synthetic) {
                is SyntheticStatus.Running -> s.failures
                is SyntheticStatus.Finished -> s.failures
                else -> 0
            }
            if (failures > 0) Message(stringResource(R.string.experiment_synthetic_failures, failures), error = false)
            val running = synthetic is SyntheticStatus.Running
            Button(
                onClick = hooks::startSynthetic,
                enabled = !running,
                colors = ButtonDefaults.buttonColors(containerColor = ConnectPalette.Primary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.experiment_synthetic_start)) }
            OutlinedButton(
                onClick = hooks::stopSynthetic,
                enabled = running,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.experiment_synthetic_stop), color = ConnectPalette.Primary) }
        }

        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.experiment_close), color = ConnectPalette.Primary)
        }
    }
}

const val EXPERIMENT_TOOLS_TAG = "experiment_tools"

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ConnectPalette.Surface, shape)
            .border(1.dp, ConnectPalette.Border, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = ConnectPalette.Primary,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

@Composable
private fun Line(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = ConnectPalette.Text)
}

/** Hata: Danger kutusu; uyarı: Warning kutusu. Renk tek başına anlam taşımaz: metin "Error:" / "Warning:" ile başlar. */
@Composable
private fun Message(text: String, error: Boolean) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (error) ConnectPalette.DangerBackground else ConnectPalette.WarningBackground, shape)
            .border(1.dp, if (error) ConnectPalette.DangerBorder else ConnectPalette.WarningBorder, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(if (error) R.string.experiment_error_line else R.string.experiment_warning_line, text),
            style = MaterialTheme.typography.bodySmall,
            color = if (error) ConnectPalette.Danger else ConnectPalette.WarningText,
        )
    }
}

@Composable
private fun hops(set: Set<Int>?): String =
    set?.sorted()?.joinToString(prefix = "[", postfix = "]") ?: stringResource(R.string.experiment_accept_all)

@Composable
private fun statusText(status: SyntheticStatus): String = when (status) {
    SyntheticStatus.Idle -> stringResource(R.string.experiment_synthetic_idle)
    is SyntheticStatus.Running -> stringResource(
        R.string.experiment_synthetic_running,
        status.sessionIds.joinToString { "0x" + it.toString(16).uppercase() },
    )
    is SyntheticStatus.Refused -> stringResource(
        when (status.reason) {
            SyntheticRefusal.SOS_ACTIVE -> R.string.experiment_refused_sos
            SyntheticRefusal.RELAY_ACTIVE -> R.string.experiment_refused_relay
            SyntheticRefusal.ALREADY_RUNNING -> R.string.experiment_refused_running
            SyntheticRefusal.PERMISSION_MISSING -> R.string.experiment_refused_permission
            SyntheticRefusal.START_REFUSED -> R.string.experiment_refused_start
        },
    )
    is SyntheticStatus.Finished -> when (val o = status.outcome) {
        SyntheticOutcome.Completed -> stringResource(R.string.experiment_synthetic_completed)
        is SyntheticOutcome.StartFailed -> stringResource(R.string.experiment_synthetic_failed, o.failure.toString())
        is SyntheticOutcome.Aborted -> stringResource(
            when (o.reason) {
                SyntheticAbort.SET_DATA_FAILED -> R.string.experiment_aborted_set_data
                SyntheticAbort.BLUETOOTH_OFF -> R.string.experiment_aborted_bluetooth
                SyntheticAbort.SOS_STARTED -> R.string.experiment_aborted_sos
                SyntheticAbort.RELAY_STARTED -> R.string.experiment_aborted_relay
            },
        )
    }
}
