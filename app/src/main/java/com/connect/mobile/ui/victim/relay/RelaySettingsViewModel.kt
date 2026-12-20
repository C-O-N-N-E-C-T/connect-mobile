package com.connect.mobile.ui.victim.relay

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.relay.RelayBatteryPolicy
import com.connect.mobile.relay.RelayConsentStore
import com.connect.mobile.relay.RelayController
import com.connect.mobile.relay.RelayEvent
import com.connect.mobile.relay.RelaySettings
import com.connect.mobile.relay.RelayState
import com.connect.mobile.sos.broadcast.BatteryReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** OSP-104 (S6-5): anahtar açılmak istendiğinde aktarıcıya girişi engelleyen ön koşul (FR-RL-01). */
sealed interface EntryBlock {
    /** Pil biliniyor ama %20'nin altında. */
    data class BatteryLow(val pct: Int) : EntryBlock

    /** Pil okunamadı (K17: güvenli yön, giriş yok). */
    data object BatteryUnknown : EntryBlock

    /** Bluetooth kapalı ya da adaptör yok. */
    data object BluetoothOff : EntryBlock

    /** Zorunlu izinlerden en az biri verilmedi (AC-S6-5.7). */
    data object Permissions : EntryBlock
}

/**
 * OSP-104 (S6-5): aktarıcı ekranının durumu.
 *
 * @param loaded depo ilk kez okundu mu (okunmadan onay sayfası ya da anahtar gösterilmez).
 * @param missingPermissions verilmemiş zorunlu izinler ([RelayPermissions.required]).
 * @param permissionsPermanentlyDenied son istekte izin kalıcı reddedildi: "Ayarları aç" gösterilir.
 */
data class RelayUiState(
    val loaded: Boolean = false,
    val hasConsent: Boolean = false,
    val enabled: Boolean = false,
    val relayState: RelayState = RelayState.Off,
    val batteryPct: Int? = null,
    val missingPermissions: List<String> = emptyList(),
    val bluetoothOn: Boolean = true,
    val entryBlocked: EntryBlock? = null,
    val saveError: Boolean = false,
    val permissionsPermanentlyDenied: Boolean = false,
)

/**
 * OSP-104 (S6-5): aktarıcı onayı ve anahtarı.
 *
 * Sıra kuralı (OSP-91 `VictimProfileViewModel.persistThenNotify` ile aynı): önce depoya yazılır, denetleyiciye
 * olay ANCAK yazma başarılıysa gönderilir. Yazma başarısızsa [RelayUiState.saveError] açılır, denetleyiciye
 * hiçbir olay gitmez ve ekran depodaki önceki durumu göstermeye devam eder (AC-S6-5.9). Bir sonraki
 * başarılı yazma hatayı temizler.
 *
 * Yazma ve bildirim [NonCancellable] içinde birlikte tamamlanır ([guarded]): kullanıcı onayı geri çekip ekranı
 * hemen kapatsa ve ViewModel temizlense bile "onay silindi ama ConsentWithdrawn gitmedi" durumu oluşmaz.
 * Süreç tamamen öldürülürse bu sınıf bir şey yapamaz; gerçek denetleyici (S6-4) açılışta onayı depodan okumalıdır.
 *
 * Bu sınıf `relay/` yerine `ui/victim/relay/` altındadır: `relay/` çekirdeği saf Kotlin olmak zorundadır
 * (S6-1 `RelayPurityTest`), ViewModel ise androidx ve uygulama portlarına bağlıdır.
 *
 * Kapsam: FR-RL-01 giriş ön koşulları burada, kullanıcı anahtarı açarken denetlenir. Aktarım sürerken askı ve
 * devam kararları (pil histerezisi, kendi SOS'u, Bluetooth) gerçek denetleyicinindir (S6-4).
 */
class RelaySettingsViewModel(
    private val controller: RelayController,
    private val store: RelayConsentStore,
    private val battery: BatteryReader,
    private val probe: ReadinessProbe,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    /** Depo ve denetleyici dışındaki, yalnızca bu ekranın tuttuğu bilgiler. */
    private data class Local(
        val batteryPct: Int? = null,
        val missingPermissions: List<String> = emptyList(),
        val bluetoothOn: Boolean = true,
        val entryBlocked: EntryBlock? = null,
        val saveError: Boolean = false,
        val permissionsPermanentlyDenied: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    /** null: depo henüz okunmadı. */
    private val settings = MutableStateFlow<RelaySettings?>(null)

    /** Yazma + bildirim çiftleri sırayla çalışır; iki dokunuş birbirinin arasına girmez. */
    private val writeLock = Mutex()

    /** Bu ekranda daha önce istenmiş izinler (kalıcı ret tahmini için; [RelayPermissions.isPermanentlyDenied]). */
    private val askedPermissions = mutableSetOf<String>()

    val uiState: StateFlow<RelayUiState> = combine(settings, controller.state, local) { s, relay, l ->
        RelayUiState(
            loaded = s != null,
            hasConsent = s?.hasConsent == true,
            enabled = s?.hasConsent == true && s.enabled,
            relayState = relay,
            batteryPct = l.batteryPct,
            missingPermissions = l.missingPermissions,
            bluetoothOn = l.bluetoothOn,
            entryBlocked = l.entryBlocked,
            saveError = l.saveError,
            permissionsPermanentlyDenied = l.permissionsPermanentlyDenied,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RelayUiState())

    init {
        viewModelScope.launch { store.settings.collect { settings.value = it } }
        refresh()
    }

    /** Pil, izin ve Bluetooth bilgisini tazeler (ekran açılınca, öne gelince, izin sonucunda). */
    fun refresh() {
        val facts = readFacts()
        local.update {
            val fresh = it.copy(
                batteryPct = facts.batteryPct,
                missingPermissions = facts.missingPermissions,
                bluetoothOn = facts.bluetoothOn,
                // İzinler artık tamsa "kalıcı ret" bilgisi geçersizdir.
                permissionsPermanentlyDenied = it.permissionsPermanentlyDenied && facts.missingPermissions.isNotEmpty(),
            )
            // Gösterilen engel taze bilgiyle yeniden hesaplanır: izin verildiyse ya da pil yükseldiyse kaybolur,
            // yüzde değiştiyse güncellenir (eski "şu an %19" metni ekranda kalmaz).
            fresh.copy(entryBlocked = if (it.entryBlocked != null) blockFor(fresh) else null)
        }
    }

    /**
     * İzin isteği sonucu. [rationaleBefore] / [rationaleAfter]: istekten önce ve sonra
     * `shouldShowRequestPermissionRationale` true olan izinler. Diyaloğu geri tuşuyla kapatmak kalıcı ret sayılmaz
     * ("İzin ver" kalır); kural [RelayPermissions.isPermanentlyDenied]'da.
     */
    fun onPermissionResult(
        requested: Collection<String>,
        denied: Set<String>,
        rationaleBefore: Set<String>,
        rationaleAfter: Set<String>,
    ) {
        val permanentlyDenied = denied.any { p ->
            RelayPermissions.isPermanentlyDenied(
                rationaleBefore = p in rationaleBefore,
                rationaleAfter = p in rationaleAfter,
                askedBefore = p in askedPermissions,
            )
        }
        askedPermissions += requested
        refresh()
        local.update {
            it.copy(permissionsPermanentlyDenied = permanentlyDenied && it.missingPermissions.isNotEmpty())
        }
    }

    /**
     * "Kabul et ve devam et": onay yazılır, anahtar KAPALI kalır (depo onayla birlikte kapatır). Aktarım ancak
     * kullanıcı anahtarı ayrıca açınca başlar; denetleyiciye burada olay gitmez (açık rıza, T-5.9).
     */
    fun acceptConsent() = guarded {
        persist { store.giveConsent(nowMs()) }
    }

    /**
     * Anahtar. Açarken: onay yoksa hiçbir şey yapılmaz (T-5.3); ön koşul eksikse yazılmaz, olay gitmez ve
     * [RelayUiState.entryBlocked] gösterilir (AC-S6-5.4, AC-S6-5.7). Açma yazması başarısızsa olay gitmez (AC-S6-5.9).
     *
     * Kapatma yönü güvenli tarafta kalır: yazma başarısız olsa da [RelayEvent.Disable] gider ve aktarım durur; hata
     * yine gösterilir (saveError). Denetleyici kapatırken anahtarı kendisi de yazmayı dener (ekip kararı, OSP-103
     * incelemesi).
     */
    fun setEnabled(enabled: Boolean) = guarded {
        if (enabled) {
            if (!store.settings.first().hasConsent) return@guarded
            val block = entryBlock()
            if (block != null) {
                local.update { it.copy(entryBlocked = block) }
                return@guarded
            }
            if (!persist { store.setEnabled(true) }) return@guarded
            local.update { it.copy(entryBlocked = null) }
            controller.send(RelayEvent.Enable)
        } else {
            if (persist { store.setEnabled(false) }) local.update { it.copy(entryBlocked = null) }
            controller.send(RelayEvent.Disable)
        }
    }

    /**
     * Onayı geri çeker (onay diyaloğundan sonra çağrılır). Önce depo, sonra ConsentWithdrawn (H4 / S5). Yazma
     * başarısız olsa da olay gider ([setEnabled] kapatma yönüyle aynı karar): aktarım durur, hata gösterilir ve onay
     * depoda kaldığı için kullanıcı yeniden deneyebilir.
     */
    fun withdrawConsent() = guarded {
        if (persist { store.withdrawConsent() }) local.update { it.copy(entryBlocked = null) }
        controller.send(RelayEvent.ConsentWithdrawn)
    }

    /**
     * Yazma + bildirim çiftini sırayla ve iptal edilemez çalıştırır (OSP-91 `persistThenNotify` ile aynı koruma):
     * ekran kapanıp viewModelScope iptal edilse de başlamış iş yarıda kalmaz.
     */
    private fun guarded(block: suspend () -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) { writeLock.withLock { block() } }
        }
    }

    /** Taze okumaya göre giriş engeli; engel yoksa null. */
    private fun entryBlock(): EntryBlock? {
        refresh()
        return blockFor(local.value)
    }

    /** Verilen bilgiye göre giriş engeli; engel yoksa null. Sıra: izin, Bluetooth, pil. */
    private fun blockFor(l: Local): EntryBlock? {
        if (l.missingPermissions.isNotEmpty()) return EntryBlock.Permissions
        if (!l.bluetoothOn) return EntryBlock.BluetoothOff
        if (RelayBatteryPolicy.canEnter(l.batteryPct)) return null
        val pct = l.batteryPct
        return if (pct == null || pct !in 0..100) EntryBlock.BatteryUnknown else EntryBlock.BatteryLow(pct)
    }

    /**
     * Yazar; başarıda saveError'u temizler ve depoyu yeniden okur, hatada saveError açar. İptal yayılır.
     * Yeniden okuma, açılıştaki bir okuma hatası tercih akışını bitirmiş olsa bile ekranın yazılanı göstermesini sağlar.
     */
    private suspend fun persist(write: suspend () -> Unit): Boolean = try {
        write()
        settings.value = store.settings.first()
        local.update { it.copy(saveError = false) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        local.update { it.copy(saveError = true) }
        false
    }

    private data class Facts(val batteryPct: Int?, val missingPermissions: List<String>, val bluetoothOn: Boolean)

    /** Probe ve pil okuyucu istisna atmaz (sözleşme); yine de pil hatası bilinmiyor sayılır. */
    private fun readFacts(): Facts {
        val snapshot = probe.snapshot()
        val pct = try {
            battery.percent()
        } catch (e: Exception) {
            null
        }
        val radio = snapshot.bluetooth.radio
        return Facts(
            batteryPct = pct,
            missingPermissions = RelayPermissions.missing(snapshot.sdkInt, snapshot.grantedPermissions),
            // UNKNOWN / TURNING_ON engellemez (hazırlık listesiyle aynı yaklaşım); kesin kapalı durumlar engeller.
            bluetoothOn = radio != RadioState.OFF && radio != RadioState.TURNING_OFF && radio != RadioState.NO_ADAPTER,
        )
    }
}
