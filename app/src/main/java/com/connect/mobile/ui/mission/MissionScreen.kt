package com.connect.mobile.ui.mission

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.data.session.StoredGrant
import com.connect.mobile.ui.SyncBanner
import com.connect.mobile.ui.common.ExpiryFormatter

/**
 * Field Rescuer Mode. Shown only after the OSP-73 biometric gate (RescuerAuthRoute); [expired] comes
 * from OfflineGrantPolicy.
 */
@Composable
fun MissionScreen(
    grant: StoredGrant,
    expired: Boolean,
    onEndMission: () -> Unit,
    modifier: Modifier = Modifier,
    // OSP-76: reconnection upload state and the "sign in online" action of step 3.
    sync: SyncBanner = SyncBanner.None,
    onSignInToUpload: () -> Unit = {},
    // OSP-89: kurtarıcı çevrimdışı BLE tarama kontrolü yuvası; verilmezse çizilmez.
    scanControls: (@Composable () -> Unit)? = null,
    // OSP-93: bulunan afetzedeler listesine giriş; verilmezse düğme çizilmez.
    onOpenVictims: (() -> Unit)? = null,
) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    // Not remembered: a time-zone change does not recreate the activity, so format on every composition.
    val expiry = ExpiryFormatter.format(grant.expiresAt)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (expired) {
            // OSP-73: pencere doldu. Kayıtlar korunur, Röle/tarama sürer; PII ve senkron kilitli.
            Text(
                stringResource(R.string.mission_reauth_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(stringResource(R.string.mission_expired), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(stringResource(R.string.mission_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.mission_authenticated_until, expiry), style = MaterialTheme.typography.bodyLarge)
        }
        when (sync) {
            SyncBanner.None -> Unit
            is SyncBanner.Waiting ->
                Text(stringResource(R.string.sync_waiting, sync.pending), style = MaterialTheme.typography.bodyMedium)
            is SyncBanner.SignInRequired -> {
                Text(
                    stringResource(R.string.sync_sign_in_required, sync.pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = onSignInToUpload, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sync_sign_in_button))
                }
            }
        }
        scanControls?.invoke()
        if (onOpenVictims != null) {
            Button(onClick = onOpenVictims, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.victims_open_list))
            }
        }
        Button(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.mission_end_button))
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.mission_end_dialog_title)) },
            text = { Text(stringResource(R.string.mission_end_dialog_text)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; onEndMission() }) {
                    Text(stringResource(R.string.mission_end_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.mission_end_dialog_cancel)) }
            },
        )
    }
}
