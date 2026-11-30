package com.connect.mobile.ui.login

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.ui.AuthUiState
import com.connect.mobile.ui.LoginForm
import com.connect.mobile.ui.common.ConnectHeader
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.common.SeismographBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import com.connect.mobile.ui.common.CellGrid
import com.connect.mobile.ui.common.ChangeModeButton
import com.connect.mobile.ui.common.PasswordVisibilityIcon
import com.connect.mobile.ui.mode.RescuerPictogram
import com.connect.mobile.ui.common.messageRes
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * Saha kurtarıcısı girişi. OSP-94: web giriş ekranıyla aynı düzen (sismik arka plan, beyaz kart, kırmızı üst şerit,
 * sarı bilgilendirme kutusu, kırmızı giriş düğmesi). Durum ve olay akışı değişmedi.
 */
@Composable
fun LoginScreen(
    state: AuthUiState,
    form: LoginForm,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    // OSP-84: mod seçimine dönüş; null ise düğme gösterilmez (varsayılan, mevcut çağıranlar değişmez).
    onChangeMode: (() -> Unit)? = null,
) {
    val idle = state as? AuthUiState.LoginIdle
    val busy = idle == null
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val cardShape = RoundedCornerShape(14.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(ConnectPalette.BackgroundTop, ConnectPalette.BackgroundBottom))),
    ) {
        CellGrid(modifier = Modifier.fillMaxSize())
        SeismographBackground(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .shadow(elevation = 12.dp, shape = cardShape)
                    .clip(cardShape)
                    .background(ConnectPalette.Surface)
                    .drawBehind {
                        // Web'deki kırmızı üst şerit (.login-card border-top).
                        drawRect(ConnectPalette.Alert, size = Size(size.width, 4.dp.toPx()))
                    }
                    .border(1.dp, ConnectPalette.Text.copy(alpha = 0.08f), cardShape)
                    .padding(start = 28.dp, end = 28.dp, top = 32.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ConnectHeader(mark = { RescuerRoleBadge() })

                Text(
                    text = stringResource(R.string.login_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = ConnectPalette.Primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.login_online_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = ConnectPalette.TextMuted,
                )

                idle?.error?.let {
                    ErrorBanner(text = stringResource(it.messageRes()))
                }
                if (idle?.loggedOut == true && idle.error == null) {
                    Text(stringResource(R.string.login_logged_out), color = ConnectPalette.Primary)
                }
                // OSP-76: queued records are kept on the device and upload after this sign-in.
                if (idle != null && idle.pendingUploads > 0) {
                    Text(
                        stringResource(R.string.sync_pending_after_sign_in, idle.pendingUploads),
                        color = ConnectPalette.TextMuted,
                    )
                }

                OutlinedTextField(
                    value = form.email,
                    onValueChange = onEmailChange,
                    label = { Text(stringResource(R.string.login_email)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    colors = loginFieldColors(),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.password,
                    onValueChange = onPasswordChange,
                    label = { Text(stringResource(R.string.login_password)) },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!busy) onSubmit() }),
                    trailingIcon = {
                        // Web'deki gibi göz ikonu; erişilebilir ad metinden gelir (göster/gizle).
                        val toggleLabel = stringResource(
                            if (showPassword) R.string.login_hide_password else R.string.login_show_password,
                        )
                        IconButton(
                            onClick = { showPassword = !showPassword },
                            modifier = Modifier.semantics { contentDescription = toggleLabel },
                        ) {
                            PasswordVisibilityIcon(visible = showPassword)
                        }
                    },
                    colors = loginFieldColors(),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = onSubmit,
                    enabled = !busy,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ConnectPalette.Alert,
                        contentColor = ConnectPalette.White,
                        disabledContainerColor = ConnectPalette.Alert.copy(alpha = 0.5f),
                        disabledContentColor = ConnectPalette.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.login_submit),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                }
                progressText(state)?.let { text ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = ConnectPalette.Primary)
                        Text(stringResource(text), color = ConnectPalette.TextMuted)
                    }
                }

                // OSP-84: Kurtarıcı modundan çıkış yalnızca LoginIdle iken; giriş sürerken ya da görev aktifken
                // mod değiştirilemez (yarım kalan oturum işlemi veya açık görev yanlışlıkla terk edilmesin).
                if (idle != null && onChangeMode != null) {
                    // Victim ekranıyla aynı görünüm: beyaz, ince kenarlıklı, hafif gölgeli düğme.
                    ChangeModeButton(enabled = true, onClick = onChangeMode)
                }

                HorizontalDivider(modifier = Modifier.padding(top = 4.dp), color = ConnectPalette.Divider)
                Text(
                    text = stringResource(R.string.login_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = ConnectPalette.Footer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Web giriş alanlarının renkleri: açık zemin, gri kenarlık, odakta kırmızı çerçeve. */
@Composable
private fun loginFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = ConnectPalette.Alert,
    unfocusedBorderColor = ConnectPalette.Border,
    focusedContainerColor = ConnectPalette.Surface,
    unfocusedContainerColor = ConnectPalette.InputBackground,
    focusedLabelColor = ConnectPalette.Alert,
    unfocusedLabelColor = ConnectPalette.Label,
    cursorColor = ConnectPalette.Alert,
    focusedTextColor = ConnectPalette.Text,
    unfocusedTextColor = ConnectPalette.Text,
)

/** Giriş kartının rol logosu: kırmızı daire içinde Field Rescuer piktogramı (uygulama logosunun yerine). */
@Composable
private fun RescuerRoleBadge() {
    Box(
        modifier = Modifier
            .padding(bottom = 4.dp)
            .size(52.dp)
            .background(ConnectPalette.Alert, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        RescuerPictogram(color = ConnectPalette.White, size = 30.dp)
    }
}

private fun progressText(state: AuthUiState): Int? = when (state) {
    AuthUiState.SigningIn -> R.string.login_progress_signing_in
    AuthUiState.BindingSession -> R.string.login_progress_binding
    AuthUiState.TearingDown -> R.string.login_progress_tearing_down
    else -> null
}
