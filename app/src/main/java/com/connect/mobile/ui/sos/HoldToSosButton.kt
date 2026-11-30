package com.connect.mobile.ui.sos

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.connect.mobile.ui.theme.ConnectPalette
import kotlin.math.floor

/** Basılı tutma süresi: 3 saniye, her saniye bir adım (halka bir kez daha büyür). */
const val SOS_HOLD_TOTAL_MS: Int = 3_000

/** Her saniyede bir adım atan (kademeli) ilerleme eğrisi. */
val SosHoldStepEasing = Easing { x -> floor(x * 3f) / 3f }

/**
 * OSP-96: yuvarlak kırmızı SOS düğmesi. Basılı tutulduğunda her saniye bir halka büyür;
 * [progress] 0..1 aralığında kademeli ilerler (1.0 = 3 sn doldu). Kaldırılınca ilerleme sıfırlanır (üst düzey
 * ekran yönetir).
 */
@Composable
fun HoldToSosButton(
    progress: Float,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    modifier: Modifier = Modifier,
    description: String,
    diameter: Dp = 180.dp,
) {
    val steps = floor(progress * 3f).toInt().coerceIn(0, 3)
    // Nabız: en dıştaki halka sürekli hafifçe genişleyip daralır (basılı tutulurken dinamik görünüm).
    val pulseTransition = rememberInfiniteTransition(label = "sos-pulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(animation = tween(600), repeatMode = RepeatMode.Reverse),
        label = "sos-pulse-scale",
    )
    // Her yeniden çizimde yeni lambda oluşur; pointerInput anahtarı sabit kalsın ki basılı tutma kesilmesin.
    val currentStart by rememberUpdatedState(onPressStart)
    val currentEnd by rememberUpdatedState(onPressEnd)
    Box(
        modifier = modifier
            .size(diameter)
            .semantics {
                role = Role.Button
                contentDescription = description
                // TalkBack: çift dokunup basılı tutma bu eylemi tetikler (görme engelli kullanıcılar için).
                onLongClick(label = description) {
                    onPressStart()
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        currentStart()
                        // Parmak kalkınca ya da iptal edilince ilerleme sıfırlanır.
                        tryAwaitRelease()
                        currentEnd()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Her saniye bir halka: en dıştaki en son gelen ve en büyük olan.
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Halkalar kırmızı dairenin (yarıçap = diameter * 0.33) dışında başlar ve dış kenara doğru büyür.
            // En dıştaki halka nabız atar; her halka bir öncekinden belirgin ve kalındır.
            val inner = size.minDimension * 0.33f
            val outer = size.minDimension / 2f
            for (i in 1..steps) {
                val base = inner + i * (outer - inner) / 3f
                val r = if (i == steps) base * pulse else base
                drawCircle(
                    color = ConnectPalette.Alert.copy(alpha = 0.10f + 0.12f * i),
                    radius = r,
                    center = Offset(size.width / 2f, size.height / 2f),
                )
                drawCircle(
                    color = ConnectPalette.Alert.copy(alpha = 0.35f + 0.2f * i),
                    radius = r,
                    center = Offset(size.width / 2f, size.height / 2f),
                    style = Stroke(width = 5f),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(diameter * 0.66f)
                .background(ConnectPalette.Alert, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "SOS",
                style = TextStyle(
                    color = ConnectPalette.White,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.08.em,
                ),
            )
        }
    }
}

/**
 * OSP-96: basılı tutma 3 sn dolunca ekranı kaplayan kırmızı daire. [fill] 0..1; 1'de tüm ekran kırmızıdır.
 */
@Composable
fun SosFillOverlay(fill: Float, modifier: Modifier = Modifier) {
    if (fill <= 0f) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val maxR = kotlin.math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat() / 2f
        drawCircle(
            color = ConnectPalette.Alert,
            radius = maxR * fill,
            center = Offset(size.width / 2f, size.height / 2f),
        )
    }
}
