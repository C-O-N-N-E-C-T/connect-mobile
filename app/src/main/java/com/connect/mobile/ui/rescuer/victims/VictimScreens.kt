package com.connect.mobile.ui.rescuer.victims

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.connect.mobile.R
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.rescuer.victims.VictimListRules
import com.connect.mobile.ui.common.ConnectCard
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.common.SupplementaryDisclaimer
import com.connect.mobile.ui.common.stackTransition
import com.connect.mobile.ui.mode.VictimPictogram
import com.connect.mobile.ui.theme.ConnectPalette
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** OSP-106: detaydaki sinyal yolu satırı (androidTest: VictimDetailScreenTest). */
const val VICTIM_SIGNAL_PATH_TAG = "victim_signal_path"

/**
 * OSP-93 (#11): kurtarıcı afetzede akışı. Liste ↔ detay yığını; detay yalnızca bir afetzede seçilince açılır.
 * Geri tuşu önce detaydan listeye, sonra akıştan çıkar.
 */
@Composable
fun VictimsRoute(
    listViewModel: VictimListViewModel,
    newDetailViewModel: (Long) -> VictimDetailViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    // Yalnızca debug derlemesinde dolu (örnek veri düğmesi); release'te boş.
    debugActions: @Composable () -> Unit = {},
) {
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    BackHandler(enabled = selected != null) { selected = null }
    val listState by listViewModel.state.collectAsStateWithLifecycle()

    AnimatedContent(
        targetState = selected,
        // Liste kökte, detay üstünde: ileri sağdan, geri soldan (yığın geçişi).
        transitionSpec = stackTransition<Long?> { if (it == null) 0 else 1 },
        label = "rescuer-victims",
        modifier = modifier,
    ) { id ->
        if (id == null) {
            VictimListScreen(
                state = listState,
                onOpen = { selected = it },
                onBack = onBack,
                onRetry = listViewModel::retry,
                debugActions = debugActions,
            )
        } else {
            val detailViewModel: VictimDetailViewModel = viewModel(
                key = "victim-$id",
                factory = viewModelFactory { initializer { newDetailViewModel(id) } },
            )
            val detail by detailViewModel.state.collectAsStateWithLifecycle()
            val noteSaveFailed by detailViewModel.noteSaveFailed.collectAsStateWithLifecycle()
            val noteSaving by detailViewModel.noteSaving.collectAsStateWithLifecycle()
            VictimDetailScreen(
                state = detail,
                noteSaveFailed = noteSaveFailed,
                noteSaving = noteSaving,
                onAddNote = detailViewModel::addNote,
                onBack = { selected = null },
            )
        }
    }
}

@Composable
fun VictimListScreen(
    state: VictimListUiState,
    onOpen: (Long) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
    debugActions: @Composable () -> Unit = {},
) {
    ConnectScreenBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackRow(onBack)
            ConnectCard {
                // Victim modundaki rol simgesiyle aynı: lacivert daire içinde Victim piktogramı.
                Box(
                    modifier = Modifier.size(40.dp).background(ConnectPalette.Primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    VictimPictogram(color = ConnectPalette.White, size = 24.dp)
                }
                Text(
                    text = stringResource(R.string.victims_title),
                    color = ConnectPalette.Primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.02.em,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.victims_ble_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = ConnectPalette.TextMuted,
                    textAlign = TextAlign.Center,
                )
            }
            debugActions()
            when {
                state.error -> ConnectCard {
                    ErrorBanner(text = stringResource(R.string.victims_load_error))
                    PrimaryAction(text = stringResource(R.string.victims_retry), onClick = onRetry)
                }
                !state.loaded -> Text(
                    text = stringResource(R.string.victims_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectPalette.TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.items.isEmpty() -> ConnectCard {
                    Text(
                        text = stringResource(R.string.victims_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectPalette.Text,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.victims_absence_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = ConnectPalette.TextMuted,
                        textAlign = TextAlign.Center,
                    )
                    SupplementaryDisclaimer()
                }
                else -> state.items.forEach { card -> VictimCard(card = card, onClick = { onOpen(card.sessionId) }) }
            }
        }
    }
}

@Composable
fun VictimDetailScreen(
    state: VictimDetailUi,
    noteSaveFailed: Boolean,
    onAddNote: (String, () -> Unit) -> Boolean,
    noteSaving: Boolean = false,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ConnectScreenBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BackRow(onBack)
            when (state) {
                VictimDetailUi.Loading -> Text(
                    text = stringResource(R.string.victims_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ConnectPalette.TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                VictimDetailUi.NotFound -> ConnectCard {
                    Text(
                        text = stringResource(R.string.victims_deleted),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ConnectPalette.Text,
                        textAlign = TextAlign.Center,
                    )
                }
                VictimDetailUi.Failed -> ConnectCard {
                    ErrorBanner(text = stringResource(R.string.victims_load_error))
                }
                is VictimDetailUi.Loaded -> {
                    ConnectCard {
                        Text(
                            text = stringResource(R.string.victims_detail_title, state.card.shortId),
                            color = ConnectPalette.Primary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.02.em,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.victims_ble_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = ConnectPalette.TextMuted,
                            textAlign = TextAlign.Center,
                        )
                        ActivityBadge(state.card.activity)
                        CardFacts(state.card)
                        SignalPath(state.card)
                    }
                    HealthCard(state.health)
                    NotesCard(
                        notes = state.notes,
                        saveFailed = noteSaveFailed,
                        saving = noteSaving,
                        onAddNote = onAddNote,
                    )
                }
            }
        }
    }
}

/** OSP-106 (S6-7): detayda sinyal yolu: "Doğrudan sinyal" ya da "Aktarıldı – N atlama" (çoğul doğru, EN/TR). */
@Composable
private fun SignalPath(card: VictimCardUi) {
    val text = if (card.relayed) {
        pluralStringResource(R.plurals.victims_relayed_hops, card.hopCount, card.hopCount)
    } else {
        stringResource(R.string.victims_direct_signal)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = ConnectPalette.Text,
        modifier = Modifier.testTag(VICTIM_SIGNAL_PATH_TAG),
    )
}

@Composable
private fun BackRow(onBack: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.victims_back), color = ConnectPalette.Primary, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun VictimCard(card: VictimCardUi, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White)
            .border(1.dp, ConnectPalette.Divider, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = card.shortId,
                color = ConnectPalette.Primary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                modifier = Modifier.weight(1f),
            )
            ActivityBadge(card.activity)
        }
        CardFacts(card)
    }
}

@Composable
private fun CardFacts(card: VictimCardUi) {
    val lastSeen = formatDateTime(card.lastSeenAtMs)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.victims_card_headcount, card.headcount), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.Text)
        Text(stringResource(R.string.victims_card_battery, card.batteryPct), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.Text)
        Text(stringResource(R.string.victims_card_duration, card.liveDurationMin.toInt()), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.Text)
        Text(stringResource(R.string.victims_card_last_seen, lastSeen), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.TextMuted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(stringResource(if (card.relayed) R.string.victims_relayed else R.string.victims_direct))
            if (card.signalLost) Chip(stringResource(R.string.victims_signal_lost), alert = true)
        }
    }
}

@Composable
private fun ActivityBadge(activity: ActivityState) {
    // Üç durum da metinle gösterilir (renk tek başına bilgi taşımaz). "Ölüm" ifadesi kullanılmaz (AC-13).
    val text = stringResource(
        when (activity) {
            ActivityState.INCONCLUSIVE -> R.string.victims_activity_inconclusive
            ActivityState.DETECTED -> R.string.victims_activity_detected
            ActivityState.NOT_DETECTED -> R.string.victims_activity_none
        },
    )
    Chip(text, alert = activity == ActivityState.DETECTED)
}

@Composable
private fun Chip(text: String, alert: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.SemiBold,
        color = if (alert) ConnectPalette.Alert else ConnectPalette.Primary,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(ConnectPalette.InputBackground)
            .border(1.dp, ConnectPalette.Divider, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun HealthCard(health: HealthInfo) {
    val rows = healthRows(health)
    ConnectCard {
        Text(
            text = stringResource(R.string.victims_health_title),
            color = ConnectPalette.Primary,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            modifier = Modifier.semantics { heading() },
        )
        // AC-29: her sağlık özetinin yanında doğrulanmamışlık etiketi zorunludur.
        Text(
            text = stringResource(R.string.victims_unverified),
            style = MaterialTheme.typography.bodySmall,
            color = ConnectPalette.WarningText,
            fontWeight = FontWeight.SemiBold,
        )
        if (rows.isEmpty()) {
            Text(
                text = stringResource(R.string.victims_no_consent),
                style = MaterialTheme.typography.bodySmall,
                color = ConnectPalette.TextMuted,
            )
        } else {
            rows.forEach { (label, value) ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = ConnectPalette.TextMuted, modifier = Modifier.weight(1f))
                    Text(value, style = MaterialTheme.typography.bodySmall, color = ConnectPalette.Text, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun NotesCard(
    notes: List<FieldNote>,
    saveFailed: Boolean,
    saving: Boolean,
    onAddNote: (String, () -> Unit) -> Boolean,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    ConnectCard {
        Text(
            text = stringResource(R.string.victims_notes_title),
            color = ConnectPalette.Primary,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            modifier = Modifier.semantics { heading() },
        )
        if (notes.isEmpty()) {
            Text(stringResource(R.string.victims_no_notes), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.TextMuted)
        } else {
            notes.forEach { note ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(note.text, style = MaterialTheme.typography.bodyMedium, color = ConnectPalette.Text)
                    Text(formatDateTime(note.createdAtMs), style = MaterialTheme.typography.bodySmall, color = ConnectPalette.TextMuted)
                }
                HorizontalDivider(color = ConnectPalette.Divider)
            }
        }
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                invalid = false
            },
            label = { Text(stringResource(R.string.victims_note_hint)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        if (invalid) ErrorBanner(text = stringResource(R.string.victims_note_invalid))
        if (saveFailed) ErrorBanner(text = stringResource(R.string.victims_note_save_failed))
        PrimaryAction(
            text = stringResource(R.string.victims_note_add),
            // Kayıt sürerken pasif: hızlı çift dokunuş aynı notu iki kez göndermez.
            enabled = !saving,
            onClick = {
                // Taslak yalnızca yazma başarılı olduğunda temizlenir; başarısızsa metin korunur.
                val accepted = onAddNote(draft) { draft = "" }
                invalid = !accepted
            },
        )
    }
}

/** Yalnızca rıza verilmiş alanlar listelenir; null alan hiç gösterilmez. Belirtilmemiş değerler "Belirtilmedi" olur. */
@Composable
private fun healthRows(health: HealthInfo): List<Pair<String, String>> {
    val rows = mutableListOf<Pair<String, String>>()
    val unspecified = stringResource(R.string.victims_unspecified)
    health.bloodType?.let {
        val value = if (it == BloodType.UNSPECIFIED) unspecified else bloodShort(it)
        rows += stringResource(R.string.victims_health_blood) to value
    }
    health.ageGroup?.let { rows += stringResource(R.string.victims_health_age) to stringResource(ageRes(it)) }
    health.gender?.let { rows += stringResource(R.string.victims_health_gender) to stringResource(genderRes(it)) }
    health.allergies?.let { set ->
        val names = set.map { stringResource(allergyRes(it)) }.joinToString(", ")
        rows += stringResource(R.string.victims_health_allergies) to names.ifEmpty { unspecified }
    }
    health.chronicConditions?.let { set ->
        val names = set.map { stringResource(chronicRes(it)) }.joinToString(", ")
        rows += stringResource(R.string.victims_health_chronic) to names.ifEmpty { unspecified }
    }
    return rows
}

/** Tarih ve saat birlikte (kayıtlar 30 gün tutulur). Biçim yerel ayara göre her kompozisyonda hesaplanır. */
@Composable
private fun formatDateTime(epochMs: Long): String {
    val formatter = remember {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, Locale.getDefault())
    }
    return formatter.format(Date(epochMs))
}

/** Kan grubu evrensel tıbbi kısaltmadır; çevrilmez. */
private fun bloodShort(type: BloodType): String = when (type) {
    BloodType.UNSPECIFIED -> ""
    BloodType.A_POS -> "A+"
    BloodType.A_NEG -> "A−"
    BloodType.B_POS -> "B+"
    BloodType.B_NEG -> "B−"
    BloodType.AB_POS -> "AB+"
    BloodType.AB_NEG -> "AB−"
    BloodType.O_POS -> "O+"
    BloodType.O_NEG -> "O−"
}

private fun ageRes(group: AgeGroup): Int = when (group) {
    AgeGroup.UNSPECIFIED -> R.string.victims_unspecified
    AgeGroup.AGE_0_2 -> R.string.victims_age_0_2
    AgeGroup.AGE_3_12 -> R.string.victims_age_3_12
    AgeGroup.AGE_13_17 -> R.string.victims_age_13_17
    AgeGroup.AGE_18_64 -> R.string.victims_age_18_64
    AgeGroup.AGE_65_PLUS -> R.string.victims_age_65_plus
}

private fun genderRes(gender: Gender): Int = when (gender) {
    Gender.UNSPECIFIED -> R.string.victims_unspecified
    Gender.FEMALE -> R.string.victims_gender_female
    Gender.MALE -> R.string.victims_gender_male
    Gender.OTHER -> R.string.victims_gender_other
}

private fun allergyRes(allergy: Allergy): Int = when (allergy) {
    Allergy.ANTIBIOTICS -> R.string.victims_allergy_antibiotics
    Allergy.NSAID -> R.string.victims_allergy_nsaid
    Allergy.LATEX -> R.string.victims_allergy_latex
}

private fun chronicRes(condition: ChronicCondition): Int = when (condition) {
    ChronicCondition.DIABETES_INSULIN -> R.string.victims_chronic_diabetes
    ChronicCondition.ANTICOAGULANT -> R.string.victims_chronic_anticoagulant
    ChronicCondition.KIDNEY_DIALYSIS -> R.string.victims_chronic_kidney
}

/** Birincil eylem: dolu lacivert (afetzede modu rengi), beyaz yazı, en az 48dp. */
@Composable
private fun PrimaryAction(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ConnectPalette.Primary, contentColor = ConnectPalette.White),
    ) {
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}
