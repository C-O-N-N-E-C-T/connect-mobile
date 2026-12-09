package com.connect.mobile.ui.mission

import androidx.lifecycle.ViewModel
import com.connect.mobile.rescuer.scan.RescuerScanController
import com.connect.mobile.rescuer.scan.RescuerScanGate
import com.connect.mobile.rescuer.scan.RescuerScanGateResult
import com.connect.mobile.rescuer.scan.RescuerScanProbe
import com.connect.mobile.rescuer.scan.RescuerScanState
import kotlinx.coroutines.flow.StateFlow

/**
 * OSP-89: Saha Kurtarıcısı görev ekranındaki çevrimdışı BLE tarama kontrolünün ViewModel'i.
 */
class RescuerScanViewModel(
    private val controller: RescuerScanController,
    private val probe: RescuerScanProbe,
) : ViewModel() {

    val state: StateFlow<RescuerScanState> = controller.state

    fun permissionsToRequest(): List<String> {
        val facts = probe.snapshot()
        return RescuerScanGate.requestablePermissions(facts.sdkInt, facts.grantedPermissions)
    }

    fun startScanning(): RescuerScanGateResult = controller.startScanning()

    fun stopScanning() = controller.stopScanning()

    fun onPermissionsResult(): RescuerScanGateResult = controller.startScanning()
}
