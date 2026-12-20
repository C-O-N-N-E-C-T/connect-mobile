package com.connect.mobile.relay

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.mode.AppMode
import com.connect.mobile.relay.SuspendReason.ADVERTISER_ERROR
import com.connect.mobile.relay.SuspendReason.BATTERY_LOW
import com.connect.mobile.relay.SuspendReason.BATTERY_UNKNOWN
import com.connect.mobile.relay.SuspendReason.BLUETOOTH_OFF
import com.connect.mobile.relay.SuspendReason.OWN_SOS
import com.connect.mobile.relay.SuspendReason.PERMISSION_MISSING
import com.connect.mobile.relay.SuspendReason.SCANNER_ERROR
import com.connect.mobile.sos.FakeSosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.broadcast.BleFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** OSP-103 (S6-4): T-4.1–T-4.13, T-4.18 ve tasarım §9.1'in ek durumları; sanal zamanda. */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultRelayControllerTest {

    /** Servis + motor yerine: start motoru hemen çalıştırır (istenirse reddeder ya da hiç çalıştırmaz). */
    private class FakeLauncher(private val order: MutableList<String>) : RelayServiceLauncher {
        val run = MutableStateFlow<ActiveRun?>(null)
        var accept = true
        var engineRuns = true
        var starts = 0
        var stops = 0
        var stopTakesMs = 0L
        var adopted = 0
        private var ids = 0
        override fun start(): Boolean {
            starts++
            if (!accept) return false
            order += "relay start"
            if (engineRuns) engineUp()
            return true
        }

        override fun adoptRestartedService() {
            adopted++
        }

        fun engineUp() {
            run.value = ActiveRun(++ids, RelayConfig.DEFAULT)
        }

        override suspend fun stop() {
            stops++
            delay(stopTakesMs)
            run.value = null
            order += "relay stop"
        }
    }

    private class LogLines : RelayLog by RelayLog.NONE {
        val lines = mutableListOf<String>()
        override fun relayOn(bat: Int?, cfg: RelayConfig) { lines += "relay_on $bat" }
        override fun relayOff(why: RelayOffWhy) { lines += "relay_off ${why.key}" }
        override fun suspended(why: RelaySuspendWhy, bat: Int?) { lines += "suspend ${why.key} $bat" }
        override fun resumed(bat: Int?) { lines += "resume $bat" }
        override fun dup(sid: Long, seq: Int, seg: Int, n: Int, hops: List<Int>) { lines += "dup n=$n" }
    }

    private inner class Rig(
        val scope: TestScope,
        consent: Boolean = true,
        enabled: Boolean = false,
        battery: Int? = 50,
        setup: Rig.() -> Unit = {},
    ) {
        val order = mutableListOf<String>()
        val store = FakeConsentStore(consent, enabled)
        val env = FakeEnvironment().apply { this.battery = { battery } }
        val launcher = FakeLauncher(order)
        val log = LogLines()
        val sos = FakeSosController(
            scope.backgroundScope,
            object : MonotonicClock {
                override fun elapsedRealtimeMillis() = scope.testScheduler.currentTime
                override fun bootCount() = 1
            },
            { 1_000L },
        )
        val controller: DefaultRelayController

        init {
            setup()
            controller = DefaultRelayController(scope.backgroundScope, store, env, sos.state, launcher, launcher.run, log)
            scope.runCurrent()
        }

        val state get() = controller.state.value

        fun send(vararg events: RelayEvent) {
            events.forEach(controller::send)
            scope.runCurrent()
        }

        fun sos(state: SosState) {
            sos.forceState(state)
            scope.runCurrent()
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        /** Çalışan motordan ölümcül hata. */
        fun fatal(scanner: Boolean = false, runId: Int = checkNotNull(launcher.run.value).id) {
            val event = if (scanner) {
                RelayEngineEvent.ScannerFailed(2, fatal = true)
            } else {
                RelayEngineEvent.AdvertiserFailed(BleFailure.Watchdog, fatal = true, key = RelayKey(1, 1, 0), attempt = 3)
            }
            controller.onEngineEvent(runId, event)
            scope.runCurrent()
        }

        fun enableActive() = apply {
            send(RelayEvent.Enable)
            assertActive()
        }

        fun assertActive() = assertTrue("$state", state is RelayState.Active)
        fun assertSuspended(reason: SuspendReason, pct: Int? = 50) = assertEquals(RelayState.Suspended(reason, pct), state)
    }

    private val active = SosState.SosActive(sessionId = 5L, seq = 0, startedAtEpochMs = 1L)
    private val countdown = SosState.Countdown(TriggerSource.SHAKE, 1_000_000L)

    // --- onay ve giriş ---

    @Test fun t4_1_withoutConsentNothingStarts() = runTest {
        val rig = Rig(this, consent = false, battery = 100)
        rig.send(RelayEvent.Enable, RelayEvent.Battery(100), RelayEvent.Bluetooth(true), RelayEvent.Sos(SosState.Off))
        assertEquals(RelayState.Off, rig.state)
        assertEquals(0, rig.launcher.starts)
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test fun t4_2_randomEventsWithoutConsentNeverStart() = runTest {
        val random = Random(11)
        val rig = Rig(this, consent = false, enabled = true) // bozuk depo: anahtar açık ama onay yok
        repeat(1_000) {
            repeat(random.nextInt(1, 12)) {
                val event = when (random.nextInt(8)) {
                    0 -> RelayEvent.Enable
                    1 -> RelayEvent.Disable
                    2 -> RelayEvent.ConsentWithdrawn
                    3 -> RelayEvent.Battery(if (random.nextInt(5) == 0) null else random.nextInt(0, 101))
                    4 -> RelayEvent.Bluetooth(random.nextBoolean())
                    5 -> RelayEvent.Permissions(random.nextBoolean())
                    6 -> RelayEvent.Sos(listOf(SosState.Off, SosState.Standby, countdown, active).random(random))
                    else -> RelayEvent.ModeChanged(AppMode.entries.random(random))
                }
                rig.controller.send(event)
            }
            if (random.nextInt(10) == 0) rig.controller.onAppForeground()
            rig.advance(random.nextLong(0, 70_000))
        }
        assertEquals(0, rig.launcher.starts)
        assertEquals(RelayState.Off, rig.state)
    }

    /** Rastgele olaylar, onay arada verilip geri çekilirken: başlatma yalnızca geçerli onay ve açık anahtarla. */
    @Test fun randomEventsStartOnlyWithConsentAndGoodConditions() = runTest {
        val random = Random(11)
        val rig = Rig(this)
        var violations = 0
        var seenStarts = 0
        repeat(3_000) {
            when (random.nextInt(10)) {
                0, 1 -> { rig.store.giveConsent(1L); rig.store.setEnabled(true); rig.send(RelayEvent.Enable) }
                2 -> { rig.store.withdrawConsent(); rig.send(RelayEvent.ConsentWithdrawn) }
                3 -> { val p = random.nextInt(0, 101); rig.env.battery = { p }; rig.send(RelayEvent.Battery(p)) }
                4 -> { rig.env.bluetooth = random.nextInt(4) != 0; rig.send(RelayEvent.Bluetooth(rig.env.bluetooth)) }
                5 -> { rig.env.permissions = random.nextInt(4) != 0; rig.send(RelayEvent.Permissions(rig.env.permissions)) }
                6 -> rig.sos(listOf(SosState.Off, SosState.Standby, countdown, active).random(random))
                7 -> rig.send(RelayEvent.ModeChanged(AppMode.entries.random(random)))
                8 -> if (rig.launcher.run.value != null) rig.fatal()
                else -> rig.advance(random.nextLong(0, 90_000))
            }
            val running = rig.launcher.run.value != null
            if (rig.launcher.starts > seenStarts) seenStarts = rig.launcher.starts
            val s = rig.store.state.value
            val busy = rig.sos.state.value.let { it is SosState.Countdown || it is SosState.SosActive }
            val bad = !s.hasConsent || !s.enabled || busy || !rig.env.bluetooth || !rig.env.permissions ||
                (rig.env.battery() ?: 0) < 15
            if (running && bad) violations++
            assertEquals("motor ile durum uyuşmuyor", running, rig.state is RelayState.Active)
        }
        assertEquals(0, violations)
        assertTrue("senaryo hiç başlatmadı", seenStarts > 50)
    }

    @Test fun t4_3_entryNeedsTwentyPercent() = runTest {
        for ((battery, expected) in listOf(19 to BATTERY_LOW, 20 to null, 21 to null, null to BATTERY_UNKNOWN)) {
            val rig = Rig(this, battery = battery)
            rig.send(RelayEvent.Enable)
            if (expected == null) {
                rig.assertActive()
                assertEquals(listOf("relay_on $battery"), rig.log.lines)
            } else {
                rig.assertSuspended(expected, battery)
                assertEquals(0, rig.launcher.starts)
                assertEquals(listOf("suspend ${if (battery == null) "battery_unknown" else "battery_low"} $battery"), rig.log.lines)
            }
        }
    }

    @Test fun enableWithAnotherBlockerDoesNotStartAndLogsNothing() = runTest {
        val bt = Rig(this) { env.bluetooth = false }
        bt.send(RelayEvent.Enable)
        bt.assertSuspended(BLUETOOTH_OFF)
        val perm = Rig(this) { env.permissions = false }
        perm.send(RelayEvent.Enable)
        perm.assertSuspended(PERMISSION_MISSING)
        val sos = Rig(this) { sos.forceState(active) }
        sos.send(RelayEvent.Enable)
        sos.assertSuspended(OWN_SOS)
        listOf(bt, perm, sos).forEach {
            assertEquals(0, it.launcher.starts)
            assertEquals(emptyList<String>(), it.log.lines)
        }
    }

    // --- pil ---

    @Test fun t4_4_hysteresisSequence() = runTest {
        val rig = Rig(this, battery = 21).enableActive()
        val states = listOf(20, 16, 15, 14, 16, 19, 20).map { pct ->
            rig.send(RelayEvent.Battery(pct))
            if (pct == 14) assertEquals(1, rig.launcher.stops)
            rig.state
        }
        val on = RelayState.Active(0, 0, 0)
        fun low(p: Int) = RelayState.Suspended(BATTERY_LOW, p)
        assertEquals(listOf(on, on, on, low(14), low(16), low(19), on), states)
        assertEquals(1, rig.launcher.stops)
        assertEquals(2, rig.launcher.starts)
        assertEquals(listOf("relay_on 21", "suspend battery_low 14", "resume 20"), rig.log.lines)
    }

    @Test fun t4_5_pollAndBatteryBroadcast() = runTest {
        val polled = Rig(this, battery = 100).enableActive()
        polled.env.battery = { 14 }
        polled.advance(59_999)
        polled.assertActive()
        polled.advance(1)
        polled.assertSuspended(BATTERY_LOW, 14)

        val broadcast = Rig(this, battery = 100).enableActive()
        broadcast.advance(5_000)
        broadcast.env.batteryChanged(14)
        runCurrent()
        broadcast.assertSuspended(BATTERY_LOW, 14)
    }

    @Test fun t4_6_unknownBatterySuspends() = runTest {
        val rig = Rig(this).enableActive()
        rig.send(RelayEvent.Battery(null))
        rig.assertSuspended(BATTERY_UNKNOWN, null)
        rig.send(RelayEvent.Battery(20))
        rig.assertActive()
    }

    // --- kendi SOS'u (K4) ---

    @Test fun t4_7_relayStopsBeforeTheVictimBroadcastStarts() = runTest {
        val rig = Rig(this) { launcher.stopTakesMs = 1_500 }.enableActive()
        rig.sos.send(SosEvent.StartStandby)
        rig.sos.send(SosEvent.Trigger(TriggerSource.SHAKE))
        rig.advance(1_500)
        rig.assertSuspended(OWN_SOS)
        // Yayıncı, geri sayım bitince kapıdan geçip başlar.
        rig.sos.send(SosEvent.NeedHelp)
        backgroundScope.launch {
            rig.controller.yieldToOwnSos()
            rig.order += "victim start"
        }
        runCurrent()
        assertEquals(listOf("relay start", "relay stop", "victim start"), rig.order)
        assertEquals(listOf("relay_on 50", "relay_off sos"), rig.log.lines)
    }

    /** Kapı komutu, durum akışının toplanmasından ÖNCE kuyruğa girer (üretimde iki ayrı iş parçacığı). */
    @Test fun gateStopsTheRelayEvenBeforeTheSosStateIsCollected() = runTest {
        val rig = Rig(this) { launcher.stopTakesMs = 1_500 }.enableActive()
        rig.sos.send(SosEvent.ManualSos)
        launch(start = CoroutineStart.UNDISPATCHED) {
            rig.controller.yieldToOwnSos()
            rig.order += "victim start"
        }
        rig.advance(1_500)
        assertEquals(listOf("relay start", "relay stop", "victim start"), rig.order)
    }

    /** Depo okuması kapının 3 sn'sinden uzun sürer: SOS yayına çıkmıştır, aktarım artık başlamamalı. */
    @Test fun slowStoreReadCannotStartTheRelayDuringSos() = runTest {
        val rig = Rig(this).enableActive()
        rig.sos(active)
        rig.launcher.accept = false
        rig.sos(SosState.Off) // reddedilen başlatma
        rig.launcher.accept = true
        val starts = rig.launcher.starts
        rig.store.readTakesMs = 4_000
        rig.controller.onAppForeground()
        rig.advance(1_000)
        rig.sos.send(SosEvent.ManualSos)
        rig.advance(10_000)
        assertEquals(starts, rig.launcher.starts)
        rig.assertSuspended(OWN_SOS)
        rig.sos(SosState.Off)
        rig.advance(4_000)
        rig.assertActive()
    }

    /** Geri sayımsız manuel SOS: yayıncı, aktarıcı gerçekten durana kadar kapıda bekler. */
    @Test fun manualSosWaitsAtTheGateUntilTheRelayIsOff() = runTest {
        val rig = Rig(this) { launcher.stopTakesMs = 1_500 }.enableActive()
        val t0 = currentTime
        var victimAt = -1L
        rig.sos.send(SosEvent.ManualSos)
        launch {
            rig.controller.yieldToOwnSos()
            victimAt = currentTime - t0
            rig.order += "victim start"
        }
        rig.advance(1_499)
        assertEquals(-1L, victimAt)
        rig.advance(1)
        assertEquals(1_500L, victimAt)
        assertEquals(listOf("relay start", "relay stop", "victim start"), rig.order)
        rig.assertSuspended(OWN_SOS)
    }

    @Test fun gateReturnsAtOnceWhenTheRelayIsNotRunning() = runTest {
        val rig = Rig(this, consent = false)
        rig.sos.send(SosEvent.ManualSos)
        rig.controller.yieldToOwnSos()
        assertEquals(0L, currentTime)
        assertEquals(0, rig.launcher.stops)
    }

    @Test fun staleSosEventCannotRestartTheRelayDuringSos() = runTest {
        val rig = Rig(this).enableActive()
        rig.sos(active)
        rig.send(RelayEvent.Sos(SosState.Off)) // gecikmiş olay; gerçek durum hâlâ SosActive
        rig.assertSuspended(OWN_SOS)
        assertEquals(1, rig.launcher.starts)
    }

    @Test fun t4_8_resumesAfterSosEnds() = runTest {
        val rig = Rig(this).enableActive()
        rig.sos(countdown)
        rig.assertSuspended(OWN_SOS)
        rig.sos(active)
        rig.assertSuspended(OWN_SOS)
        assertEquals(1, rig.launcher.starts)
        rig.sos(SosState.Off)
        rig.assertActive()
        assertEquals(2, rig.launcher.starts)
        assertEquals(listOf("relay_on 50", "relay_off sos", "resume 50"), rig.log.lines)
    }

    @Test fun t4_9_consentWithdrawnDuringSos() = runTest {
        val withEvent = Rig(this).enableActive()
        withEvent.sos(active)
        withEvent.store.withdrawConsent()
        withEvent.send(RelayEvent.ConsentWithdrawn)
        withEvent.sos(SosState.Off)
        assertEquals(RelayState.Off, withEvent.state)
        assertEquals(1, withEvent.launcher.starts)

        // Olay hiç gelmese de depo başlatmadan önce okunur.
        val storeOnly = Rig(this).enableActive()
        storeOnly.sos(active)
        storeOnly.store.withdrawConsent()
        storeOnly.sos(SosState.Off)
        assertEquals(RelayState.Off, storeOnly.state)
        assertEquals(1, storeOnly.launcher.starts)
    }

    @Test fun t4_10_entryRuleAppliesAfterSos() = runTest {
        val rig = Rig(this).enableActive()
        rig.sos(active)
        rig.send(RelayEvent.Battery(17))
        rig.assertSuspended(OWN_SOS, 17)
        rig.sos(SosState.Standby)
        rig.assertSuspended(BATTERY_LOW, 17)
        assertEquals(1, rig.launcher.starts)
        rig.send(RelayEvent.Battery(20))
        rig.assertActive()
    }

    // --- Bluetooth, izin, mod, kapatma ---

    @Test fun t4_11_everyStopReason() = runTest {
        data class Case(val event: RelayEvent, val expected: RelayState, val enabledAfter: Boolean, val line: String)
        listOf(
            Case(RelayEvent.Bluetooth(false), RelayState.Suspended(BLUETOOTH_OFF, 50), true, "suspend bt_off 50"),
            Case(RelayEvent.Permissions(false), RelayState.Suspended(PERMISSION_MISSING, 50), true, "suspend permission 50"),
            Case(RelayEvent.ModeChanged(AppMode.RESCUER), RelayState.Off, true, "relay_off mode_change"),
            Case(RelayEvent.Disable, RelayState.Off, false, "relay_off user"),
            Case(RelayEvent.ConsentWithdrawn, RelayState.Off, false, "relay_off consent_withdrawn"),
        ).forEach { case ->
            val rig = Rig(this).enableActive()
            rig.send(case.event)
            assertEquals(case.expected, rig.state)
            assertEquals("${case.event}", 1, rig.launcher.stops)
            assertEquals("${case.event}", case.enabledAfter, rig.store.state.value.enabled)
            assertEquals(listOf("relay_on 50", case.line), rig.log.lines)
        }
    }

    @Test fun t4_12_bluetoothBackOn() = runTest {
        val rig = Rig(this, battery = 22).enableActive()
        rig.env.bluetoothChanged(false)
        runCurrent()
        rig.assertSuspended(BLUETOOTH_OFF, 22)
        rig.env.bluetoothChanged(true)
        runCurrent()
        rig.assertActive()
    }

    @Test fun rescuerModeKeepsTheSwitchAndVictimModeReevaluates() = runTest {
        val rig = Rig(this).enableActive()
        rig.send(RelayEvent.ModeChanged(AppMode.RESCUER))
        assertEquals("kurtarıcı modunda alıcı kalmamalı", 0, rig.env.observers)
        rig.send(RelayEvent.Battery(90), RelayEvent.Enable)
        rig.controller.onAppForeground()
        rig.advance(120_000)
        assertEquals(RelayState.Off, rig.state)
        assertEquals(1, rig.launcher.starts)
        rig.send(RelayEvent.ModeChanged(AppMode.VICTIM))
        rig.assertActive()
        assertEquals(listOf("relay_on 50", "relay_off mode_change", "relay_on 50"), rig.log.lines)
    }

    @Test fun disableStopsWatching() = runTest {
        val rig = Rig(this).enableActive()
        assertEquals(1, rig.env.observers)
        rig.send(RelayEvent.Disable)
        assertEquals(0, rig.env.observers)
        rig.send(RelayEvent.Disable)
        assertEquals("ikinci kapatma satır yazmaz", 2, rig.log.lines.size)
    }

    /** Ekran depoya yazar, sonra olay gönderir; denetleyici iki olayı da geç işler. */
    @Test fun fastOffOnEndsEnabled() = runTest {
        val rig = Rig(this).enableActive()
        rig.store.setEnabled(false)
        rig.controller.send(RelayEvent.Disable)
        rig.store.setEnabled(true)
        rig.controller.send(RelayEvent.Enable)
        runCurrent()
        rig.assertActive()
        assertTrue(rig.store.state.value.enabled)
    }

    /** Aç-kapa-aç-kapa: son dokunuş Kapalı. Depo, yavaş durdurmayı beklemeden "kapalı" olur. */
    @Test fun lastOffIsStoredWithoutWaitingForTheStop() = runTest {
        val rig = Rig(this) { launcher.stopTakesMs = 2_000 }.enableActive()
        rig.send(RelayEvent.Disable)
        assertFalse("durdurma sürerken", rig.store.state.value.enabled)
        rig.controller.send(RelayEvent.Enable)
        rig.controller.send(RelayEvent.Disable)
        rig.advance(2_000)
        assertFalse("ikinci durdurma sürerken", rig.store.state.value.enabled)
        rig.advance(2_000)
        assertEquals(RelayState.Off, rig.state)
        assertFalse(rig.store.state.value.enabled)
    }

    @Test fun suspendingAStartThatNeverRanLogsNothing() = runTest {
        val rig = Rig(this) { launcher.engineRuns = false }
        rig.send(RelayEvent.Enable)
        rig.sos(active)
        rig.assertSuspended(OWN_SOS)
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    // --- motor hataları ---

    @Test fun t4_13_oneRetryAfterAFatalError() = runTest {
        val rig = Rig(this).enableActive()
        rig.fatal()
        rig.assertSuspended(ADVERTISER_ERROR)
        assertEquals(1, rig.launcher.stops)
        rig.advance(59_999)
        assertEquals(1, rig.launcher.starts)
        rig.advance(1)
        assertEquals(2, rig.launcher.starts)
        rig.assertActive()
        rig.fatal()
        rig.assertSuspended(ADVERTISER_ERROR)
        rig.advance(600_000)
        assertEquals(2, rig.launcher.starts)
        assertEquals(listOf("relay_on 50", "suspend adv_error 50", "resume 50", "suspend adv_error 50"), rig.log.lines)

        // Bluetooth kapat-aç hatayı siler.
        rig.env.bluetoothChanged(false)
        rig.env.bluetoothChanged(true)
        runCurrent()
        rig.assertActive()
    }

    @Test fun retryIsAvailableAgainAfterTenHealthyMinutes() = runTest {
        val rig = Rig(this).enableActive()
        rig.fatal(scanner = true)
        rig.assertSuspended(SCANNER_ERROR)
        rig.advance(60_000)
        rig.assertActive()
        rig.advance(DefaultRelayController.HEALTHY_MS)
        rig.fatal(scanner = true)
        rig.advance(60_000)
        rig.assertActive()
        assertEquals(3, rig.launcher.starts)
    }

    @Test fun secondFatalJustBeforeTenMinutesGetsNoRetry() = runTest {
        val rig = Rig(this).enableActive()
        rig.fatal()
        rig.advance(60_000)
        rig.assertActive()
        rig.advance(DefaultRelayController.HEALTHY_MS - 1)
        rig.fatal()
        rig.advance(600_000)
        rig.assertSuspended(ADVERTISER_ERROR)
        assertEquals(2, rig.launcher.starts)
    }

    @Test fun errorRetryWaitsForOtherConditions() = runTest {
        val rig = Rig(this).enableActive()
        rig.fatal()
        rig.sos(active)
        rig.assertSuspended(OWN_SOS)
        rig.advance(60_000)
        assertEquals(1, rig.launcher.starts)
        rig.sos(SosState.Off)
        rig.assertActive()
    }

    @Test fun fatalErrorWhileBluetoothIsOffShowsBluetooth() = runTest {
        val rig = Rig(this).enableActive()
        rig.env.bluetooth = false // yayın henüz gelmedi
        rig.fatal()
        rig.assertSuspended(BLUETOOTH_OFF)
        assertEquals("suspend bt_off 50", rig.log.lines.last())
        rig.env.bluetoothChanged(true)
        runCurrent()
        rig.assertActive()
    }

    @Test fun lateFatalFromAStoppedRunIsIgnored() = runTest {
        val rig = Rig(this).enableActive()
        val old = rig.launcher.run.value!!.id
        rig.sos(active)
        rig.sos(SosState.Off)
        rig.fatal(runId = old)
        rig.assertActive()
    }

    // --- başlatmanın reddi ve servis ---

    @Test fun refusedStartIsRetriedOnForeground() = runTest {
        val rig = Rig(this).enableActive()
        rig.sos(active)
        rig.launcher.accept = false
        rig.sos(SosState.Off)
        rig.assertSuspended(OWN_SOS)
        val tried = rig.launcher.starts
        rig.launcher.accept = true
        rig.controller.onAppForeground()
        runCurrent()
        assertEquals(tried + 1, rig.launcher.starts)
        rig.assertActive()
    }

    @Test fun serviceThatNeverRunsTheEngineTimesOut() = runTest {
        val rig = Rig(this) { launcher.engineRuns = false }
        rig.send(RelayEvent.Enable)
        assertEquals(RelayState.Starting, rig.state)
        rig.advance(DefaultRelayController.START_TIMEOUT_MS)
        assertEquals(RelayState.Off, rig.state)
        assertEquals(1, rig.launcher.stops)
        assertEquals(emptyList<String>(), rig.log.lines)
        rig.launcher.engineRuns = true
        rig.controller.onAppForeground()
        runCurrent()
        rig.assertActive()
    }

    @Test fun engineThatEndsByItselfIsLoggedAndRestarted() = runTest {
        val rig = Rig(this).enableActive()
        rig.launcher.run.value = null
        runCurrent()
        assertEquals(RelayState.Off, rig.state)
        rig.controller.onAppForeground()
        runCurrent()
        rig.assertActive()
        assertEquals(listOf("relay_on 50", "relay_off service_killed", "relay_on 50"), rig.log.lines)
    }

    // --- yeniden başlatma ---

    @Test fun t4_18_restartReevaluates() = runTest {
        val on = Rig(this, enabled = true)
        on.assertActive()
        assertEquals(1, on.launcher.starts)

        val noConsent = Rig(this, consent = false, enabled = true)
        assertEquals(RelayState.Off, noConsent.state)
        assertEquals(0, noConsent.launcher.starts)

        val switchedOff = Rig(this, enabled = false)
        assertEquals(RelayState.Off, switchedOff.state)
        assertEquals(0, switchedOff.launcher.starts)

        val duringSos = Rig(this, enabled = true) { sos.forceState(active) }
        duringSos.assertSuspended(OWN_SOS)
        assertEquals(0, duringSos.launcher.starts)

        val unreadable = Rig(this, enabled = true) { store.unreadable = true }
        assertEquals(RelayState.Off, unreadable.state)
        assertEquals(0, unreadable.launcher.starts)
    }

    @Test fun stickyRestartProceedsOnlyWhenEverythingIsOk() = runTest {
        val ok = Rig(this, enabled = true) { launcher.accept = false } // arka planda startForegroundService reddi
        assertEquals(RelayState.Off, ok.state)
        assertTrue(ok.controller.onServiceRestarted())
        assertEquals(1, ok.launcher.adopted)
        assertEquals(RelayState.Starting, ok.state)
        ok.launcher.engineUp() // servis ön plana geçip motoru bağladı
        runCurrent()
        ok.assertActive()
        assertEquals(listOf("relay_off service_killed", "relay_on 50"), ok.log.lines)

        val low = Rig(this, enabled = true, battery = 17)
        assertFalse(low.controller.onServiceRestarted())
        low.assertSuspended(BATTERY_LOW, 17)
        assertEquals(0, low.launcher.adopted)

        val duringSos = Rig(this, enabled = true) { sos.forceState(active) }
        assertFalse(duringSos.controller.onServiceRestarted())
        duringSos.assertSuspended(OWN_SOS)
        assertEquals(0, duringSos.launcher.adopted)

        val noConsent = Rig(this, consent = false, enabled = true)
        assertFalse(noConsent.controller.onServiceRestarted())
        assertEquals(0, noConsent.launcher.starts)
        assertEquals(emptyList<String>(), noConsent.log.lines)
    }

    // --- sayaçlar ve günlük sırası ---

    @Test fun countersReachTheStateAtMostOncePerSecond() = runTest {
        val rig = Rig(this).enableActive()
        val id = rig.launcher.run.value!!.id
        val key = RelayKey(1, 1, 0)
        rig.controller.onEngineEvent(id, RelayEngineEvent.CycleStarted(key, 1, 4))
        runCurrent()
        assertEquals(RelayState.Active(1, 0, 0), rig.state)
        repeat(3) { rig.controller.onEngineEvent(id, RelayEngineEvent.Duplicate(key, 0, 5, -60)) }
        runCurrent()
        assertEquals(RelayState.Active(1, 0, 0), rig.state)
        rig.advance(1_000)
        assertEquals(RelayState.Active(1, 3, 0), rig.state)

        rig.sos(active)
        rig.sos(SosState.Off)
        assertEquals("askıdan dönüşte sayaçlar sürer", RelayState.Active(1, 3, 0), rig.state)
        rig.send(RelayEvent.Disable, RelayEvent.Enable)
        assertEquals("yeni oturumda sıfırlanır", RelayState.Active(0, 0, 0), rig.state)
        assertEquals(
            "yinelemeler kapanış satırından önce yazılır",
            listOf("relay_on 50", "dup n=3", "relay_off sos", "resume 50", "relay_off user", "relay_on 50"),
            rig.log.lines,
        )
    }

    @Test fun gateCompletesEvenIfStopFails() = runTest {
        val order = mutableListOf<String>()
        val run = MutableStateFlow<ActiveRun?>(null)
        val failing = object : RelayServiceLauncher {
            override fun start(): Boolean {
                run.value = ActiveRun(1, RelayConfig.DEFAULT)
                return true
            }

            override fun adoptRestartedService() = Unit
            override suspend fun stop(): Unit = throw IllegalStateException("boom")
        }
        val sos = MutableStateFlow<SosState>(SosState.Off)
        val controller = DefaultRelayController(
            backgroundScope, FakeConsentStore(consent = true, enabled = true), FakeEnvironment(), sos, failing, run, RelayLog.NONE,
            debug = { order += it },
        )
        runCurrent()
        sos.value = active
        val passed = CompletableDeferred<Unit>()
        launch {
            controller.yieldToOwnSos()
            passed.complete(Unit)
        }
        runCurrent()
        assertTrue(passed.isCompleted)
        assertEquals(listOf("relay stop failed: IllegalStateException"), order)
    }
}
