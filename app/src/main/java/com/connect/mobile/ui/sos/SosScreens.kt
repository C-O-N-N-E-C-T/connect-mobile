package com.connect.mobile.ui.sos

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.ui.common.EarthquakeWarningIcon
import com.connect.mobile.ui.common.HeartPulseIcon
import com.connect.mobile.ui.common.ConnectSecondaryButton
import com.connect.mobile.ui.theme.ConnectPalette
import kotlinx.coroutines.launch

/** Yanlışlıkla durdurmayı önleyen basılı tutma süresi (AC: en geç 5 sn). */
const val SOS_STOP_HOLD_MS: Long = 3_000L

/**
 * OSP-92 (#7): "İyi misiniz?" tam ekranı. Geri sayım dolmadan kişi "İyiyim" ya da "Yardım lazım" der.
 * Butonlar 64 dp'den yüksek; metinler TalkBack'in okuyacağı etiketlerdir.
 */
@Composable
fun SosPromptScreen(
    remainingMs: Long,
    onImOk: () -> Unit,
    onNeedHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HeartPulseIcon(size = 88.dp)
        Text(
            text = stringResource(R.string.sos_prompt_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.sos_prompt_countdown, formatDuration(remainingMs)),
            style = MaterialTheme.typography.headlineSmall,
        )
        Button(
            onClick = onImOk,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        ) {
            Text(stringResource(R.string.sos_prompt_im_ok))
        }
        Button(
            onClick = onNeedHelp,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
        ) {
            Text(stringResource(R.string.sos_prompt_need_help))
        }
    }
}

/**
 * Aktif SOS ekranı: uyarı işareti, başlık, geçen süre, yayın satırı (yanıp sönen durum noktası) ve
 * basılı tutarak durdurma düğmesi. Yayın hatası varsa kısa bir mesaj gösterilir.
 */
@Composable
fun ActiveSosScreen(
    elapsedMs: Long,
    advertisingError: AdvertisingError?,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    // OSP-91 (E1): profil ve rıza penceresi (rıza geri çekme ve silme için). Null ise düğme çizilmez.
    onOpenProfile: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EarthquakeWarningIcon(size = 96.dp)
        Text(
            text = stringResource(R.string.sos_active_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        Text(
            text = stringResource(R.string.sos_active_elapsed_label),
            color = ConnectPalette.TextMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = formatDuration(elapsedMs),
            color = ConnectPalette.Primary,
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.06.em,
        )
        BroadcastRow(
            broadcastOn = advertisingError == null,
            modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
        )
        if (advertisingError != null) {
            Text(
                text = stringResource(R.string.sos_active_error),
                color = ConnectPalette.Alert,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Text(
            text = stringResource(R.string.sos_active_stop_hint),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp, bottom = 28.dp),
        )
        HoldToStopButton(onConfirmed = onStop, modifier = Modifier.fillMaxWidth())
        if (onOpenProfile != null) {
            // İkincil eylem: durdurma düğmesinden ayrı ve daha az belirgin (skill: yıkıcı eylemler bitişik durmaz).
            ConnectSecondaryButton(
                text = stringResource(R.string.profile_open),
                onClick = onOpenProfile,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

/** Yayın satırı: canlı (yanıp sönen) durum noktası; açıksa yeşil, hata varsa kırmızı. */
@Composable
private fun BroadcastRow(broadcastOn: Boolean, modifier: Modifier = Modifier) {
    val statusColor = if (broadcastOn) BroadcastColors.Online else BroadcastColors.Offline
    val pulse = rememberInfiniteTransition(label = "broadcast-pulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(animation = tween(700), repeatMode = RepeatMode.Reverse),
        label = "broadcast-dot",
    )
    Row(
        modifier = modifier
            .background(ConnectPalette.Surface, RoundedCornerShape(14.dp))
            .border(1.dp, ConnectPalette.Divider, RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(statusColor.copy(alpha = if (broadcastOn) dotAlpha else 1f), CircleShape),
            )
            Text(
                text = stringResource(R.string.sos_active_broadcast_label),
                color = ConnectPalette.Text,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            text = stringResource(
                if (broadcastOn) R.string.sos_active_broadcast_on else R.string.sos_active_broadcast_off,
            ),
            color = statusColor,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Basılı tutarak durdurma düğmesi. Basılı tutulduğunda düğmenin içinde soldan sağa beyaz bir ilerleme dolar;
 * 3 saniyede tamamlanınca titreşim verilir ve [onConfirmed] çağrılır. Erken bırakılırsa ilerleme geri çekilir.
 * TalkBack için uzun basış eylemi aynı onayı verir.
 */
@Composable
fun HoldToStopButton(
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    holdMs: Long = SOS_STOP_HOLD_MS,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val currentConfirm by rememberUpdatedState(onConfirmed)
    val description = stringResource(R.string.sos_active_stop_desc)
    val label = stringResource(R.string.sos_active_stop_button)

    Box(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ConnectPalette.Alert)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
                onLongClick(label = label) {
                    currentConfirm()
                    true
                }
            }
            .pointerInput(holdMs) {
                detectTapGestures(
                    onPress = {
                        val job = scope.launch {
                            progress.animateTo(1f, tween(holdMs.toInt(), easing = LinearEasing))
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentConfirm()
                        }
                        // Parmak kalkınca: tamamlanmadıysa ilerleme geri çekilir.
                        tryAwaitRelease()
                        if (job.isActive) {
                            job.cancel()
                            scope.launch { progress.animateTo(0f, tween(200)) }
                        }
                    },
                )
            },
    ) {
        // Basılı tutma ilerlemesi: soldan sağa dolan beyaz şerit.
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.value)
                .background(Color.White.copy(alpha = 0.28f)),
        )
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Yayın durumu renkleri: açık (yeşil) ve hata (kırmızı). */
private object BroadcastColors {
    val Online = Color(0xFF16A34A)
    val Offline = Color(0xFFB91C1C)
}
