package com.connect.mobile.ui.readiness

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.ItemDetail
import com.connect.mobile.readiness.ManufacturerTip
import com.connect.mobile.readiness.ManufacturerTips
import com.connect.mobile.readiness.ReadinessAction
import com.connect.mobile.readiness.ReadinessItem
import com.connect.mobile.readiness.ReadinessItemId
import com.connect.mobile.readiness.ReadinessReport
import com.connect.mobile.readiness.ReadinessStatus
import com.connect.mobile.readiness.SettingsTarget
import com.connect.mobile.ui.common.ConnectCard
import com.connect.mobile.ui.common.ConnectIconButton
import com.connect.mobile.ui.common.ConnectPrimaryButton
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.ConnectSecondaryButton
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.common.PageDots
import com.connect.mobile.ui.common.SurvivalGuidancePanel
import com.connect.mobile.ui.common.VictimRoleHeader
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-86 (#3): Afetzede hazırlık kontrol listesi. Her satırda bağımsız durum ve doğru sistem ayarına giden
 * tek dokunuşluk eylem; altında üretici pil ipuçları ve K8 için kopyalanabilir cihaz bilgisi.
 *
 * Yenileme: her `onResume`'da (izin diyaloğu ve ayar ekranları Activity'yi duraklatır, dönüşte otomatik)
 * ve ekran açıkken `ACTION_STATE_CHANGED` yayınında (bildirim panelinden Bluetooth açıp kapamak `onPause`
 * üretmez). ActivityResult geri çağrıları da yeniler.
 *
 * @param showStartButton Afetzede Off'tayken alttaki "Nöbeti başlat" gösterilebilir (yalnızca kapı izin
 *   veriyorsa çizilir).
 */
@Composable
fun ReadinessScreen(
    viewModel: ReadinessViewModel,
    showStartButton: Boolean,
    onStartStandby: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current
    var actionFailed by remember { mutableStateOf(false) }
    val pagerState = rememberPagerState(pageCount = { READINESS_PAGE_COUNT })

    LifecycleResumeEffect(viewModel, context) {
        // Kullanıcı maddeyi başka yoldan düzeltmiş olabilir; eski "ayarlar açılamadı" bandı kalmasın.
        actionFailed = false
        viewModel.refresh()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) = viewModel.refresh()
        }
        val registered = try {
            // Korumalı sistem yayını; NOT_EXPORTED ile de gelir (cihazda doğrulanacak, tasarım §8).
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

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val denied = result.filterValues { granted -> !granted }.keys
        // Activity yoksa rationale bilinemez: kalıcı ret sayılmaz (diyalog yeniden denenir).
        val permanentlyDenied = if (activity == null) {
            emptySet()
        } else {
            denied.filterTo(mutableSetOf()) { !ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        }
        viewModel.onPermissionsResult(denied, permanentlyDenied)
    }
    val resultLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { viewModel.refresh() }

    val runAction: (ReadinessAction) -> Unit = { action ->
        when (action) {
            is ReadinessAction.RequestPermissions -> actionFailed = try {
                permissionLauncher.launch(action.permissions.toTypedArray())
                false
            } catch (e: ActivityNotFoundException) {
                true
            }
            is ReadinessAction.OpenSettings ->
                actionFailed = !launchSettings(context, action.target) { resultLauncher.launch(it) }
            ReadinessAction.None -> Unit
        }
    }

    ConnectScreenBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Geri düğmesi üst çubuktadır; alt kenarda kalırsa uzun listede kaybolur.
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.readiness_back), color = ConnectPalette.Primary, fontWeight = FontWeight.Bold)
                }
            }

            ConnectCard(modifier = Modifier.weight(1f)) {
                VictimRoleHeader()
                Text(
                    text = stringResource(R.string.readiness_title),
                    color = ConnectPalette.Primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.02.em,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                PageDots(
                    current = pagerState.currentPage,
                    count = READINESS_PAGE_COUNT,
                    description = stringResource(R.string.readiness_page_indicator, pagerState.currentPage + 1, READINESS_PAGE_COUNT),
                )
                Text(
                    text = stringResource(readinessPageTitleRes(pagerState.currentPage)),
                    style = MaterialTheme.typography.titleMedium,
                    color = ConnectPalette.Text,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                if (state.blockedBy != null) ErrorBanner(text = stringResource(R.string.readiness_blocked_banner))
                if (actionFailed) ErrorBanner(text = stringResource(R.string.readiness_action_failed))

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) { page ->
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (page) {
                            0 -> {
                                Text(
                                    text = stringResource(R.string.readiness_intro),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ConnectPalette.TextMuted,
                                    textAlign = TextAlign.Center,
                                )
                                ReadinessItemList(
                                    items = state.report.items.filter { it.required },
                                    report = state.report,
                                    runAction = runAction,
                                )
                                // OSP-91 (FR-V-03): Çök-Kapan-Tutun rehberi kurulumda da görünür (ayarlarda profil ekranında).
                                SurvivalGuidancePanel()
                            }
                            1 -> ReadinessItemList(
                                items = state.report.items.filterNot { it.required },
                                report = state.report,
                                runAction = runAction,
                            )
                            else -> DeviceInfoSection(report = state.report)
                        }
                    }
                }
            }

            // Birincil eylem sabit: hangi sayfada olursa olsun görünür.
            if (showStartButton && state.canStartStandby) {
                ConnectPrimaryButton(text = stringResource(R.string.readiness_start_standby), onClick = onStartStandby)
            }
        }
    }
}

/** Hazırlık listesi sayfa sayısı: zorunlu maddeler, önerilen maddeler, cihaz bilgisi. */
private const val READINESS_PAGE_COUNT = 3

private fun readinessPageTitleRes(page: Int): Int = when (page) {
    0 -> R.string.readiness_page_required
    1 -> R.string.readiness_page_optional
    else -> R.string.readiness_page_device
}

@Composable
private fun ReadinessItemList(
    items: List<ReadinessItem>,
    report: ReadinessReport,
    runAction: (ReadinessAction) -> Unit,
) {
    items.forEach { item ->
        HorizontalDivider(color = ConnectPalette.Divider)
        ReadinessRow(item = item, onAction = { runAction(item.action) })
        if (item.id == ReadinessItemId.APP_HIBERNATION) {
            ManufacturerTipsSection(
                report = report,
                onOpenAppSettings = { runAction(ReadinessAction.OpenSettings(SettingsTarget.APP_DETAILS)) },
            )
        }
    }
}

/** "Nöbeti başlat" birincil düğmesi (liste altı ve ana ekran ortak; ≥48 dp). */
@Composable
internal fun StandbyPrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ConnectPrimaryButton(text = text, onClick = onClick, modifier = modifier)
}

@Composable
private fun ReadinessRow(item: ReadinessItem, onAction: () -> Unit) {
    val title = stringResource(item.id.titleRes())
    val status = stringResource(item.status.labelRes())
    val description = stringResource(item.descriptionRes())
    val tag = item.tagRes()?.let { stringResource(it) }
    val showRestrictedHint = item.id == ReadinessItemId.NOTIFICATION_LISTENER && item.status == ReadinessStatus.MISSING
    val restrictedHint = stringResource(R.string.readiness_listener_restricted)
    val a11yDetail = listOfNotNull(description, tag, restrictedHint.takeIf { showRestrictedHint }).joinToString(" ")
    val a11y = stringResource(R.string.readiness_row_a11y, title, status, a11yDetail)

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // TalkBack satırı tek cümle okur; eylem düğmesi ayrı odaklanabilir kalır.
        Column(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = a11y },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    color = ConnectPalette.Text,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                ReadinessStatusChip(text = status, item = item)
            }
            Text(text = description, style = MaterialTheme.typography.bodySmall, color = ConnectPalette.TextMuted)
            if (showRestrictedHint) {
                Text(text = restrictedHint, style = MaterialTheme.typography.bodySmall, color = ConnectPalette.WarningText)
            }
        }
        val action = item.action
        // Etiket ve ayar simgesi aynı satırda: simge ayrı bir boş satır bırakmaz. Etiket metni TalkBack
        // açıklamasında zaten var, bu yüzden görsel etiket ayrıca okunmaz.
        if (tag != null || action is ReadinessAction.OpenSettings) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (tag != null) {
                    Text(
                        text = tag,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.required) ConnectPalette.Primary else ConnectPalette.Footer,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).clearAndSetSemantics { },
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (action is ReadinessAction.OpenSettings) {
                    ConnectIconButton(
                        icon = painterResource(R.drawable.ic_settings_gear),
                        contentDescription = stringResource(action.labelRes()),
                        onClick = onAction,
                    )
                }
            }
        }
        if (action != ReadinessAction.None && action !is ReadinessAction.OpenSettings) {
            ConnectSecondaryButton(text = stringResource(action.labelRes()), onClick = onAction)
        }
    }
}

/**
 * Durum rozeti. Engelleyen MISSING/UNSUPPORTED kırmızı, engellemeyen MISSING/WARNING sarı, READY lacivert,
 * diğerleri gri. Paletin yeşili yok; durum her zaman metinle de yazılır.
 */
@Composable
private fun ReadinessStatusChip(text: String, item: ReadinessItem) {
    val blocking = GatePurpose.USER_START in item.blocks
    val (fg: Color, bg: Color) = when {
        blocking -> ConnectPalette.Danger to ConnectPalette.DangerBackground
        item.status == ReadinessStatus.MISSING || item.status == ReadinessStatus.WARNING ->
            ConnectPalette.WarningText to ConnectPalette.WarningBackground
        item.status == ReadinessStatus.READY -> ConnectPalette.Primary to ConnectPalette.InputBackground
        else -> ConnectPalette.TextMuted to ConnectPalette.InputBackground
    }
    Text(
        text = text,
        color = fg,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun ManufacturerTipsSection(report: ReadinessReport, onOpenAppSettings: () -> Unit) {
    val tip = ManufacturerTips.forDevice(report.device.manufacturer, report.device.brand)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ConnectPalette.WarningBackground, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.readiness_tips_title),
            color = ConnectPalette.WarningText,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(
                when (tip) {
                    ManufacturerTip.SAMSUNG -> R.string.readiness_tip_samsung
                    ManufacturerTip.XIAOMI -> R.string.readiness_tip_xiaomi
                    ManufacturerTip.GENERIC -> R.string.readiness_tip_generic
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = ConnectPalette.WarningText,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            ConnectIconButton(
                icon = painterResource(R.drawable.ic_settings_gear),
                contentDescription = stringResource(R.string.readiness_action_app_settings),
                onClick = onOpenAppSettings,
            )
        }
    }
}

/** K8 verisi: cihaz modeli, Android sürümü ve yayın yetenekleri (radyo kapalıyken "Bilinmiyor"); kopyalanabilir. */
@Composable
private fun DeviceInfoSection(report: ReadinessReport) {
    val device = report.device
    val bt = report.bluetooth
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.readiness_device_title),
            color = ConnectPalette.Text,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val style = MaterialTheme.typography.bodySmall
                val color = ConnectPalette.TextMuted
                Text(stringResource(R.string.readiness_device_model, device.manufacturer, device.model), style = style, color = color)
                Text(stringResource(R.string.readiness_device_android, device.release, device.sdkInt), style = style, color = color)
                Text(stringResource(R.string.readiness_device_multi_adv, yesNo(bt.multipleAdvertisementSupported)), style = style, color = color)
                Text(stringResource(R.string.readiness_device_ext_adv, yesNo(bt.extendedAdvertisingSupported)), style = style, color = color)
                Text(stringResource(R.string.readiness_device_advertiser, yesNo(bt.advertiserPresent)), style = style, color = color)
            }
        }
    }
}

@Composable
private fun yesNo(value: Boolean?): String = stringResource(
    when (value) {
        true -> R.string.readiness_value_yes
        false -> R.string.readiness_value_no
        null -> R.string.readiness_value_unknown
    },
)

@StringRes
private fun ReadinessItemId.titleRes(): Int = when (this) {
    ReadinessItemId.BLUETOOTH_PERMISSIONS -> R.string.readiness_bt_permissions_title
    ReadinessItemId.BLUETOOTH_RADIO -> R.string.readiness_bt_radio_title
    ReadinessItemId.LOCATION -> R.string.readiness_location_title
    ReadinessItemId.NOTIFICATIONS -> R.string.readiness_notifications_title
    ReadinessItemId.NOTIFICATION_LISTENER -> R.string.readiness_listener_title
    ReadinessItemId.FULL_SCREEN_INTENT -> R.string.readiness_fsi_title
    ReadinessItemId.BATTERY_OPTIMIZATION -> R.string.readiness_battery_title
    ReadinessItemId.BLE_ADVERTISER -> R.string.readiness_advertiser_title
    ReadinessItemId.APP_HIBERNATION -> R.string.readiness_hibernation_title
    ReadinessItemId.MICROPHONE -> R.string.readiness_microphone_title
}

@StringRes
private fun ReadinessItem.descriptionRes(): Int = when (detail) {
    ItemDetail.INSTALL_TIME -> R.string.readiness_bt_permissions_install
    ItemDetail.NO_ADAPTER -> R.string.readiness_bt_radio_no_adapter
    ItemDetail.LOCATION_LEGACY -> R.string.readiness_location_desc_legacy
    ItemDetail.LOCATION_NOT_APPLICABLE -> R.string.readiness_location_desc_na
    ItemDetail.ADVERTISER_READY -> R.string.readiness_advertiser_ready
    ItemDetail.ADVERTISER_UNSUPPORTED -> R.string.readiness_advertiser_unsupported
    ItemDetail.ADVERTISER_UNCERTAIN -> R.string.readiness_advertiser_uncertain
    ItemDetail.RADIO_OFF -> R.string.readiness_advertiser_radio_off
    ItemDetail.ADVERTISER_UNREADABLE -> R.string.readiness_advertiser_unreadable
    ItemDetail.SOS_CHANNEL_OFF -> R.string.readiness_notifications_sos_channel_off
    ItemDetail.DEFAULT -> when (id) {
        ReadinessItemId.BLUETOOTH_PERMISSIONS -> R.string.readiness_bt_permissions_desc
        ReadinessItemId.BLUETOOTH_RADIO -> R.string.readiness_bt_radio_desc
        ReadinessItemId.LOCATION -> R.string.readiness_location_desc_legacy
        ReadinessItemId.NOTIFICATIONS -> R.string.readiness_notifications_desc
        ReadinessItemId.NOTIFICATION_LISTENER -> R.string.readiness_listener_desc
        ReadinessItemId.FULL_SCREEN_INTENT -> R.string.readiness_fsi_desc
        ReadinessItemId.BATTERY_OPTIMIZATION -> R.string.readiness_battery_desc
        ReadinessItemId.BLE_ADVERTISER -> R.string.readiness_advertiser_radio_off
        ReadinessItemId.APP_HIBERNATION -> R.string.readiness_hibernation_desc
        ReadinessItemId.MICROPHONE -> R.string.readiness_microphone_desc
    }
}

/** "Nöbet için gerekli" (engelleyebilen maddeler, READY olsa da) ya da "Önerilir"; gereksiz/ertelenmişte yok. */
@StringRes
private fun ReadinessItem.tagRes(): Int? = when {
    required -> R.string.readiness_required
    status == ReadinessStatus.NOT_APPLICABLE || status == ReadinessStatus.DEFERRED -> null
    else -> R.string.readiness_recommended
}

@StringRes
private fun ReadinessStatus.labelRes(): Int = when (this) {
    ReadinessStatus.READY -> R.string.readiness_status_ready
    ReadinessStatus.MISSING -> R.string.readiness_status_missing
    ReadinessStatus.WARNING -> R.string.readiness_status_warning
    ReadinessStatus.NOT_APPLICABLE -> R.string.readiness_status_not_applicable
    ReadinessStatus.UNKNOWN -> R.string.readiness_status_unknown
    ReadinessStatus.DEFERRED -> R.string.readiness_status_deferred
}

@StringRes
private fun ReadinessAction.labelRes(): Int = when (this) {
    is ReadinessAction.RequestPermissions -> R.string.readiness_action_allow
    is ReadinessAction.OpenSettings -> when (target) {
        SettingsTarget.BLUETOOTH_ENABLE_REQUEST -> R.string.readiness_action_turn_on
        SettingsTarget.APP_DETAILS -> R.string.readiness_action_app_settings
        else -> R.string.readiness_action_open_settings
    }
    ReadinessAction.None -> R.string.readiness_action_open_settings
}
