package com.connect.mobile.rescuer.scan

import com.connect.mobile.readiness.ReadinessPermissions

/**
 * OSP-89: Kurtarıcı BLE taramasının başlatılma bağlamı.
 * - [USER_START]: kullanıcı Mission ekranından taramayı başlatırken BT radyosunu ve <API 31'de
 *   konum servisini de zorunlu kılar.
 * - [SERVICE_START]: `RescuerScanService.onStartCommand` içinde `startForeground(connectedDevice)`
 *   çağrısından önce yalnızca donanım ve işletim sistemi izin ön koşullarını denetler.
 */
enum class ScanGatePurpose {
    USER_START,
    SERVICE_START,
}

data class RescuerScanFacts(
    val sdkInt: Int,
    val grantedPermissions: Set<String>,
    val hasBleFeature: Boolean,
    val bluetoothEnabled: Boolean,
    val locationEnabled: Boolean,
)

sealed interface RescuerScanGateResult {
    data object Allowed : RescuerScanGateResult
    data class Blocked(
        val reason: RescuerScanError,
        val missingPermissions: List<String> = emptyList(),
    ) : RescuerScanGateResult
}

fun interface RescuerScanProbe {
    fun snapshot(): RescuerScanFacts
}

/**
 * OSP-89: Android sürümüne göre kurtarıcı BLE tarama izinlerini ve hazırlık koşullarını
 * değerlendiren saf Kotlin kapısı (`android.*` import'u yoktur).
 */
object RescuerScanGate {

    fun requiredPermissions(sdkInt: Int): List<String> =
        if (sdkInt >= ReadinessPermissions.SDK_S) {
            listOf(
                ReadinessPermissions.BLUETOOTH_SCAN,
                ReadinessPermissions.BLUETOOTH_CONNECT,
            )
        } else {
            listOf(ReadinessPermissions.ACCESS_FINE_LOCATION)
        }

    fun requestablePermissions(sdkInt: Int, granted: Set<String>): List<String> = buildList {
        for (perm in requiredPermissions(sdkInt)) {
            if (perm !in granted) add(perm)
        }
        if (sdkInt >= ReadinessPermissions.SDK_TIRAMISU &&
            ReadinessPermissions.POST_NOTIFICATIONS !in granted
        ) {
            add(ReadinessPermissions.POST_NOTIFICATIONS)
        }
    }

    fun check(facts: RescuerScanFacts, purpose: ScanGatePurpose): RescuerScanGateResult {
        if (!facts.hasBleFeature) {
            return RescuerScanGateResult.Blocked(RescuerScanError.SCANNER_UNAVAILABLE)
        }
        val missing = requiredPermissions(facts.sdkInt).filterNot { it in facts.grantedPermissions }
        if (missing.isNotEmpty()) {
            return RescuerScanGateResult.Blocked(
                reason = RescuerScanError.PERMISSION_MISSING,
                missingPermissions = missing,
            )
        }
        if (purpose == ScanGatePurpose.USER_START) {
            if (!facts.bluetoothEnabled) {
                return RescuerScanGateResult.Blocked(RescuerScanError.BLUETOOTH_OFF)
            }
            if (facts.sdkInt < ReadinessPermissions.SDK_S && !facts.locationEnabled) {
                return RescuerScanGateResult.Blocked(RescuerScanError.LOCATION_OFF)
            }
        }
        return RescuerScanGateResult.Allowed
    }
}
