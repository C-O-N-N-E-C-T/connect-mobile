package com.connect.mobile.ui.victim.relay

import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.readiness.ReadinessTestFacts.radio
import com.connect.mobile.readiness.ReadinessTestFacts.ready
import com.connect.mobile.readiness.ReadinessTestFacts.without
import com.connect.mobile.relay.FakeRelayController
import com.connect.mobile.relay.RELAY_CONSENT_VERSION
import com.connect.mobile.relay.RelayConsentStore
import com.connect.mobile.relay.RelayEvent
import com.connect.mobile.relay.RelaySettings
import com.connect.mobile.relay.RelayState
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** OSP-104 (S6-5): aktarıcı ViewModel'i (sahte denetleyici, bellek içi depo, sahte pil ve probe). */
@OptIn(ExperimentalCoroutinesApi::class)
class RelaySettingsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /**
     * Bellek içi depo. [failNext] > 0 iken sıradaki yazmalar IOException atar. Her başarılı yazmada
     * denetleyicinin o ana kadar aldığı olay sayısı [eventsAtWrite]'a eklenir (sıra kanıtı: önce yazma).
     */
    private class FakeConsentStore(
        initial: RelaySettings = RelaySettings.DEFAULT,
        private val controller: FakeRelayController? = null,
    ) : RelayConsentStore {
        val state = MutableStateFlow(initial)
        var failNext = 0
        val eventsAtWrite = mutableListOf<Int>()

        /** Doluysa yazma diske işlendikten SONRA bu kapı açılana kadar bekler (DataStore'un geç dönüşü). */
        var gateAfterWrite: CompletableDeferred<Unit>? = null
        override val settings: Flow<RelaySettings> = state

        private suspend fun write(block: (RelaySettings) -> RelaySettings) {
            if (failNext > 0) {
                failNext--
                throw IOException("disk full")
            }
            state.value = block(state.value)
            eventsAtWrite += controller?.events?.size ?: 0
            gateAfterWrite?.await()
        }

        override suspend fun giveConsent(nowMs: Long) =
            write { it.copy(consentVersion = RELAY_CONSENT_VERSION, consentAtMs = nowMs, enabled = false) }

        override suspend fun withdrawConsent() =
            write { it.copy(consentVersion = null, consentAtMs = null, enabled = false) }

        override suspend fun setEnabled(enabled: Boolean) = write {
            check(!enabled || it.hasConsent) { "relay consent missing" }
            it.copy(enabled = enabled)
        }
    }

    private class FakeProbe(var facts: ReadinessFacts) : ReadinessProbe {
        override fun snapshot(): ReadinessFacts = facts
        override suspend fun unusedAppRestrictions(): HibernationFact = HibernationFact.DISABLED
    }

    private val consented = RelaySettings(consentVersion = RELAY_CONSENT_VERSION, consentAtMs = 1L, enabled = false)

    private class Rig(
        val vm: RelaySettingsViewModel,
        val controller: FakeRelayController,
        val store: FakeConsentStore,
        val probe: FakeProbe,
        val battery: MutableStateFlow<Int?>,
    )

    private fun TestScope.rig(
        settings: RelaySettings = RelaySettings.DEFAULT,
        batteryPct: Int? = 80,
        facts: ReadinessFacts = ready(),
        relayState: RelayState = RelayState.Off,
    ): Rig {
        val controller = FakeRelayController(relayState)
        val store = FakeConsentStore(settings, controller)
        val probe = FakeProbe(facts)
        val battery = MutableStateFlow(batteryPct)
        val vm = RelaySettingsViewModel(controller, store, { battery.value }, probe, nowMs = { 42L })
        advanceUntilIdle()
        return Rig(vm, controller, store, probe, battery)
    }

    /** T-5.2 (AC-S6-5.1): ilk kurulum: onay yok, kapalı, denetleyiciye hiç olay gitmedi. */
    @Test fun t5_2_freshStoreHasNoConsentAndSendsNothing() = runTest(dispatcher) {
        val r = rig()
        val s = r.vm.uiState.value
        assertTrue(s.loaded)
        assertFalse(s.hasConsent)
        assertFalse(s.enabled)
        assertTrue(r.controller.events.isEmpty())
    }

    /** T-5.3 (AC-S6-5.1): onay yokken anahtarı açmak reddedilir: olay yok, depo aynı. */
    @Test fun t5_3_enableWithoutConsentIsRefused() = runTest(dispatcher) {
        val r = rig()
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertTrue(r.controller.events.isEmpty())
        assertEquals(RelaySettings.DEFAULT, r.store.state.value)
        assertFalse(r.vm.uiState.value.enabled)
        assertFalse(r.vm.uiState.value.saveError)
    }

    /** T-5.4 (AC-S6-5.4, K15, K17): pil 19 → BATTERY_LOW(19), olay yok. */
    @Test fun t5_4_battery19BlocksEntry() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 19)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.BatteryLow(19), r.vm.uiState.value.entryBlocked)
        assertTrue(r.controller.events.isEmpty())
        assertFalse(r.store.state.value.enabled)
        assertFalse(r.vm.uiState.value.enabled)
    }

    /** T-5.4: pil okunamıyor → BATTERY_UNKNOWN, olay yok. */
    @Test fun t5_4_unknownBatteryBlocksEntry() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = null)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.BatteryUnknown, r.vm.uiState.value.entryBlocked)
        assertTrue(r.controller.events.isEmpty())
        assertFalse(r.store.state.value.enabled)
    }

    /** T-5.4: pil 20 → depoya yazılır, SONRA Enable (K15: %20 dahil). */
    @Test fun t5_4_battery20EnablesAfterStoreWrite() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 20)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertNull(r.vm.uiState.value.entryBlocked)
        assertEquals(listOf<RelayEvent>(RelayEvent.Enable), r.controller.events)
        assertTrue(r.store.state.value.enabled)
        // Yazma anında denetleyici henüz hiçbir olay almamıştı.
        assertEquals(listOf(0), r.store.eventsAtWrite)
        assertTrue(r.vm.uiState.value.enabled)
    }

    /** AC-S6-5.4 ek: aralık dışı pil (101) bilinmiyor sayılır. */
    @Test fun outOfRangeBatteryIsUnknown() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 101)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.BatteryUnknown, r.vm.uiState.value.entryBlocked)
        assertTrue(r.controller.events.isEmpty())
    }

    /** Engel, pil düzeldikten sonra başarılı açışta temizlenir; ekrandaki yüzde de tazelenir. */
    @Test fun entryBlockClearsOnSuccessfulEnable() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 19)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        r.battery.value = 55
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertNull(r.vm.uiState.value.entryBlocked)
        assertEquals(55, r.vm.uiState.value.batteryPct)
        assertEquals(listOf<RelayEvent>(RelayEvent.Enable), r.controller.events)
    }

    /** AC-S6-5.7: izin eksikken anahtar açılmaz; engel PERMISSIONS. */
    @Test fun missingPermissionBlocksEntry() = runTest(dispatcher) {
        val r = rig(settings = consented, facts = ready(34).without(ReadinessPermissions.BLUETOOTH_SCAN))
        assertEquals(listOf(ReadinessPermissions.BLUETOOTH_SCAN), r.vm.uiState.value.missingPermissions)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.Permissions, r.vm.uiState.value.entryBlocked)
        assertTrue(r.controller.events.isEmpty())
    }

    /** AC-S6-5.7: kalıcı ret bilgisi izin hâlâ eksikse tutulur, izin verilince düşer. */
    @Test fun permanentDenialIsKeptOnlyWhilePermissionMissing() = runTest(dispatcher) {
        val r = rig(settings = consented, facts = ready(34).without(ReadinessPermissions.BLUETOOTH_SCAN))
        val scan = setOf(ReadinessPermissions.BLUETOOTH_SCAN)
        // Kullanıcı daha önce bir kez reddetmişti (önce true), şimdi yine reddetti (sonra false): kalıcı.
        r.vm.onPermissionResult(scan, scan, rationaleBefore = scan, rationaleAfter = emptySet())
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.permissionsPermanentlyDenied)
        r.probe.facts = ready(34)
        r.vm.refresh()
        advanceUntilIdle()
        assertFalse(r.vm.uiState.value.permissionsPermanentlyDenied)
        assertTrue(r.vm.uiState.value.missingPermissions.isEmpty())
    }

    /**
     * İnceleme (Kerem, A8): ilk izin diyaloğu geri tuşuyla kapatılınca rationale önce de sonra da false gelir;
     * bu kalıcı ret DEĞİLDİR, "İzin ver" kalır. Aynı izin bu ekranda yeniden istenip yine false/false gelirse
     * sistem artık diyalog göstermiyordur: "Ayarları aç".
     */
    @Test fun backDismissOfFirstDialogIsNotPermanentDenial() = runTest(dispatcher) {
        val r = rig(settings = consented, facts = ready(34).without(ReadinessPermissions.BLUETOOTH_SCAN))
        val scan = setOf(ReadinessPermissions.BLUETOOTH_SCAN)
        r.vm.onPermissionResult(scan, scan, rationaleBefore = emptySet(), rationaleAfter = emptySet())
        advanceUntilIdle()
        assertFalse(r.vm.uiState.value.permissionsPermanentlyDenied)

        r.vm.onPermissionResult(scan, scan, rationaleBefore = emptySet(), rationaleAfter = emptySet())
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.permissionsPermanentlyDenied)
    }

    /** A8 olağan akış: ilk ret (sonra true) kalıcı değil; ikinci ret (önce true, sonra false) kalıcı. */
    @Test fun secondDenialBecomesPermanent() = runTest(dispatcher) {
        val r = rig(settings = consented, facts = ready(34).without(ReadinessPermissions.BLUETOOTH_SCAN))
        val scan = setOf(ReadinessPermissions.BLUETOOTH_SCAN)
        r.vm.onPermissionResult(scan, scan, rationaleBefore = emptySet(), rationaleAfter = scan)
        advanceUntilIdle()
        assertFalse(r.vm.uiState.value.permissionsPermanentlyDenied)
        r.vm.onPermissionResult(scan, scan, rationaleBefore = scan, rationaleAfter = emptySet())
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.permissionsPermanentlyDenied)
    }

    /** FR-RL-01: Bluetooth kapalıyken giriş yok. */
    @Test fun bluetoothOffBlocksEntry() = runTest(dispatcher) {
        val r = rig(settings = consented, facts = ready().radio(RadioState.OFF))
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.BluetoothOff, r.vm.uiState.value.entryBlocked)
        assertTrue(r.controller.events.isEmpty())
    }

    /** Anahtarı kapatmak: önce yazılır, sonra Disable; engel temizlenir. */
    @Test fun disableWritesThenSendsDisable() = runTest(dispatcher) {
        val r = rig(settings = consented.copy(enabled = true), relayState = RelayState.Active(0, 0, 0))
        r.vm.setEnabled(false)
        advanceUntilIdle()
        assertFalse(r.store.state.value.enabled)
        assertEquals(listOf<RelayEvent>(RelayEvent.Disable), r.controller.events)
        assertEquals(listOf(0), r.store.eventsAtWrite)
        assertEquals(RelayState.Off, r.vm.uiState.value.relayState)
    }

    /**
     * T-5.5 (AC-S6-5.5, FlakyConsentStore): açık ve Active iken geri çekme. İlk yazma IOException atar: aktarım
     * yine durur (ConsentWithdrawn gider, kapatma yönü), hata görünür, onay depoda kalır. Yeniden denemede depo ÖNCE
     * temizlenir (onay null, kapalı), SONRA ConsentWithdrawn; ekran onay sayfasına döner.
     */
    @Test fun t5_5_withdrawWritesFirstThenNotifies() = runTest(dispatcher) {
        val r = rig(settings = consented.copy(enabled = true), relayState = RelayState.Active(3, 0, 0))
        assertTrue(r.vm.uiState.value.enabled)
        r.store.failNext = 1

        r.vm.withdrawConsent()
        advanceUntilIdle()
        assertEquals(listOf<RelayEvent>(RelayEvent.ConsentWithdrawn), r.controller.events)
        assertTrue(r.vm.uiState.value.saveError)
        assertTrue(r.vm.uiState.value.hasConsent)

        r.vm.withdrawConsent()
        advanceUntilIdle()
        val stored = r.store.state.value
        assertNull(stored.consentVersion)
        assertNull(stored.consentAtMs)
        assertFalse(stored.enabled)
        assertEquals(listOf(1), r.store.eventsAtWrite) // yazma, ikinci bildirimden önce
        assertEquals(listOf<RelayEvent>(RelayEvent.ConsentWithdrawn, RelayEvent.ConsentWithdrawn), r.controller.events)
        val ui = r.vm.uiState.value
        assertFalse(ui.saveError)
        assertFalse(ui.hasConsent)
        assertFalse(ui.enabled)
        assertEquals(RelayState.Off, ui.relayState)
    }

    /**
     * T-5.6 (AC-S6-5.9, açma yönü): acceptConsent ve setEnabled(true) yazmaları başarısız → hiçbir olay yok,
     * saveError açık, önceki durum korunur. Sonraki başarılı yazma hatayı temizler. Kapatma yönü (setEnabled(false),
     * withdrawConsent) bilerek farklıdır: disableWriteFailureStillStopsTheRelay, t5_5_withdrawWritesFirstThenNotifies.
     */
    @Test fun t5_6_writeFailureSendsNoEventAndKeepsState() = runTest(dispatcher) {
        val r = rig()
        r.store.failNext = 1
        r.vm.acceptConsent()
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.saveError)
        assertFalse(r.vm.uiState.value.hasConsent)
        assertTrue(r.controller.events.isEmpty())

        // Başarılı onay yazması hatayı temizler.
        r.vm.acceptConsent()
        advanceUntilIdle()
        assertFalse(r.vm.uiState.value.saveError)
        assertTrue(r.vm.uiState.value.hasConsent)
        assertEquals(42L, r.store.state.value.consentAtMs)

        r.store.failNext = 1
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.saveError)
        assertFalse(r.vm.uiState.value.enabled)
        assertTrue(r.controller.events.isEmpty())

        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertFalse(r.vm.uiState.value.saveError)
        assertEquals(listOf<RelayEvent>(RelayEvent.Enable), r.controller.events)
    }

    /**
     * Ekip kararı (OSP-103 incelemesi): kapatma yazması başarısız olsa da Disable gider; gerçek denetleyici aktarımı
     * durdurur. Hata gösterilir; depoda anahtar açık kaldığı için yeniden deneme mümkündür.
     */
    @Test fun disableWriteFailureStillStopsTheRelay() = runTest(dispatcher) {
        val r = rig(settings = consented.copy(enabled = true), relayState = RelayState.Active(0, 0, 0))
        r.store.failNext = 1
        r.vm.setEnabled(false)
        advanceUntilIdle()
        assertEquals(listOf<RelayEvent>(RelayEvent.Disable), r.controller.events)
        assertTrue(r.vm.uiState.value.saveError)
        assertTrue("depo değişmedi", r.store.state.value.enabled)

        r.vm.setEnabled(false)
        advanceUntilIdle()
        assertFalse(r.store.state.value.enabled)
        assertFalse(r.vm.uiState.value.saveError)
        assertEquals(listOf<RelayEvent>(RelayEvent.Disable, RelayEvent.Disable), r.controller.events)
    }

    /** Onay sayfasında anahtar yok: onay kabulü tek başına Enable göndermez (T-5.9: anahtar kapalı başlar). */
    @Test fun acceptConsentAloneDoesNotEnable() = runTest(dispatcher) {
        val r = rig()
        r.vm.acceptConsent()
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.hasConsent)
        assertFalse(r.vm.uiState.value.enabled)
        assertTrue(r.controller.events.isEmpty())
    }

    /** Eski sürümle verilmiş onay ve açık bayrak: yeniden onay anahtarı KAPALI başlatır, Enable gitmez (açık rıza). */
    @Test fun reconsentStartsWithSwitchOff() = runTest(dispatcher) {
        val r = rig(settings = RelaySettings(consentVersion = 0, consentAtMs = 1L, enabled = true))
        assertFalse(r.vm.uiState.value.enabled)
        r.vm.acceptConsent()
        advanceUntilIdle()
        assertTrue(r.vm.uiState.value.hasConsent)
        assertFalse(r.vm.uiState.value.enabled)
        assertFalse(r.store.state.value.enabled)
        assertTrue(r.controller.events.isEmpty())
    }

    /** Gösterilen giriş engeli taze bilgiyle güncellenir: pil yükselince kaybolur, değişince yüzde güncellenir. */
    @Test fun entryBlockIsRecomputedOnRefresh() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 19)
        r.vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(EntryBlock.BatteryLow(19), r.vm.uiState.value.entryBlocked)

        r.battery.value = 17
        r.vm.refresh()
        advanceUntilIdle()
        assertEquals(EntryBlock.BatteryLow(17), r.vm.uiState.value.entryBlocked)

        r.battery.value = 40
        r.vm.refresh()
        advanceUntilIdle()
        assertNull(r.vm.uiState.value.entryBlocked)
        // Yenileme anahtarı kendiliğinden açmaz.
        assertTrue(r.controller.events.isEmpty())
    }

    /** Engel yokken yenileme engel üretmez (mesaj yalnızca kullanıcı açmayı denediğinde çıkar). */
    @Test fun refreshDoesNotInventAnEntryBlock() = runTest(dispatcher) {
        val r = rig(settings = consented, batteryPct = 5)
        r.vm.refresh()
        advanceUntilIdle()
        assertNull(r.vm.uiState.value.entryBlocked)
    }

    /**
     * Açılıştaki okuma hatası tercih akışını bitirse (DataStore `.catch` → DEFAULT yayıp biter) bile başarılı yazma
     * ekrana yansır: ViewModel yazmadan sonra depoyu yeniden okur.
     */
    @Test fun successfulWriteIsShownEvenAfterTheSettingsFlowCompleted() = runTest(dispatcher) {
        val backing = FakeConsentStore()
        var firstCollect = true
        val store = object : RelayConsentStore by backing {
            override val settings: Flow<RelaySettings> = kotlinx.coroutines.flow.flow {
                if (firstCollect) {
                    firstCollect = false
                    emit(RelaySettings.DEFAULT) // okuma hatası sonrası varsayılan; akış biter
                } else {
                    emit(backing.state.value)
                }
            }
        }
        val controller = FakeRelayController()
        val vm = RelaySettingsViewModel(controller, store, { 80 }, FakeProbe(ready()), nowMs = { 7L })
        advanceUntilIdle()
        assertFalse(vm.uiState.value.hasConsent)

        vm.acceptConsent()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasConsent)
        assertFalse(vm.uiState.value.saveError)
    }

    /** T-5.8 (AC-S6-5.5): eski sürüm (0) onay geçersiz: onay sayfası yeniden gösterilir. */
    @Test fun t5_8_olderConsentVersionRequiresReconsent() = runTest(dispatcher) {
        assertFalse(RelaySettings(consentVersion = 0, consentAtMs = 1L).hasConsent)
        val r = rig(settings = RelaySettings(consentVersion = 0, consentAtMs = 1L, enabled = false))
        assertFalse(r.vm.uiState.value.hasConsent)
        assertFalse(r.vm.uiState.value.enabled)
    }

    /** Denetleyici durumu ekrana aynen yansır (AC-S6-5.6 için ViewModel tarafı). */
    @Test fun relayStateIsMirrored() = runTest(dispatcher) {
        val r = rig(settings = consented)
        r.controller.setState(RelayState.Active(7, 0, 0))
        advanceUntilIdle()
        assertEquals(RelayState.Active(7, 0, 0), r.vm.uiState.value.relayState)
    }

    /**
     * İnceleme (Kerem, madde 1): onay geri çekilip ekran hemen kapatılırsa (viewModelScope iptal) yazma diske
     * işlenmiş olur; ConsentWithdrawn yine de denetleyiciye gitmelidir (yazma + bildirim birlikte, NonCancellable).
     */
    @Test fun withdrawStillNotifiesWhenScreenClosesMidWrite() = runTest(dispatcher) {
        val r = rig(settings = consented.copy(enabled = true))
        val gate = CompletableDeferred<Unit>()
        r.store.gateAfterWrite = gate
        r.vm.withdrawConsent()
        advanceUntilIdle()
        assertFalse(r.store.state.value.hasConsent) // diske işlendi, dönüş bekleniyor
        r.vm.viewModelScope.cancel() // ekran kapandı (onCleared)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<RelayEvent>(RelayEvent.ConsentWithdrawn), r.controller.events)
    }

    /** Aynı koruma kapatmada: Disable kaybolmaz. */
    @Test fun disableStillNotifiesWhenScreenClosesMidWrite() = runTest(dispatcher) {
        val r = rig(settings = consented.copy(enabled = true))
        val gate = CompletableDeferred<Unit>()
        r.store.gateAfterWrite = gate
        r.vm.setEnabled(false)
        advanceUntilIdle()
        r.vm.viewModelScope.cancel()
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(r.store.state.value.enabled)
        assertEquals(listOf<RelayEvent>(RelayEvent.Disable), r.controller.events)
    }
}
