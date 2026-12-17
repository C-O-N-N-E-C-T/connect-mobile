package com.connect.mobile.experiment

/**
 * OSP-108 (S6-9): debug derlemesinin sağlayıcısı (gerçek kancalar). Release sürümü `src/release/` altında ve
 * geçirgendir; mevcut debug/release taslak deseniyle aynı (ör. DebugSosTriggerButton).
 */
object ExperimentHooksProvider {
    fun create(environment: ExperimentEnvironment): ExperimentHooks = DebugExperimentHooks(environment)
}
