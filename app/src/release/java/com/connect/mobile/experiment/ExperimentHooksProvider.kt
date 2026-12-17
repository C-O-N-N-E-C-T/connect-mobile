package com.connect.mobile.experiment

import com.connect.mobile.relay.RelayConfig

/**
 * OSP-108 (S6-9, AC-S6-9.5): release'te deney kodu yoktur. Kancalar geçirgendir: her hop kabul edilir, varsayılan
 * aktarıcı yapılandırması döner, debug kutusu yoktur. Debug sürümü `src/debug/.../experiment/` altındadır.
 */
object ExperimentHooksProvider {
    @Suppress("UNUSED_PARAMETER")
    fun create(environment: ExperimentEnvironment): ExperimentHooks = PassThroughExperimentHooks

    private object PassThroughExperimentHooks : ExperimentHooks {
        override fun relayAccepts(hop: Int): Boolean = true

        override fun rescuerAccepts(hop: Int): Boolean = true

        override fun relayConfig(default: RelayConfig): RelayConfig = default

        override val debugEntries: List<DebugEntry> = emptyList()
    }
}
