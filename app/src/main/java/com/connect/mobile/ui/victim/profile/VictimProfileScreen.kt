package com.connect.mobile.ui.victim.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.R
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.ui.common.ConnectCard
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.ConnectSecondaryButton
import com.connect.mobile.ui.common.ErrorBanner
import com.connect.mobile.ui.common.PageDots
import com.connect.mobile.ui.common.SupplementaryDisclaimer
import com.connect.mobile.ui.common.SurvivalGuidancePanel
import com.connect.mobile.ui.theme.ConnectPalette
import com.connect.mobile.victim.profile.ShareField
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileViewModel

/** Sayfa sayısı: genel bilgi, paylaşım seçenekleri, rıza ve güvenlik. */
private const val PAGE_COUNT = 3

/** Compose testlerinin sayfa kaydırmasını bulması için etiket. */
const val PROFILE_PAGER_TAG = "profile_pager"

/** Kişi sayısı değerinin test etiketi (ekrandaki başka "1" metinleriyle karışmasın). */
const val PROFILE_HEADCOUNT_TAG = "profile_headcount_value"

/** Profil okunana kadar false: tüm düzenleme kontrolleri pasif görünür ve dokunuşa kapalıdır. */
private val LocalEditable = compositionLocalOf { true }

/** Hata uyarısı belirince TalkBack okur (ör. anahtar kayıt hatasıyla geri döndüğünde nedeni duyulur). */
private val AnnouncedBanner = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }

/**
 * OSP-91 (E1): afetzede profili ve rıza ekranı. Ana ekrandaki "Profil ve rıza" kutusuyla açılır.
 *
 * Ekran üç sayfaya bölünmüştür ve sayfalar yatay kaydırılır (ekran uzayıp Geri düğmesi en alta düşmesin diye).
 * Geri düğmesi üst çubuktadır. Her BLE paylaşım alanının kendi anahtarı vardır ve varsayılan KAPALIDIR;
 * değer seçicileri her zaman görünür (değerler yerelde saklanır), anahtar yalnızca yayına girip girmeyeceğini
 * belirler. Acil durum kişisi BLE'ye gitmez. Geri çekme ve silme onay ister, çünkü geri alınamaz.
 */
@Composable
fun VictimProfileScreen(
    viewModel: VictimProfileViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val loaded by viewModel.loaded.collectAsStateWithLifecycle()
    val loadFailed by viewModel.loadFailed.collectAsStateWithLifecycle()
    val saveFailed by viewModel.saveFailed.collectAsStateWithLifecycle()
    val deleteFailed by viewModel.deleteFailed.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<ProfileConfirm?>(null) }
    val pagerState = rememberPagerState(pageCount = { PAGE_COUNT })

    ConnectScreenBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(
                        text = stringResource(R.string.profile_back),
                        color = ConnectPalette.Primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            ConnectCard(modifier = Modifier.weight(1f)) {
                Icon(
                    painter = painterResource(R.drawable.ic_profile_person),
                    contentDescription = null,
                    tint = ConnectPalette.Primary,
                    modifier = Modifier.size(56.dp),
                )
                Text(
                    text = stringResource(R.string.profile_title),
                    color = ConnectPalette.Primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.02.em,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                PageDots(
                    current = pagerState.currentPage,
                    count = PAGE_COUNT,
                    description = stringResource(R.string.profile_page_indicator, pagerState.currentPage + 1, PAGE_COUNT),
                )
                Text(
                    text = stringResource(pageTitleRes(pagerState.currentPage)),
                    style = MaterialTheme.typography.titleMedium,
                    color = ConnectPalette.Text,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                // Okuma/yazma hatası (ör. şifreleme anahtarı): uygulama çökmez, kullanıcı bilgilendirilir.
                // Uyarılar sonraki başarılı okuma/kayıtta kendiliğinden kapanır.
                if (loadFailed) {
                    ErrorBanner(text = stringResource(R.string.profile_load_error), modifier = AnnouncedBanner)
                    ConnectSecondaryButton(text = stringResource(R.string.profile_retry), onClick = viewModel::retryLoad)
                } else if (saveFailed) {
                    ErrorBanner(text = stringResource(R.string.profile_save_error), modifier = AnnouncedBanner)
                }
                // KVKK: silme başarısızsa okuma hatası uyarısı açıkken de gösterilir; kullanıcı silindiğini sanmamalı.
                if (deleteFailed) ErrorBanner(text = stringResource(R.string.profile_delete_error), modifier = AnnouncedBanner)

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag(PROFILE_PAGER_TAG),
                    verticalAlignment = Alignment.Top,
                ) { page ->
                    CompositionLocalProvider(LocalEditable provides loaded) {
                        Column(
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            when (page) {
                                0 -> GeneralPage(profile = profile, viewModel = viewModel)
                                1 -> SharingPage(profile = profile, viewModel = viewModel)
                                else -> ConsentPage(
                                    // KVKK silme hakkı: okunamayan kayıt da silinebilir.
                                    deleteEnabled = loaded || loadFailed,
                                    onWithdraw = { confirm = ProfileConfirm.WITHDRAW },
                                    onDelete = { confirm = ProfileConfirm.DELETE },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = {
                Text(
                    stringResource(
                        if (action == ProfileConfirm.WITHDRAW) R.string.profile_confirm_withdraw else R.string.profile_confirm_delete,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (action == ProfileConfirm.WITHDRAW) viewModel.withdrawConsents() else viewModel.deleteProfile()
                        confirm = null
                    },
                ) { Text(stringResource(R.string.profile_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.profile_cancel)) }
            },
        )
    }
}


private enum class ProfileConfirm { WITHDRAW, DELETE }

private fun pageTitleRes(page: Int): Int = when (page) {
    0 -> R.string.profile_page_general
    1 -> R.string.profile_page_sharing
    else -> R.string.profile_page_consent
}

@Composable
private fun GeneralPage(profile: VictimProfile, viewModel: VictimProfileViewModel) {
    Text(
        text = stringResource(R.string.profile_intro),
        style = MaterialTheme.typography.bodySmall,
        color = ConnectPalette.TextMuted,
        textAlign = TextAlign.Center,
    )
    SupplementaryDisclaimer()

    SectionTitle(stringResource(R.string.profile_headcount))
    HeadcountStepper(value = profile.headcount, onChange = viewModel::setHeadcount)

    OutlinedTextField(
        value = profile.emergencyContact,
        onValueChange = viewModel::setEmergencyContact,
        label = { Text(stringResource(R.string.profile_emergency_contact)) },
        singleLine = true,
        enabled = LocalEditable.current,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SharingPage(profile: VictimProfile, viewModel: VictimProfileViewModel) {
    // KVKK: açık rıza için bilgilendirme rızadan ÖNCE gelir. Şifresiz yayın ve geri alınamayan kopyalar
    // uyarısı, paylaşım anahtarlarından önce bu sayfanın başında gösterilir.
    InfoPanel(title = stringResource(R.string.profile_privacy_title)) {
        BulletLine(text = stringResource(R.string.profile_privacy_unencrypted))
        BulletLine(text = stringResource(R.string.profile_privacy_nonrecallable))
    }
    Text(
        text = stringResource(R.string.profile_optional_title),
        style = MaterialTheme.typography.titleSmall,
        color = ConnectPalette.Primary,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = stringResource(R.string.profile_share_hint),
        style = MaterialTheme.typography.bodySmall,
        color = ConnectPalette.TextMuted,
        textAlign = TextAlign.Center,
    )

    ShareSection(
        title = stringResource(R.string.profile_blood_type),
        shared = profile.share.bloodType,
        onShareChange = { viewModel.setShare(ShareField.BLOOD_TYPE, it) },
    ) {
        val options = listOf<Pair<BloodType?, String>>(null to stringResource(R.string.profile_unspecified)) +
            BloodType.entries.filter { it != BloodType.UNSPECIFIED }.map { it to it.shortLabel() }
        ChoiceGrid(options = options, selected = profile.bloodType, onSelect = viewModel::setBloodType)
    }

    ShareSection(
        title = stringResource(R.string.profile_age_group),
        shared = profile.share.ageGroup,
        onShareChange = { viewModel.setShare(ShareField.AGE_GROUP, it) },
    ) {
        val options = listOf<Pair<AgeGroup?, String>>(null to stringResource(R.string.profile_unspecified)) +
            AgeGroup.entries.filter { it != AgeGroup.UNSPECIFIED }.map { it to ageLabel(it) }
        ChoiceGrid(options = options, selected = profile.ageGroup, onSelect = viewModel::setAgeGroup)
    }

    ShareSection(
        title = stringResource(R.string.profile_gender),
        shared = profile.share.gender,
        onShareChange = { viewModel.setShare(ShareField.GENDER, it) },
    ) {
        val options = listOf<Pair<Gender?, String>>(null to stringResource(R.string.profile_unspecified)) +
            Gender.entries.filter { it != Gender.UNSPECIFIED }.map { it to genderLabel(it) }
        ChoiceGrid(options = options, selected = profile.gender, onSelect = viewModel::setGender)
    }

    ShareSection(
        title = stringResource(R.string.profile_allergies),
        shared = profile.share.allergies,
        onShareChange = { viewModel.setShare(ShareField.ALLERGIES, it) },
    ) {
        listOf(Allergy.ANTIBIOTICS, Allergy.NSAID, Allergy.LATEX).forEach { allergy ->
            CheckRow(
                label = stringResource(allergyLabelRes(allergy)),
                checked = allergy in profile.allergies,
                onToggle = { viewModel.toggleAllergy(allergy) },
            )
        }
    }

    ShareSection(
        title = stringResource(R.string.profile_chronic),
        shared = profile.share.chronic,
        onShareChange = { viewModel.setShare(ShareField.CHRONIC, it) },
    ) {
        listOf(
            ChronicCondition.DIABETES_INSULIN,
            ChronicCondition.ANTICOAGULANT,
            ChronicCondition.KIDNEY_DIALYSIS,
        ).forEach { condition ->
            CheckRow(
                label = stringResource(chronicLabelRes(condition)),
                checked = condition in profile.chronicConditions,
                onToggle = { viewModel.toggleChronic(condition) },
            )
        }
    }
}

@Composable
private fun ConsentPage(deleteEnabled: Boolean, onWithdraw: () -> Unit, onDelete: () -> Unit) {
    SurvivalGuidancePanel()
    Text(
        text = stringResource(R.string.profile_saved_hint),
        style = MaterialTheme.typography.bodySmall,
        color = ConnectPalette.TextMuted,
        textAlign = TextAlign.Center,
    )

    ConnectSecondaryButton(
        text = stringResource(R.string.profile_withdraw),
        onClick = onWithdraw,
        enabled = LocalEditable.current,
    )
    ConnectSecondaryButton(
        text = stringResource(R.string.profile_delete),
        onClick = onDelete,
        color = ConnectPalette.Danger,
        enabled = deleteEnabled,
    )
}

/** Sayfa içi bilgi paneli: yumuşak zemin, 12dp köşe, başlık ve içerik. Uzun metin yerine kısa bölümler. */
@Composable
private fun InfoPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ConnectPalette.InputBackground)
            .border(1.dp, ConnectPalette.Divider, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = ConnectPalette.Primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

/** Gizlilik maddesi: lacivert nokta ve kısa açıklama. */
@Composable
private fun BulletLine(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(ConnectPalette.Primary),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = ConnectPalette.Text,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = ConnectPalette.Primary,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Start,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun HeadcountStepper(value: Int, onChange: (Int) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StepperButton(
            symbol = "−",
            description = stringResource(R.string.profile_headcount_decrease),
            enabled = value > VictimProfile.HEADCOUNT_MIN,
            onClick = { onChange(value - 1) },
        )
        Text(
            text = value.toString(),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = ConnectPalette.Text,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 56.dp).testTag(PROFILE_HEADCOUNT_TAG),
        )
        StepperButton(
            symbol = "+",
            description = stringResource(R.string.profile_headcount_increase),
            enabled = value < VictimProfile.HEADCOUNT_MAX,
            onClick = { onChange(value + 1) },
        )
    }
}

@Composable
private fun StepperButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val enabled = enabled && LocalEditable.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .border(1.dp, ConnectPalette.ControlBorder, RoundedCornerShape(12.dp))
            .semantics { contentDescription = description }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = if (enabled) ConnectPalette.Primary else ConnectPalette.TextMuted,
        )
    }
}

/** Bir paylaşım alanı: başlık, paylaşım anahtarı ve değer seçicisi. Anahtar varsayılan kapalıdır. */
@Composable
private fun ShareSection(
    title: String,
    shared: Boolean,
    onShareChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = ConnectPalette.Text,
            fontWeight = FontWeight.SemiBold,
        )
        SwitchRow(
            label = stringResource(R.string.profile_share_switch),
            // TalkBack beş anahtarı ayırt edebilsin: "Kan grubunu paylaş" gibi alan adıyla okunur.
            description = stringResource(R.string.profile_share_field, title),
            checked = shared,
            onCheckedChange = onShareChange,
        )
        content()
    }
}

@Composable
private fun SwitchRow(label: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val enabled = LocalEditable.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // Görünen kısa "Paylaş" metni TalkBack'te ayrıca okunmaz; satır alan adıyla okunur.
        Text(
            text = label,
            color = if (enabled) ConnectPalette.Text else ConnectPalette.TextMuted,
            modifier = Modifier.weight(1f).clearAndSetSemantics { },
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    val enabled = LocalEditable.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(text = label, color = if (enabled) ConnectPalette.Text else ConnectPalette.TextMuted)
    }
}

/** Seçenekler iki sütunlu tek seçimli kutular olur. `null` değer "Belirtilmedi" seçeneğidir. */
@Composable
private fun <T> ChoiceGrid(options: List<Pair<T?, String>>, selected: T?, onSelect: (T?) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (value, label) ->
                    ChoiceChip(
                        label = label,
                        selected = value == selected,
                        onClick = { onSelect(value) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val enabled = LocalEditable.current
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (selected) ConnectPalette.Primary.copy(alpha = 0.1f) else Color.White)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) ConnectPalette.Primary else ConnectPalette.ControlBorder,
                shape = shape,
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) ConnectPalette.Primary else ConnectPalette.Text,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Kan grubu gösterimi evrensel tıbbi kısaltmadır; çevrilmez. */
private fun BloodType.shortLabel(): String = when (this) {
    BloodType.A_POS -> "A+"
    BloodType.A_NEG -> "A−"
    BloodType.B_POS -> "B+"
    BloodType.B_NEG -> "B−"
    BloodType.AB_POS -> "AB+"
    BloodType.AB_NEG -> "AB−"
    BloodType.O_POS -> "O+"
    BloodType.O_NEG -> "O−"
    BloodType.UNSPECIFIED -> ""
}

@Composable
private fun ageLabel(group: AgeGroup): String = stringResource(
    when (group) {
        AgeGroup.AGE_0_2 -> R.string.profile_age_0_2
        AgeGroup.AGE_3_12 -> R.string.profile_age_3_12
        AgeGroup.AGE_13_17 -> R.string.profile_age_13_17
        AgeGroup.AGE_18_64 -> R.string.profile_age_18_64
        AgeGroup.AGE_65_PLUS -> R.string.profile_age_65_plus
        AgeGroup.UNSPECIFIED -> R.string.profile_unspecified
    },
)

@Composable
private fun genderLabel(gender: Gender): String = stringResource(
    when (gender) {
        Gender.FEMALE -> R.string.profile_gender_female
        Gender.MALE -> R.string.profile_gender_male
        Gender.OTHER -> R.string.profile_gender_other
        Gender.UNSPECIFIED -> R.string.profile_unspecified
    },
)

private fun allergyLabelRes(allergy: Allergy): Int = when (allergy) {
    Allergy.ANTIBIOTICS -> R.string.profile_allergy_antibiotics
    Allergy.NSAID -> R.string.profile_allergy_nsaid
    Allergy.LATEX -> R.string.profile_allergy_latex
}

private fun chronicLabelRes(condition: ChronicCondition): Int = when (condition) {
    ChronicCondition.DIABETES_INSULIN -> R.string.profile_chronic_diabetes
    ChronicCondition.ANTICOAGULANT -> R.string.profile_chronic_anticoagulant
    ChronicCondition.KIDNEY_DIALYSIS -> R.string.profile_chronic_kidney
}
