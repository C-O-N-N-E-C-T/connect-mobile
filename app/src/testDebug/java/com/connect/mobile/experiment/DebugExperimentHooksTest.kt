package com.connect.mobile.experiment

import android.content.Context
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayScanMode
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-108 (S6-9): debug kancaları, gerçek yapılandırma dosyasıyla (geçici dosya; Android Context'i kullanılmaz).
 * T-9.5'in yapılandırmadan gelen yarısı burada; motor ve işlemci tarafı RelayEngineTest / ScanPacketProcessorTest'te.
 */
class DebugExperimentHooksTest {

    private val dir: File = kotlin.io.path.createTempDirectory("osp108-hooks").toFile()
    private val file = File(dir, ExperimentConfigParser.FILE_NAME)
    private val logLines = mutableListOf<String>()

    private val env = object : ExperimentEnvironment {
        override val appContext: Context get() = error("JVM testinde Context kullanılmaz")
        override val log: AppLogger = AppLogger { logLines += it }
        override fun sosState(): SosState = SosState.Off
        override fun relayActive(): Boolean = false
        override fun elapsedRealtimeMs(): Long = 0L
    }

    private val warnings = mutableListOf<String>()
    private val hooks = DebugExperimentHooks(env, configFileProvider = { file }, warn = { warnings += it })

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    /** T-9.5 (AC-S6-9.3): relayAcceptHop [1], rescuerAcceptHop [2] → yalnızca bu hop'lar kabul, diğerleri sayılır. */
    @Test fun t9_5_configuredHopsAreTheOnlyAcceptedOnes() {
        file.writeText("""{"v":1,"relayAcceptHop":[1],"rescuerAcceptHop":[2]}""")
        hooks.reloadConfig()

        assertEquals(listOf(false, true, false), listOf(0, 1, 2).map(hooks::relayAccepts))
        assertEquals(listOf(false, true, false), listOf(0, 2, 3).map(hooks::rescuerAccepts))
        assertEquals(2L, hooks.relayFiltered.value)
        assertEquals(2L, hooks.rescuerFiltered.value)
    }

    /** AC-S6-9.3: süzgeç yoksa (dosya yok ya da alan null) her hop kabul edilir, sayaç artmaz. */
    @Test fun absentFilterAcceptsAll() {
        hooks.reloadConfig() // dosya yok
        assertTrue((0..SosProtocol.MAX_HOPS).all { hooks.relayAccepts(it) && hooks.rescuerAccepts(it) })
        file.writeText("""{"v":1,"relayAcceptHop":null}""")
        hooks.reloadConfig()
        assertTrue((0..SosProtocol.MAX_HOPS).all(hooks::relayAccepts))
        assertEquals(0L, hooks.relayFiltered.value)
        assertEquals(0L, hooks.rescuerFiltered.value)
    }

    /** AC-S6-9.4: geçerli geçersiz kılma uygulanır; geçersiz dosya → varsayılan RelayConfig + görünür hata + logcat. */
    @Test fun relayConfigOverrideAppliesOnlyWhenValid() {
        file.writeText("""{"v":1,"relayConfig":{"hopLimit":4,"retransmissions":2,"scanMode":"LOW_LATENCY"}}""")
        hooks.reloadConfig()
        val applied = hooks.relayConfig(RelayConfig.DEFAULT)
        assertEquals(4, applied.hopLimit)
        assertEquals(2, applied.retransmissions)
        assertEquals(RelayScanMode.LOW_LATENCY, applied.scanMode)
        assertEquals(RelayConfig.DEFAULT.txWindowMs, applied.txWindowMs)

        file.writeText("""{"v":1,"relayConfig":{"hopLimit":7},"relayAcceptHop":[0]}""")
        hooks.reloadConfig()
        assertEquals(RelayConfig.DEFAULT, hooks.relayConfig(RelayConfig.DEFAULT))
        assertTrue(hooks.loaded.value.errors.isNotEmpty())
        // Hatalı dosyanın HİÇBİR alanı uygulanmaz (süzgeç de).
        assertTrue(hooks.relayAccepts(3))
        assertTrue("logcat uyarısı (Log.w)", warnings.any { "relayConfig" in it })
    }

    /**
     * OSP-108 düzeltmesi (K4): kurbanın SOS kapısı, çalışan üreteç yayını durdurup "Finished" olana kadar bekler;
     * üreteç çalışmıyorsa hemen döner. "Finished" SyntheticSchedule.run'ın finally'sinden (advertiser.stop) sonra yazılır.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun ownSosGateWaitsUntilTheGeneratorHasStopped() = runTest {
        hooks.yieldToOwnSos() // Idle: beklemez

        hooks.onSyntheticStarted(listOf(7L))
        val gate = async { hooks.yieldToOwnSos() }
        runCurrent()
        assertFalse("üreteç yayındayken SOS bekler", gate.isCompleted)

        hooks.onSyntheticFinished(SyntheticOutcome.Aborted(SyntheticAbort.SOS_STARTED))
        runCurrent()
        assertTrue(gate.isCompleted)

        // Servis başlamadan SOS geldiyse servisin kapısı reddeder; bu da kapıyı açar.
        hooks.onSyntheticStarted(emptyList())
        val second = async { hooks.yieldToOwnSos() }
        runCurrent()
        assertFalse(second.isCompleted)
        hooks.onSyntheticRefused(SyntheticRefusal.SOS_ACTIVE)
        runCurrent()
        assertTrue(second.isCompleted)
    }

    @Test fun debugBuildHasTheExperimentToolsEntry() {
        assertEquals(1, hooks.debugEntries.size)
    }

    // --- S6-9 madde 7: tek yayıncı kullanıcısı ---

    @Test fun syntheticRefusesDuringCountdownSosActiveOrRelay() {
        val countdown = SosState.Countdown(TriggerSource.entries.first(), deadlineElapsedMs = 30_000L)
        assertEquals(SyntheticRefusal.SOS_ACTIVE, SyntheticStartGate.check(countdown, false, false, true))
        assertEquals(SyntheticRefusal.RELAY_ACTIVE, SyntheticStartGate.check(SosState.Off, true, false, true))
        assertEquals(SyntheticRefusal.ALREADY_RUNNING, SyntheticStartGate.check(SosState.Off, false, true, true))
        assertEquals(SyntheticRefusal.PERMISSION_MISSING, SyntheticStartGate.check(SosState.Off, false, false, false))
        assertNull(SyntheticStartGate.check(SosState.Off, false, false, true))
        assertNull(SyntheticStartGate.check(SosState.Standby, false, false, true))
    }

    @Test fun syntheticRefusesWhileOwnSosIsActive() {
        val active = SosState.SosActive(sessionId = 0x1234L, seq = 1, startedAtEpochMs = 0L)
        assertEquals(SyntheticRefusal.SOS_ACTIVE, SyntheticStartGate.check(active, false, false, true))
    }

    /** Yerleşik test: yapılandırmadaki gövde değerleri pakete aynen gider, başka değer yoktur (AC-S6-9.6). */
    @Test fun bodyValuesReachThePacketUnchanged() {
        val packet: SosPacket = SyntheticPackets.packet(7L, 3, SyntheticBody(headcount = 9, healthAll = false, battery = 5), 5, 0)
        val decoded = SosCodec.decodePayload(SosCodec.encodePayload(packet))
        assertEquals(com.connect.mobile.protocol.DecodeResult.Ok(packet), decoded)
        assertFalse(packet.health.consentMask != 0)
    }
}
