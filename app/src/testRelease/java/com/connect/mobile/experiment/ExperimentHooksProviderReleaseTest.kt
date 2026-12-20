package com.connect.mobile.experiment

import android.content.Context
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayScanMode
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-108 (S6-9, AC-S6-9.5, T-9.9): release sağlayıcısı geçirgendir. Yalnızca release birim testinde derlenir
 * (`./gradlew :app:testReleaseUnitTest --tests "com.connect.mobile.experiment.*"`).
 */
class ExperimentHooksProviderReleaseTest {

    private val env = object : ExperimentEnvironment {
        override val appContext: Context get() = error("release kancası ortama dokunmamalı")
        override val log: AppLogger get() = error("release kancası ortama dokunmamalı")
        override fun sosState(): SosState = error("release kancası ortama dokunmamalı")
        override fun relayActive(): Boolean = error("release kancası ortama dokunmamalı")
        override fun elapsedRealtimeMs(): Long = error("release kancası ortama dokunmamalı")
    }

    @Test fun t9_9_releaseHooksArePassThrough() {
        val hooks = ExperimentHooksProvider.create(env)
        assertTrue((0..SosProtocol.MAX_HOPS).all(hooks::relayAccepts))
        assertTrue((0..SosProtocol.MAX_HOPS).all(hooks::rescuerAccepts))
        assertSame(RelayConfig.DEFAULT, hooks.relayConfig(RelayConfig.DEFAULT))
        val custom = RelayConfig(hopLimit = 3, scanMode = RelayScanMode.LOW_POWER)
        assertSame(custom, hooks.relayConfig(custom))
        assertEquals(emptyList<DebugEntry>(), hooks.debugEntries)
        hooks.reloadConfig() // ortama dokunmaz (dokunsaydı error() atardı)
        runBlocking { hooks.yieldToOwnSos() } // SOS kapısı release'te hiç beklemez
    }

    @Test fun t9_9_releaseHasNoDebugImplementationClasses() {
        for (name in listOf("DebugExperimentHooks", "SyntheticSosService", "ExperimentConfigParser", "SyntheticSchedule")) {
            val found = runCatching { Class.forName("com.connect.mobile.experiment.$name") }.isSuccess
            assertTrue("$name release sınıf yolunda olmamalı", !found)
        }
    }
}
