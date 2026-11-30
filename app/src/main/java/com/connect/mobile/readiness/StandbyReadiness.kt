package com.connect.mobile.readiness

/**
 * OSP-86 (#3): UI'sız kapı girişi (AppContainer'da tek örnek). OSP-87 nöbetçi servisi
 * `startForeground`'dan önce `check(GatePurpose.SERVICE_START)` çağırır.
 */
class StandbyReadiness(private val probe: ReadinessProbe) {
    fun check(purpose: GatePurpose): GateResult = StandbyGate.check(probe.snapshot(), purpose)
}
