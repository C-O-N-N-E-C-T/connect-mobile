package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.SchedulerMonotonicClock
import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.test.TestScope
import java.io.IOException
import java.util.Random

/** OSP-87: denetleyici testlerinin sahteleri; hepsi çağrıları tek ortak sıralı listeye yazar. */
class Calls {
    val list = mutableListOf<String>()
    operator fun plusAssign(call: String) {
        list += call
    }

    fun clear() = list.clear()
}

class FakeSosStateStore(
    var record: PersistedSos? = null,
    private val calls: Calls = Calls(),
    /** null: readBlocking kaydı döndürür; aksi halde süre dolmuş gibi null döner ve read() kaydı verir. */
    private val timeOutFirstRead: Boolean = false,
) : SosStateStore {
    var failNextWrites = 0
    val writes = mutableListOf<PersistedSos>()

    /** Her yazmada o anda yayınlanmış durum (D3 sırası doğrulaması). */
    var publishedAtWrite: () -> SosState? = { null }
    val publishedBeforeWrite = mutableListOf<SosState?>()

    override fun readBlocking(timeoutMs: Long): PersistedSos? = if (timeOutFirstRead) null else record

    override suspend fun read(): PersistedSos? = record

    override suspend fun write(record: PersistedSos) {
        publishedBeforeWrite += publishedAtWrite()
        if (failNextWrites > 0) {
            failNextWrites--
            calls += "write-failed:${record.kind}"
            throw IOException("disk full")
        }
        writes += record
        this.record = record
        calls += "write:${record.kind}" + (record.seq?.let { ":seq=$it" } ?: "")
    }
}

class FakeHost(private val calls: Calls) : StandbyHost {
    var result: HostStart = HostStart.Started
    var running = false

    override fun ensureRunning(): HostStart {
        calls += "host.ensure"
        if (result == HostStart.Started) running = true
        return result
    }

    override fun stop() {
        calls += "host.stop"
        running = false
    }

    override fun isRunning(): Boolean = running
}

class FakeWakeLock(private val calls: Calls) : CountdownWakeLock {
    var held = false
    val timeouts = mutableListOf<Long>()

    override fun acquire(timeoutMs: Long) {
        calls += "wake.acquire:$timeoutMs"
        timeouts += timeoutMs
        held = true
    }

    override fun release() {
        calls += "wake.release"
        held = false
    }
}

class FakeAlert(private val calls: Calls) : CountdownAlert {
    var showing = false

    override fun ensureChannel() {
        calls += "alert.channel"
    }

    override fun show() {
        calls += "alert.show"
        showing = true
    }

    override fun cancel() {
        calls += "alert.cancel"
        showing = false
    }
}

class FakeBroadcaster(private val calls: Calls, private val now: () -> Long = { 0L }) : SosBroadcaster {
    val startedAt = mutableListOf<Long>()

    /** OSP-88 Q2 (c): start'a verilen tam değerler (sessionId/seq karşılaştırması için). */
    val started = mutableListOf<SosState.SosActive>()

    override fun start(active: SosState.SosActive) {
        calls += "broadcast.start:seq=${active.seq}"
        startedAt += now()
        started += active
    }

    override fun update(active: SosState.SosActive) {
        calls += "broadcast.update:seq=${active.seq}"
    }

    /** OSP-88 R12: kalp atışı güncellemesinin seq'leri (çağrı listesi aynı kalır). */
    val heartbeatSeqs = mutableListOf<Int>()

    override fun heartbeatUpdate(active: SosState.SosActive) {
        heartbeatSeqs += active.seq
        update(active)
    }

    override fun stop() {
        calls += "broadcast.stop"
    }
}

class FakeScheduler(private val calls: Calls) : SelfCheckScheduler {
    override fun schedule() {
        calls += "selfcheck.schedule"
    }

    override fun cancel() {
        calls += "selfcheck.cancel"
    }
}

class FakeHealthAlerts(private val calls: Calls) : HealthAlerts {
    override fun hostFailed(result: HostStart) {
        calls += "alerts.hostFailed"
    }

    override fun standbyEnded() {
        calls += "alerts.standbyEnded"
    }
}

/** Gerçek denetleyici + sahteleri; [TestScope.backgroundScope] ve sanal saatle. */
class Rig(
    scope: TestScope,
    record: PersistedSos? = null,
    timeOutFirstRead: Boolean = false,
    random: Random = Random(1),
    countdownMs: Long = SosDefaults.COUNTDOWN_DEFAULT_MS,
    val wallNow: Long = 1_764_400_000_000L,
    batteryExempt: Boolean? = null,
) {
    val calls = Calls()
    val logs = mutableListOf<String>()
    val clock = SchedulerMonotonicClock(scope.testScheduler)
    val store = FakeSosStateStore(record, calls, timeOutFirstRead)
    val host = FakeHost(calls)
    val wakeLock = FakeWakeLock(calls)
    val alert = FakeAlert(calls)
    val broadcaster = FakeBroadcaster(calls) { scope.testScheduler.currentTime }
    val scheduler = FakeScheduler(calls)
    val alerts = FakeHealthAlerts(calls)
    val controller = StandbySosController(
        scope = scope.backgroundScope,
        store = store,
        clock = clock,
        wallClock = { wallNow },
        settings = { countdownMs },
        host = host,
        wakeLock = wakeLock,
        alert = alert,
        broadcaster = broadcaster,
        selfCheck = scheduler,
        log = AppLogger { logs += it },
        random = random,
        batteryExemptNow = { batteryExempt },
        healthAlerts = alerts,
    )

    init {
        store.publishedAtWrite = { controller.state.value }
    }
}

/** Kayıt kurucuları. */
object Records {
    fun standby() = PersistedSos.of(SosMachine(SosState.Standby, true), bootCount = 1, batteryExemptBaseline = null)

    fun countdown(state: SosState.Countdown, boot: Int = 1) =
        PersistedSos.of(SosMachine(state, true), bootCount = boot, batteryExemptBaseline = null)

    fun active(state: SosState.SosActive, standbyEnabled: Boolean = false) =
        PersistedSos.of(SosMachine(state, standbyEnabled), bootCount = 1, batteryExemptBaseline = null)
}
