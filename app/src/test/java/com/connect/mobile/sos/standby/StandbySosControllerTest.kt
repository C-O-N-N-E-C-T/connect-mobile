package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.SchedulerMonotonicClock
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.ReadinessItemId
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.readiness.ReadinessTestFacts
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-87 (#4): gerçek denetleyicinin zamanlama, kalıcılık sırası, WakeLock ve D8 davranışı (sanal zaman). */
@OptIn(ExperimentalCoroutinesApi::class)
class StandbySosControllerTest {
    private val d = SosDefaults.COUNTDOWN_DEFAULT_MS

    private fun TestScope.step(rig: Rig, e: SosEvent) {
        rig.controller.send(e)
        runCurrent()
    }

    private fun TestScope.countdownRig(countdownMs: Long = d): Rig {
        val rig = Rig(this, countdownMs = countdownMs)
        step(rig, SosEvent.StartStandby)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        return rig
    }

    @Test fun expiresExactlyAtDeadlineWithinOneTick() = runTest {
        val rig = countdownRig()
        val deadline = (rig.controller.state.value as SosState.Countdown).deadlineElapsedMs
        advanceTimeBy(d - 1)
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.Countdown)
        assertTrue(rig.clock.elapsedRealtimeMillis() < deadline)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.SosActive)
        assertEquals(deadline, rig.clock.elapsedRealtimeMillis())
    }

    @Test fun broadcastStartsAtTheSameVirtualInstantAsExpiry() = runTest {
        val rig = countdownRig()
        val triggeredAt = testScheduler.currentTime
        advanceTimeBy(d)
        runCurrent()
        assertEquals(listOf(triggeredAt + d), rig.broadcaster.startedAt)
        assertTrue(rig.logs.any { it.startsWith("AC01 expire=") })
        // Sıra: yaz → (yayınla) → uyarıyı kaldır → yayına başla (aynı aktör turu). OSP-88 R1 (a): WakeLock
        // bu turda bırakılmaz; yayıncının ilk sonucunu bekler.
        val tail = rig.calls.list.takeLast(3)
        assertEquals(listOf("write:SOS_ACTIVE:seq=0", "alert.cancel", "broadcast.start:seq=0"), tail)
        assertTrue(rig.wakeLock.held)
    }

    @Test fun countdownLengthIsReadFromSettingAtTrigger() = runTest {
        val rig = countdownRig(countdownMs = 30_000L)
        val c = rig.controller.state.value as SosState.Countdown
        assertEquals(rig.clock.elapsedRealtimeMillis() + 30_000L, c.deadlineElapsedMs)
    }

    @Test fun wakeLockHeldOnlyDuringCountdownWithRemainingPlus15s() = runTest {
        val rig = countdownRig()
        assertEquals(listOf(d + 15_000L), rig.wakeLock.timeouts)
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.ImOk)
        assertFalse(rig.wakeLock.held)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.StopStandby)
        assertFalse(rig.wakeLock.held)
        step(rig, SosEvent.StartStandby)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        step(rig, SosEvent.ManualSos)
        assertFalse(rig.wakeLock.held)
        step(rig, SosEvent.StopSos)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        advanceTimeBy(d)
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.SosActive)
        // R1 (a): süre dolunca kilit ilk yayın sonucuna kadar kalır, sonra SosActive boyunca kilit yok (D18).
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.AdvertisingStarted)
        assertFalse(rig.wakeLock.held)
        assertEquals(4, rig.wakeLock.timeouts.size)
    }

    // ---- OSP-88 review R1 (a): süre dolunca WakeLock yayın sonucuna kadar ---------------------------------

    private fun TestScope.expiredRig(): Rig {
        val rig = countdownRig()
        advanceTimeBy(d)
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.SosActive)
        assertTrue(rig.wakeLock.held)
        return rig
    }

    @Test fun expiryKeepsWakeLockUntilAdvertisingStarted() = runTest {
        val rig = expiredRig()
        rig.calls.clear()
        // Başka olaylar (kalp atışı, profil) kilidi bırakmaz; daha uzun kilit de alınmaz.
        step(rig, SosEvent.Heartbeat)
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.AdvertisingStarted)
        assertFalse(rig.wakeLock.held)
        assertEquals(1, rig.calls.list.count { it == "wake.release" })
        assertEquals(listOf(d + 15_000L), rig.wakeLock.timeouts)
        assertTrue(rig.logs.contains("sos countdown wake lock released: broadcast result"))
        // Sonraki sonuçlar yeniden bırakmaya çalışmaz.
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(1, rig.calls.list.count { it == "wake.release" })
    }

    @Test fun expiryKeepsWakeLockUntilAdvertisingFailed() = runTest {
        val rig = expiredRig()
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertFalse(rig.wakeLock.held)
    }

    @Test fun needHelpAlsoKeepsWakeLockUntilBroadcastResult() = runTest {
        val rig = countdownRig()
        step(rig, SosEvent.NeedHelp)
        assertTrue(rig.controller.state.value is SosState.SosActive)
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.AdvertisingStarted)
        assertFalse(rig.wakeLock.held)
    }

    @Test fun stopSosBeforeBroadcastResultReleasesWakeLock() = runTest {
        val rig = expiredRig()
        step(rig, SosEvent.StopSos)
        assertEquals(SosState.Standby, rig.controller.state.value)
        assertFalse(rig.wakeLock.held)
        assertTrue(rig.logs.contains("sos countdown wake lock released: left SosActive"))
    }

    @Test fun manualSosFromCountdownStillReleasesAtOnce() = runTest {
        val rig = countdownRig()
        step(rig, SosEvent.ManualSos)
        assertTrue(rig.controller.state.value is SosState.SosActive)
        assertFalse(rig.wakeLock.held)
    }

    @Test fun newCountdownAfterStopArmsFreshLock() = runTest {
        val rig = expiredRig()
        step(rig, SosEvent.StopSos)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        assertTrue(rig.wakeLock.held)
        step(rig, SosEvent.ImOk)
        assertFalse(rig.wakeLock.held)
    }

    @Test fun restoredCountdownWakeLockCoversRemainingTime() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        val deadline = clock.elapsedRealtimeMillis() + 20_000L
        val rig = Rig(this, record = Records.countdown(SosState.Countdown(TriggerSource.SHAKE, deadline)))
        assertEquals(SosState.Countdown(TriggerSource.SHAKE, deadline), rig.controller.state.value)
        runCurrent()
        assertEquals(listOf(35_000L), rig.wakeLock.timeouts)
        assertTrue(rig.alert.showing)
        assertTrue("host.ensure" in rig.calls.list)
        advanceTimeBy(20_000L)
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.SosActive)
    }

    @Test fun repeatedTriggerIsLoggedAndArmsNoSecondTimer() = runTest {
        val rig = countdownRig()
        step(rig, SosEvent.Trigger(TriggerSource.NOTIFICATION))
        assertEquals(1, rig.wakeLock.timeouts.size)
        assertTrue(rig.logs.contains("sos ignored Trigger(NOTIFICATION) in Countdown"))
        advanceTimeBy(d)
        runCurrent()
        assertEquals(1, rig.broadcaster.startedAt.size)
    }

    @Test fun persistsBeforePublishing() = runTest {
        val rig = countdownRig()
        step(rig, SosEvent.NeedHelp)
        step(rig, SosEvent.ProfileChanged)
        // Her yazma anında yayınlanmış değer hâlâ eski durumdur (D3).
        val kinds = rig.store.publishedBeforeWrite.map { it?.kind() }
        assertEquals(listOf("Off", "Standby", "Countdown", "SosActive"), kinds)
        assertEquals(listOf("STANDBY", "COUNTDOWN", "SOS_ACTIVE", "SOS_ACTIVE"), rig.store.writes.map { it.kind.name })
        assertEquals(1, rig.store.writes.last().seq)
    }

    @Test fun writeFailureStillPublishesAndRetriesOnNextTransition() = runTest {
        val rig = Rig(this)
        rig.store.failNextWrites = 1
        step(rig, SosEvent.StartStandby)
        assertEquals(SosState.Standby, rig.controller.state.value)
        assertTrue(rig.logs.any { it.startsWith("sos persist failed: IOException") })
        assertTrue(rig.store.writes.isEmpty())
        // Yok sayılan olay da bekleyen yazmayı yeniden dener.
        step(rig, SosEvent.Heartbeat)
        assertEquals(listOf(PersistedSos.Kind.STANDBY), rig.store.writes.map { it.kind })
        assertTrue("host.ensure" in rig.calls.list)
    }

    @Test fun hostFailureInStandbyOrCountdownTurnsOff() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.Blocked(setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS))
        step(rig, SosEvent.StartStandby)
        assertEquals(SosState.Off, rig.controller.state.value)
        assertEquals(PersistedSos.Kind.OFF, rig.store.record?.kind)
        // D8, etki listesi bittikten sonra uygulanır: planlanan öz denetim iptal edilir.
        val tail = rig.calls.list.dropWhile { it != "host.ensure" }
        assertEquals(
            listOf(
                "host.ensure", "alert.channel", "selfcheck.schedule",
                "write:OFF", "host.stop", "selfcheck.cancel", "alerts.hostFailed",
            ),
            tail,
        )

        val cd = countdownRig()
        cd.controller.onHostStartFailed(HostStart.NotAllowed("ForegroundServiceStartNotAllowedException"))
        runCurrent()
        assertEquals(SosState.Off, cd.controller.state.value)
        assertFalse(cd.wakeLock.held)
        assertFalse(cd.alert.showing)
        advanceTimeBy(d * 2)
        runCurrent()
        assertEquals(SosState.Off, cd.controller.state.value)
    }

    @Test fun hostFailureInSosActiveKeepsStateWithPermissionMissing() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("SecurityException")
        step(rig, SosEvent.ManualSos)
        val active = rig.controller.state.value as SosState.SosActive
        assertEquals(AdvertisingError.PERMISSION_MISSING, active.advertisingError)
        assertEquals(PersistedSos.Kind.SOS_ACTIVE, rig.store.record?.kind)
        assertTrue(rig.calls.list.contains("broadcast.start:seq=0"))
    }

    @Test fun noTransientOffBeforeRestoredState() = runTest {
        // Kurucu döner dönmez (aktör hiç çalışmadan) gerçek değer yayınlanmış olmalı (SosController KDoc, D2).
        val rig = Rig(this, record = Records.standby())
        assertEquals(SosState.Standby, rig.controller.state.value)
        runCurrent()
        assertEquals(SosState.Standby, rig.controller.state.value)
        assertEquals(listOf("host.ensure", "alert.channel", "selfcheck.schedule"), rig.calls.list)
    }

    @Test fun firstReadTimeoutPublishesOffThenRestoredValue() = runTest {
        val rig = Rig(this, record = Records.standby(), timeOutFirstRead = true)
        assertEquals(SosState.Off, rig.controller.state.value)
        runCurrent()
        assertEquals(SosState.Standby, rig.controller.state.value)
        assertTrue("host.ensure" in rig.calls.list)
    }

    @Test fun sosActiveRestorePersistsIncrementedSeqBeforeBroadcast() = runTest {
        val old = SosState.SosActive(sessionId = 0x5555L, seq = 9, startedAtEpochMs = 77L)
        val rig = Rig(this, record = Records.active(old, standbyEnabled = true))
        // Önce diskteki (zaten yayınlanmış) değer; seq + 1 yazıldıktan sonra yayınlanır (D3, D7).
        assertEquals(old, rig.controller.state.value)
        runCurrent()
        assertEquals(old.copy(seq = 10), rig.controller.state.value)
        assertEquals(listOf("write:SOS_ACTIVE:seq=10", "host.ensure", "selfcheck.schedule", "broadcast.start:seq=10"), rig.calls.list)
        assertEquals(old, rig.store.publishedBeforeWrite.single())
    }

    @Test fun twoProcessDeathsIncrementSeqTwice() = runTest {
        val old = SosState.SosActive(sessionId = 0x5555L, seq = 3, startedAtEpochMs = 77L)
        val first = Rig(this, record = Records.active(old))
        runCurrent()
        val second = Rig(this, record = first.store.record)
        runCurrent()
        assertEquals(old.copy(seq = 5), second.controller.state.value)
    }

    @Test fun overdueCountdownRestoreActivatesOnlyAfterPersisting() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        advanceTimeBy(60_000L)
        val overdue = SosState.Countdown(TriggerSource.SHAKE, clock.elapsedRealtimeMillis() - 5_000L)
        val rig = Rig(this, record = Records.countdown(overdue))
        runCurrent()
        assertTrue(rig.controller.state.value is SosState.SosActive)
        assertEquals(
            listOf("write:SOS_ACTIVE:seq=0", "alert.cancel", "host.ensure", "selfcheck.schedule", "broadcast.start:seq=0"),
            rig.calls.list,
        )
    }

    @Test fun batteryBaselineCapturedOnStandbyStartAndClearedOnOff() = runTest {
        val rig = Rig(this, batteryExempt = true)
        step(rig, SosEvent.StartStandby)
        assertEquals(true, rig.store.writes.last().batteryExemptBaseline)
        step(rig, SosEvent.StopStandby)
        assertNull(rig.store.writes.last().batteryExemptBaseline)
    }

    @Test fun selfCheckInputReflectsStateHostAndBaseline() = runTest {
        val rig = Rig(this, batteryExempt = true)
        val facts = ReadinessTestFacts.ready().copy(ignoringBatteryOptimizations = false)
        val probe = object : ReadinessProbe {
            override fun snapshot() = facts
            override suspend fun unusedAppRestrictions() = HibernationFact.NOT_READ
        }
        assertFalse(rig.controller.selfCheckInput(probe).expectedRunning)
        step(rig, SosEvent.StartStandby)
        val input = rig.controller.selfCheckInput(probe)
        assertTrue(input.expectedRunning)
        assertTrue(input.serviceRunning)
        assertEquals(true, input.batteryExemptBaseline)
        assertEquals(false, input.batteryExempt)
        assertTrue(input.userStartBlockers.isEmpty())
        rig.host.running = false
        assertFalse(rig.controller.selfCheckInput(probe).serviceRunning)
    }

    @Test fun awaitIdleWaitsForRestoreEffects() = runTest {
        val rig = Rig(this, record = Records.standby())
        rig.controller.awaitIdle()
        assertEquals(listOf("host.ensure", "alert.channel", "selfcheck.schedule"), rig.calls.list)
    }

    /** Review N4: Off'ta servis başlatma hatası uyarı göstermez (sticky yeniden başlatma, nöbet kapalı). */
    @Test fun hostFailureInOffShowsNoAlert() = runTest {
        val rig = Rig(this)
        rig.controller.onHostStartFailed(HostStart.Blocked(setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS)))
        runCurrent()
        assertEquals(SosState.Off, rig.controller.state.value)
        assertFalse("alerts.hostFailed" in rig.calls.list)
    }

    /** Review N4 + H1: D2 geç okuması bitmeden gelen hata, geri yüklenen Standby'a uygulanır ve uyarır. */
    @Test fun hostFailureDuringLateRestoreAppliesToRestoredState() = runTest {
        val rig = Rig(this, record = Records.standby(), timeOutFirstRead = true)
        rig.controller.onHostStartFailed(HostStart.NotAllowed("x"))
        runCurrent()
        assertEquals(SosState.Off, rig.controller.state.value)
        assertTrue("alerts.hostFailed" in rig.calls.list)
    }

    /** Review H1: servis "Off mu?" kararını awaitIdle sonrası verir; geç okuma o zamana yüklenmiştir. */
    @Test fun awaitIdleReturnsAfterLateRestore() = runTest {
        val rig = Rig(this, record = Records.standby(), timeOutFirstRead = true)
        assertEquals(SosState.Off, rig.controller.state.value)
        rig.controller.awaitIdle()
        assertEquals(SosState.Standby, rig.controller.state.value)
    }

    /** Review N6: kullanıcı nöbeti/SOS'u kapatınca uyarı nedenleri temizlenir; D8'de değil. */
    @Test fun userStopEndsStandbyAlertsButHostFailureDoesNot() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.StartStandby)
        step(rig, SosEvent.StopStandby)
        assertEquals(1, rig.calls.list.count { it == "alerts.standbyEnded" })
        step(rig, SosEvent.ManualSos)
        step(rig, SosEvent.StopSos)
        assertEquals(2, rig.calls.list.count { it == "alerts.standbyEnded" })
        step(rig, SosEvent.StartStandby)
        rig.controller.onHostStartFailed(HostStart.NotAllowed("x"))
        runCurrent()
        assertEquals(2, rig.calls.list.count { it == "alerts.standbyEnded" })
    }

    /** Review M2 (1): servis yeniden başlayınca D8'in PERMISSION_MISSING'i kalkar (kalıcı yazma yok). */
    @Test fun hostStartedClearsPermissionMissingInSosActive() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        assertEquals(AdvertisingError.PERMISSION_MISSING, (rig.controller.state.value as SosState.SosActive).advertisingError)
        val writes = rig.store.writes.size
        rig.controller.onHostStarted()
        runCurrent()
        assertNull((rig.controller.state.value as SosState.SosActive).advertisingError)
        assertEquals(writes, rig.store.writes.size)
        // Başka hata (ör. #9 BLUETOOTH_OFF) servis başlamasıyla silinmez.
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        rig.controller.onHostStarted()
        runCurrent()
        assertEquals(AdvertisingError.BLUETOOTH_OFF, (rig.controller.state.value as SosState.SosActive).advertisingError)
    }

    /** Review M2 (2): ekran ön plana gelince, durum Off değilse ve servis yoksa servis yeniden istenir. */
    @Test fun appForegroundReEnsuresHostOnlyWhenNeeded() = runTest {
        val rig = Rig(this)
        rig.controller.onAppForeground()
        runCurrent()
        assertFalse("Off: dokunma", "host.ensure" in rig.calls.list)
        step(rig, SosEvent.StartStandby)
        rig.calls.clear()
        rig.controller.onAppForeground()
        runCurrent()
        assertTrue("çalışıyor: dokunma", rig.calls.list.isEmpty())
        rig.host.running = false
        rig.controller.onAppForeground()
        runCurrent()
        assertEquals(listOf("host.ensure"), rig.calls.list)
    }

    @Test fun appForegroundRecoversSosActiveAfterD8() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("x")
        step(rig, SosEvent.ManualSos)
        rig.host.result = HostStart.Started
        rig.host.running = true // ön planda başlatma: servis çalışıyor bulunur
        rig.controller.onAppForeground()
        runCurrent()
        // Servis çalışıyor görünüyorsa ensure yapılmaz; servis onHostStarted'ı bildirir.
        rig.controller.onHostStarted()
        runCurrent()
        assertNull((rig.controller.state.value as SosState.SosActive).advertisingError)
    }

    /** Review L5: öz denetimin yeniden başlatması tek yazar üzerinden; başarısızlıkta D8 uygulanır. */
    @Test fun ensureHostAppliesD8OnFailureAndNothingInOff() = runTest {
        val rig = Rig(this)
        assertNull(rig.controller.ensureHost())
        step(rig, SosEvent.StartStandby)
        rig.host.running = false
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        assertEquals(HostStart.NotAllowed("ForegroundServiceStartNotAllowedException"), rig.controller.ensureHost())
        assertEquals(SosState.Off, rig.controller.state.value)
        assertTrue("alerts.hostFailed" in rig.calls.list)
    }

    @Test fun ensureHostOnRunningServiceClearsPermissionMissing() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("x")
        step(rig, SosEvent.ManualSos)
        rig.host.result = HostStart.Started
        assertEquals(HostStart.Started, rig.controller.ensureHost())
        assertNull((rig.controller.state.value as SosState.SosActive).advertisingError)
    }

    /** Review L6: ön plan yeniden denemesinde sistem reddi (NotAllowed) durumu değiştirmez; kapı engeli D8'dir. */
    @Test fun appForegroundNotAllowedKeepsStateButBlockedAppliesD8() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.StartStandby)
        rig.host.running = false
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        rig.controller.onAppForeground()
        runCurrent()
        assertEquals(SosState.Standby, rig.controller.state.value)
        assertFalse("alerts.hostFailed" in rig.calls.list)
        // Sonraki ekran açılışında yeniden denenir.
        rig.calls.clear()
        rig.controller.onAppForeground()
        runCurrent()
        assertEquals(listOf("host.ensure"), rig.calls.list)
        rig.host.result = HostStart.Blocked(setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS))
        rig.controller.onAppForeground()
        runCurrent()
        assertEquals(SosState.Off, rig.controller.state.value)
        assertTrue("alerts.hostFailed" in rig.calls.list)
    }

    @Test fun appForegroundNotAllowedInSosActiveDoesNotRewrite() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.ManualSos)
        rig.host.running = false
        rig.host.result = HostStart.NotAllowed("x")
        val writes = rig.store.writes.size
        rig.controller.onAppForeground()
        runCurrent()
        assertNull((rig.controller.state.value as SosState.SosActive).advertisingError)
        assertEquals(writes, rig.store.writes.size)
    }

    /** Review N10: "Off ise dur" kararı tek yazarda, geri yüklemeden sonra verilir. */
    @Test fun stopHostIfOffDecidesInTheActor() = runTest {
        val off = Rig(this)
        off.controller.stopHostIfOff()
        runCurrent()
        assertEquals(listOf("host.stop"), off.calls.list)

        val standby = Rig(this)
        step(standby, SosEvent.StartStandby)
        standby.calls.clear()
        standby.controller.stopHostIfOff()
        runCurrent()
        assertTrue(standby.calls.list.isEmpty())

        // D2 süresi dolmuş: ilk değer Off, ama karar geç geri yüklemeden sonra verilir.
        val late = Rig(this, record = Records.standby(), timeOutFirstRead = true)
        late.controller.stopHostIfOff()
        runCurrent()
        assertEquals(SosState.Standby, late.controller.state.value)
        assertFalse("host.stop" in late.calls.list)
    }

    // ---- OSP-88 Q2 (c) -----------------------------------------------------------------------------------

    private fun Rig.active() = controller.state.value as SosState.SosActive

    /** Servis yokken #9'un "yayın başladı" bildirimi D8'in PERMISSION_MISSING'ini gizlemez. */
    @Test fun permissionMissingSurvivesAdvertisingStartedWhileHostIsDown() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        assertFalse(rig.host.isRunning())
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        step(rig, SosEvent.AdvertisingStarted)
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        // Servis çalışırken aynı bildirim hatayı siler.
        rig.host.running = true
        step(rig, SosEvent.AdvertisingStarted)
        assertNull(rig.active().advertisingError)
    }

    /** Servis başlayınca PERMISSION_MISSING kalkar ve AYNI sessionId/seq ile BroadcastStart istenir. */
    @Test fun hostStartedEnsuresBroadcastWithSameSessionAndSeq() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        step(rig, SosEvent.Heartbeat)
        val before = rig.active()
        val writes = rig.store.writes.size
        rig.calls.clear()
        rig.host.running = true
        rig.controller.onHostStarted()
        runCurrent()
        assertEquals(listOf("broadcast.start:seq=${before.seq}"), rig.calls.list)
        val ensured = rig.broadcaster.started.last()
        assertEquals(before.sessionId, ensured.sessionId)
        assertEquals(before.seq, ensured.seq)
        assertEquals(before.startedAtEpochMs, ensured.startedAtEpochMs)
        assertNull(ensured.advertisingError)
        assertEquals(before.copy(advertisingError = null), rig.active())
        assertEquals(writes, rig.store.writes.size)
    }

    /** Hemen denenen yayın da başarısız olursa #9 hatayı yeniden bildirir; durum yine hatayı gösterir. */
    @Test fun failureOfEnsuredBroadcastIsShownAgain() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        rig.host.running = true
        rig.controller.onHostStarted()
        runCurrent()
        assertNull(rig.active().advertisingError)
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.PERMISSION_MISSING))
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        val sid = rig.active().sessionId
        step(rig, SosEvent.AdvertisingStarted)
        assertNull(rig.active().advertisingError)
        assertEquals(sid, rig.active().sessionId)
    }

    /** Ön plana gelişte çalışan servis bulunursa da aynı "yayında olduğundan emin ol" istenir. */
    @Test fun runningHostFoundOnForegroundAlsoEnsuresBroadcast() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        val before = rig.active()
        rig.host.result = HostStart.Started
        rig.calls.clear()
        rig.controller.onAppForeground()
        runCurrent()
        assertTrue("host.ensure" in rig.calls.list)
        assertEquals("broadcast.start:seq=${before.seq}", rig.calls.list.last())
        assertNull(rig.active().advertisingError)
        assertEquals(before.sessionId, rig.broadcaster.started.last().sessionId)
    }

    /** OSP-88 R12: kalp atışının güncellemesi yayıncıya ayrı yoldan gider; profil güncellemesi gitmez. */
    @Test fun heartbeatUpdateIsRoutedSeparatelyFromProfileUpdate() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.ManualSos)
        step(rig, SosEvent.ProfileChanged)
        step(rig, SosEvent.Heartbeat)
        assertEquals(listOf(2), rig.broadcaster.heartbeatSeqs)
        assertEquals(listOf("broadcast.update:seq=1", "broadcast.update:seq=2"), rig.calls.list.filter { it.startsWith("broadcast.update") })
    }

    /**
     * Review R9: servis yokken BT kapanıp açılsa da PERMISSION_MISSING ekranda kalır; servis başlayınca kalkar ve
     * AYNI sessionId/seq ile BroadcastStart istenir (Q2 c).
     */
    @Test fun permissionMissingSurvivesBluetoothToggleWhileHostIsDown() = runTest {
        val rig = Rig(this)
        rig.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        step(rig, SosEvent.ManualSos)
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        step(rig, SosEvent.AdvertisingStarted)
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.active().advertisingError)
        val before = rig.active()
        rig.calls.clear()
        rig.host.running = true
        rig.controller.onHostStarted()
        runCurrent()
        assertNull(rig.active().advertisingError)
        assertEquals(listOf("broadcast.start:seq=${before.seq}"), rig.calls.list)
        assertEquals(before.copy(advertisingError = null), rig.broadcaster.started.last())
        // Servis çalışırken BT hatası yine gösterilir.
        step(rig, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(AdvertisingError.BLUETOOTH_OFF, rig.active().advertisingError)
    }
}
