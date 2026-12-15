package com.connect.mobile.ui.victim.relay

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.R
import com.connect.mobile.readiness.SettingsTarget
import com.connect.mobile.relay.RelayBatteryPolicy
import com.connect.mobile.relay.RelayState
import com.connect.mobile.relay.SuspendReason
import com.connect.mobile.ui.common.ConnectCard
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.ConnectSecondaryButton
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.readiness.launchSettings
import com.connect.mobile.ui.theme.ConnectPalette

/** Test etiketleri (androidTest: RelayScreenTest). */
const val RELAY_RISK_TAG_PREFIX = "relay_risk_"
const val RELAY_CONSENT_CHECKBOX_TAG = "relay_consent_checkbox"
const val RELAY_ACCEPT_TAG = "relay_accept"
const val RELAY_SWITCH_TAG = "relay_switch"
const val RELAY_STATUS_TAG = "relay_status"
const val RELAY_WITHDRAW_TAG = "relay_withdraw"

/** Açıklamadaki beş risk maddesi, ekrandaki sırasıyla (AC-S6-5.2). */
private val RiskCount = 5

/** Duyurulan (TalkBack, kibar) uyarı kutuları; profil ekranındaki AnnouncedBanner ile aynı. */
private val Announced = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

/**
 * OSP-104 (S6-5): aktarıcı penceresinin durumlu girişi. İzin isteğini başlatır, sonucu ViewModel'e bildirir
 * (kalıcı ret → "Ayarları aç") ve ekran her öne geldiğinde pil/izin/Bluetooth bilgisini tazeler.
 */
@Composable
fun RelayRoute(viewModel: RelaySettingsViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Ekran açıkken bildirim panelinden Bluetooth açıp kapamak onPause üretmez; yayını dinleyerek tazelenir
    // (hazırlık ekranıyla aynı yaklaşım). Aksi halde eski "Bluetooth kapalı" uyarısı ekranda kalır.
    LifecycleResumeEffect(viewModel, context) {
        viewModel.refresh()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) = viewModel.refresh()
        }
        val registered = try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            true
        } catch (e: RuntimeException) {
            // Kayıt olmazsa onResume yenilemesi yedektir.
            false
        }
        onPauseOrDispose {
            if (registered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (e: IllegalArgumentException) {
                    // Zaten kaldırılmış.
                }
            }
        }
    }

    // İstekten ÖNCEKİ rationale: geri tuşuyla kapatılan ilk diyaloğu kalıcı retten ayırmak için
    // (RelayPermissions.isPermanentlyDenied).
    var rationaleBefore by remember { mutableStateOf(emptySet<String>()) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val denied = result.filterValues { granted -> !granted }.keys
        viewModel.onPermissionResult(
            requested = result.keys,
            denied = denied,
            rationaleBefore = rationaleBefore,
            rationaleAfter = context.permissionsWithRationale(denied),
        )
    }

    RelayScreen(
        state = state,
        onClose = onClose,
        onAcceptConsent = viewModel::acceptConsent,
        onSetEnabled = viewModel::setEnabled,
        onWithdrawConsent = viewModel::withdrawConsent,
        onRequestPermissions = {
            rationaleBefore = context.permissionsWithRationale(state.missingPermissions)
            permissionLauncher.launch(state.missingPermissions.toTypedArray())
        },
        onOpenSettings = {
            launchSettings(context, SettingsTarget.APP_DETAILS) { intent -> context.startActivity(intent) }
        },
        modifier = modifier,
    )
}

/**
 * OSP-104 (S6-5): aktarıcı onay ve kontrol ekranı (durumsuz; testler doğrudan çizer).
 *
 * - Onay yoksa onay sayfası: başlık, giriş, beş risk maddesi (hepsi açık, katlanmamış), işaretsiz onay kutusu
 *   ve yalnızca kutu işaretliyken etkin "Kabul et ve devam et". Anahtar bu sayfada hiç yoktur (AC-S6-5.1).
 * - Onay varsa kontrol sayfası: anahtar, durum kartı (kibar canlı bölge), giriş engeli, izin düğmesi,
 *   açıklamayı yeniden görme ve onay diyaloğuyla geri çekme.
 */
@Composable
fun RelayScreen(
    state: RelayUiState,
    onClose: () -> Unit,
    onAcceptConsent: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onWithdrawConsent: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var reviewingDisclosure by rememberSaveable { mutableStateOf(false) }
    var confirmWithdraw by rememberSaveable { mutableStateOf(false) }

    ConnectScreenBackground(modifier = modifier, showSeismograph = false) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(
                        text = stringResource(R.string.relay_close),
                        color = ConnectPalette.Primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            ConnectCard {
                Icon(
                    painter = painterResource(R.drawable.ic_relay),
                    contentDescription = null,
                    tint = ConnectPalette.Primary,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = stringResource(R.string.relay_title),
                    color = ConnectPalette.Primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.02.em,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                if (state.saveError) {
                    ErrorBanner(text = stringResource(R.string.relay_save_error), modifier = Announced)
                }

                when {
                    !state.loaded -> CircularProgressIndicator(color = ConnectPalette.Primary)
                    !state.hasConsent -> ConsentPage(onAccept = onAcceptConsent)
                    reviewingDisclosure -> {
                        Disclosure()
                        ConnectSecondaryButton(
                            text = stringResource(R.string.relay_close),
                            onClick = { reviewingDisclosure = false },
                        )
                    }
                    else -> ControlPage(
                        state = state,
                        onSetEnabled = onSetEnabled,
                        onRequestPermissions = onRequestPermissions,
                        onOpenSettings = onOpenSettings,
                        onViewDisclosure = { reviewingDisclosure = true },
                        onWithdraw = { confirmWithdraw = true },
                    )
                }
            }
        }
    }

    if (confirmWithdraw) {
        AlertDialog(
            onDismissRequest = { confirmWithdraw = false },
            title = { Text(stringResource(R.string.relay_withdraw_dialog_title)) },
            text = { Text(stringResource(R.string.relay_withdraw_dialog_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmWithdraw = false
                        reviewingDisclosure = false
                        onWithdrawConsent()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.relay_withdraw), color = ConnectPalette.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmWithdraw = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.relay_cancel), color = ConnectPalette.Primary)
                }
            },
        )
    }
}

/** Onay sayfası: açıklama, ardından işaretsiz kutu ve kabul düğmesi. Kutu onay geri çekilince sıfırlanır. */
@Composable
private fun ConsentPage(onAccept: () -> Unit) {
    var checked by rememberSaveable { mutableStateOf(false) }
    Disclosure()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { checked = it })
            .testTag(RELAY_CONSENT_CHECKBOX_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            text = stringResource(R.string.relay_consent_checkbox),
            style = MaterialTheme.typography.bodyMedium,
            color = ConnectPalette.Text,
            modifier = Modifier.weight(1f),
        )
    }
    // Birincil eylem lacivert (afetzede modu); kutu işaretlenmeden pasif.
    Button(
        onClick = onAccept,
        enabled = checked,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(RELAY_ACCEPT_TAG),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ConnectPalette.Primary,
            contentColor = ConnectPalette.White,
            disabledContainerColor = ConnectPalette.Divider,
            disabledContentColor = ConnectPalette.TextMuted,
        ),
    ) {
        Text(text = stringResource(R.string.relay_consent_accept), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Giriş metni ve beş risk maddesi; hepsi her zaman açık (NFR-SEC-07, AC-18). */
@Composable
private fun Disclosure() {
    Text(
        text = stringResource(R.string.relay_intro),
        style = MaterialTheme.typography.bodySmall,
        color = ConnectPalette.TextMuted,
        textAlign = TextAlign.Center,
    )
    val risks = listOf(
        stringResource(R.string.relay_risk_unencrypted),
        stringResource(R.string.relay_risk_public),
        stringResource(R.string.relay_risk_battery, RelayBatteryPolicy.ENTRY_PCT, RelayBatteryPolicy.SUSPEND_BELOW_PCT),
        stringResource(R.string.relay_risk_no_guarantee),
        stringResource(R.string.relay_risk_own_sos),
    )
    check(risks.size == RiskCount)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ConnectPalette.WarningBackground, RoundedCornerShape(8.dp))
            .border(1.dp, ConnectPalette.WarningBorder, RoundedCornerShape(8.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        risks.forEachIndexed { index, risk ->
            Row(
                modifier = Modifier.fillMaxWidth().testTag(RELAY_RISK_TAG_PREFIX + index),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Madde imi süs: ekran okuyucu yalnız metni okur.
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .size(6.dp)
                        .background(ConnectPalette.WarningText, CircleShape),
                )
                Text(
                    text = risk,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectPalette.WarningText,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ControlPage(
    state: RelayUiState,
    onSetEnabled: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onViewDisclosure: () -> Unit,
    onWithdraw: () -> Unit,
) {
    // Anahtar satırı: etiket ve anahtar tek düğüm, rolü Switch (TalkBack "SOS sinyallerini aktar, kapalı").
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = state.enabled, role = Role.Switch, onValueChange = onSetEnabled)
            .testTag(RELAY_SWITCH_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.relay_switch),
            style = MaterialTheme.typography.titleMedium,
            color = ConnectPalette.Text,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = state.enabled, onCheckedChange = null)
    }

    state.entryBlocked?.let { block ->
        Box(
            modifier = Announced
                .fillMaxWidth()
                .background(ConnectPalette.WarningBackground, RoundedCornerShape(6.dp))
                .border(1.dp, ConnectPalette.WarningBorder, RoundedCornerShape(6.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = entryBlockText(block, state.missingPermissions),
                style = MaterialTheme.typography.bodyMedium,
                color = ConnectPalette.WarningText,
            )
        }
    }

    StatusCard(state)

    if (state.missingPermissions.isNotEmpty()) {
        if (state.permissionsPermanentlyDenied) {
            ConnectSecondaryButton(text = stringResource(R.string.relay_open_settings), onClick = onOpenSettings)
        } else {
            ConnectSecondaryButton(text = stringResource(R.string.relay_grant_permission), onClick = onRequestPermissions)
        }
    }

    TextButton(onClick = onViewDisclosure, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(text = stringResource(R.string.relay_view_disclosure), color = ConnectPalette.Primary, fontWeight = FontWeight.SemiBold)
    }
    // Yıkıcı eylem: dolu değil, yalnızca yazı; onay diyaloğu ister.
    TextButton(
        onClick = onWithdraw,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(RELAY_WITHDRAW_TAG),
    ) {
        Text(text = stringResource(R.string.relay_withdraw), color = ConnectPalette.Danger, fontWeight = FontWeight.SemiBold)
    }
}

/** Durum kartı: durum metni ve bilinen pil yüzdesi; değişiklik kibarca duyurulur (AC-S6-5.6). */
@Composable
private fun StatusCard(state: RelayUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ConnectPalette.Surface, RoundedCornerShape(8.dp))
            .border(1.dp, ConnectPalette.Border, RoundedCornerShape(8.dp))
            .padding(16.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag(RELAY_STATUS_TAG),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.relay_status_title),
            style = MaterialTheme.typography.bodySmall,
            color = ConnectPalette.TextMuted,
        )
        Text(
            text = relayStatusText(state),
            style = MaterialTheme.typography.titleMedium,
            color = ConnectPalette.Text,
        )
        state.batteryPct?.takeIf { it in 0..100 }?.let { pct ->
            Text(
                text = stringResource(R.string.relay_status_battery, pct),
                style = MaterialTheme.typography.bodySmall,
                color = ConnectPalette.TextMuted,
            )
        }
    }
}

/** Her [RelayState] için gösterilen metin. İzin eksik ve aktarım kapalıyken izin metni öne çıkar (AC-S6-5.7). */
@Composable
internal fun relayStatusText(state: RelayUiState): String {
    val relay = state.relayState
    if (relay == RelayState.Off && state.missingPermissions.isNotEmpty()) {
        return permissionText(state.missingPermissions)
    }
    return when (relay) {
        RelayState.Off -> stringResource(R.string.relay_status_off)
        RelayState.Starting -> stringResource(R.string.relay_status_starting)
        is RelayState.Active -> stringResource(R.string.relay_status_active, relay.forwardedCycles)
        is RelayState.Suspended -> when (relay.reason) {
            SuspendReason.BATTERY_LOW -> relay.batteryPct?.takeIf { it in 0..100 }
                ?.let { stringResource(R.string.relay_status_battery_low, it, RelayBatteryPolicy.RESUME_PCT) }
                ?: stringResource(R.string.relay_status_battery_unknown)
            SuspendReason.BATTERY_UNKNOWN -> stringResource(R.string.relay_status_battery_unknown)
            SuspendReason.BLUETOOTH_OFF -> stringResource(R.string.relay_status_bt_off)
            SuspendReason.PERMISSION_MISSING -> permissionText(state.missingPermissions)
            SuspendReason.OWN_SOS -> stringResource(R.string.relay_status_own_sos)
            SuspendReason.ADVERTISER_ERROR, SuspendReason.SCANNER_ERROR -> stringResource(R.string.relay_status_error)
        }
    }
}

/** Eksik izne göre metin: yalnızca bildirim izni eksikse "bildirim izni", aksi halde "Bluetooth izni". */
@Composable
private fun permissionText(missing: List<String>): String = if (RelayPermissions.onlyNotificationsMissing(missing)) {
    stringResource(R.string.relay_status_notification_permission)
} else {
    stringResource(R.string.relay_status_permission)
}

@Composable
private fun entryBlockText(block: EntryBlock, missing: List<String>): String = when (block) {
    is EntryBlock.BatteryLow -> stringResource(R.string.relay_entry_battery, RelayBatteryPolicy.ENTRY_PCT, block.pct)
    EntryBlock.BatteryUnknown -> stringResource(R.string.relay_status_battery_unknown)
    EntryBlock.BluetoothOff -> stringResource(R.string.relay_status_bt_off)
    EntryBlock.Permissions -> permissionText(missing)
}

/** Sistemin açıklama göstereceği (henüz kalıcı reddedilmemiş) izinler. Activity yoksa boş. */
private fun Context.permissionsWithRationale(permissions: Collection<String>): Set<String> {
    val activity = findActivity() ?: return emptySet()
    return permissions.filterTo(mutableSetOf()) { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
