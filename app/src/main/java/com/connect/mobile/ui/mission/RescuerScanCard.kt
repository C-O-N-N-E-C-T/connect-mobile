package com.connect.mobile.ui.mission

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.R
import com.connect.mobile.rescuer.scan.RescuerScanError
import com.connect.mobile.rescuer.scan.RescuerScanGateResult
import com.connect.mobile.rescuer.scan.RescuerScanState
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.common.SosStatusChip
import com.connect.mobile.ui.mode.RescuerPictogram
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-89: Görev ekranına yerleşen çevrimdışı BLE tarama bölümü; çalışma zamanı izinlerini
 * Android sürümüne göre ister ve gerekirse ilgili sistem ayarlarını açar.
 */
@Composable
fun RescuerScanSection(
    viewModel: RescuerScanViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        val result = viewModel.onPermissionsResult()
        if (result is RescuerScanGateResult.Blocked &&
            result.reason == RescuerScanError.PERMISSION_MISSING
        ) {
            val activity = context.findActivity()
            permanentlyDenied = activity != null && result.missingPermissions.any { permission ->
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            }
        } else {
            permanentlyDenied = false
        }
    }

    RescuerScanCard(
        state = state,
        onStart = {
            val needed = viewModel.permissionsToRequest()
            if (needed.isNotEmpty() && !permanentlyDenied) {
                permissionLauncher.launch(needed.toTypedArray())
            } else {
                val result = viewModel.startScanning()
                if (result is RescuerScanGateResult.Allowed) {
                    permanentlyDenied = false
                }
            }
        },
        onStop = viewModel::stopScanning,
        onOpenSettings = { reason -> openScanSettings(context, reason) },
        modifier = modifier,
    )
}

/**
 * Saha kurtarıcısı tasarım diliyle (`LoginScreen` / `ConnectCard` / `SosStatusChip`) uyumlu,
 * kırmızı vurgu şeritli ve kırmızı birincil eylem düğmeli tarama kontrol kartı.
 */
@Composable
fun RescuerScanCard(
    state: RescuerScanState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: (RescuerScanError) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 8.dp, shape = shape)
            .clip(shape)
            .background(ConnectPalette.Surface)
            .drawBehind { drawRect(ConnectPalette.Alert, size = Size(size.width, 4.dp.toPx())) }
            .border(1.dp, ConnectPalette.Text.copy(alpha = 0.08f), shape)
            .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(ConnectPalette.Alert, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                RescuerPictogram(color = ConnectPalette.White, size = 18.dp)
            }
            Text(
                text = stringResource(R.string.rescuer_scan_section_title),
                style = MaterialTheme.typography.titleMedium,
                color = ConnectPalette.Primary,
                fontWeight = FontWeight.Bold,
            )
        }

        when (state) {
            RescuerScanState.Idle -> {
                SosStatusChip(
                    text = stringResource(R.string.rescuer_scan_status_idle),
                    active = false,
                )
            }

            is RescuerScanState.Scanning -> {
                SosStatusChip(
                    text = stringResource(R.string.rescuer_scan_status_active),
                    active = true,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ConnectPalette.InputBackground, RoundedCornerShape(8.dp))
                        .border(1.dp, ConnectPalette.Divider, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.rescuer_scan_counters,
                            state.acceptedCount,
                            state.rejectedCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = ConnectPalette.Label,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            is RescuerScanState.Error -> {
                ErrorBanner(text = stringResource(errorTextRes(state.reason)))
            }
        }

        if (state is RescuerScanState.Scanning) {
            OutlinedButton(
                onClick = onStop,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.5.dp, ConnectPalette.Alert),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(
                    text = stringResource(R.string.rescuer_scan_stop_button),
                    color = ConnectPalette.Alert,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Button(
                onClick = onStart,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ConnectPalette.Alert,
                    contentColor = ConnectPalette.White,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(
                    text = stringResource(R.string.rescuer_scan_start_button),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (state is RescuerScanState.Error && canOpenSettings(state.reason)) {
                OutlinedButton(
                    onClick = { onOpenSettings(state.reason) },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ConnectPalette.Border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.rescuer_scan_open_settings),
                        color = ConnectPalette.Primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

private fun canOpenSettings(reason: RescuerScanError): Boolean = when (reason) {
    RescuerScanError.BLUETOOTH_OFF,
    RescuerScanError.LOCATION_OFF,
    RescuerScanError.PERMISSION_MISSING,
    -> true
    RescuerScanError.SCANNER_UNAVAILABLE,
    RescuerScanError.SCAN_START_FAILED,
    -> false
}

@StringRes
private fun errorTextRes(reason: RescuerScanError): Int = when (reason) {
    RescuerScanError.PERMISSION_MISSING -> R.string.rescuer_scan_err_permission
    RescuerScanError.BLUETOOTH_OFF -> R.string.rescuer_scan_err_bluetooth_off
    RescuerScanError.LOCATION_OFF -> R.string.rescuer_scan_err_location_off
    RescuerScanError.SCANNER_UNAVAILABLE -> R.string.rescuer_scan_err_unavailable
    RescuerScanError.SCAN_START_FAILED -> R.string.rescuer_scan_err_start_failed
}

private fun openScanSettings(context: Context, reason: RescuerScanError) {
    val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    val primaryIntent = when (reason) {
        RescuerScanError.BLUETOOTH_OFF -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        RescuerScanError.LOCATION_OFF -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        RescuerScanError.PERMISSION_MISSING,
        RescuerScanError.SCANNER_UNAVAILABLE,
        RescuerScanError.SCAN_START_FAILED,
        -> detailsIntent
    }
    val candidates = if (primaryIntent === detailsIntent) {
        listOf(detailsIntent)
    } else {
        listOf(primaryIntent, detailsIntent)
    }
    for (intent in candidates) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
            // Sonraki ayar hedefine düş.
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
