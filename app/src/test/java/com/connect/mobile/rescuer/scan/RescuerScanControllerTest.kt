package com.connect.mobile.rescuer.scan

import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.readiness.ReadinessPermissions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-89: [RescuerScanController] yaşam döngüsü, Bluetooth aç/kapa tepkisi ve sayaç testleri.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RescuerScanControllerTest {

    private class MemoryVictimRepository : VictimRepository {
        val captures = mutableListOf<SosPacket>()
        override suspend fun recordCapture(
            packet: SosPacket,
            rssi: Int,
            rawPayload: ByteArray,
            observedAtMs: Long,
        ) {
            captures += packet
        }

        override suspend fun addFieldNote(sessionId: Long, text: String): String = "id"
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = emptyFlow()
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = emptyFlow()
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = emptyFlow()
    }

    private class FakeHost : RescuerScanHost {
        var startCount = 0
        var stopCount = 0
        override fun startService(): Boolean {
            startCount++
            return true
        }

        override fun stopService() {
            stopCount++
        }
    }

    private class FakeScanner : BleScannerPort {
        var startCount = 0
        var stopCount = 0
        var onFrameCb: ((Int, ByteArray?, Int) -> Unit)? = null
        var onErrorCb: ((Int) -> Unit)? = null

        override fun start(
            onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
            onError: (errorCode: Int) -> Unit,
        ): Boolean {
            startCount++
            onFrameCb = onFrame
            onErrorCb = onError
            return true
        }

        override fun stop() {
            stopCount++
            onFrameCb = null
            onErrorCb = null
        }

        fun emit(companyId: Int, data: ByteArray?, rssi: Int) {
            onFrameCb?.invoke(companyId, data, rssi)
        }
    }

    private fun grantedFacts(bluetoothEnabled: Boolean = true) = RescuerScanFacts(
        sdkInt = 35,
        grantedPermissions = setOf(
            ReadinessPermissions.BLUETOOTH_SCAN,
            ReadinessPermissions.BLUETOOTH_CONNECT,
        ),
        hasBleFeature = true,
        bluetoothEnabled = bluetoothEnabled,
        locationEnabled = true,
    )

    @Test
    fun missingPermissionBlocksBeforeStartingService() = runTest {
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val controller = RescuerScanController(
            probe = { grantedFacts().copy(grantedPermissions = emptySet()) },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 100L }),
            elapsedClockMs = { 100L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
        )

        val res = controller.startScanning()

        assertTrue(res is RescuerScanGateResult.Blocked)
        assertEquals(0, host.startCount)
        assertFalse(controller.isDesiredActive())
        assertEquals(RescuerScanState.Error(RescuerScanError.PERMISSION_MISSING), controller.state.value)
    }

    @Test
    fun processesValidInvalidDuplicateFramesAndHandlesBluetoothToggle() = runTest {
        var facts = grantedFacts(bluetoothEnabled = true)
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val controller = RescuerScanController(
            probe = { facts },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { testScheduler.currentTime + 1_000L }),
            elapsedClockMs = { testScheduler.currentTime + 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertEquals(RescuerScanGateResult.Allowed, controller.startScanning())
        assertEquals(1, host.startCount)

        controller.onServiceStarted(backgroundScope)
        runCurrent()

        assertEquals(1, scanner.startCount)
        assertTrue(controller.state.value is RescuerScanState.Scanning)

        val valid = SosCodec.encodeManufacturerData(SosPacket(sessionId = 42L, seqNum = 1, batteryPct = 70))
        // Geçerli, yineleme ve geçersiz çerçeve gönder.
        scanner.emit(SosProtocol.COMPANY_ID, valid, -60)
        scanner.emit(SosProtocol.COMPANY_ID, valid, -61)
        scanner.emit(SosProtocol.COMPANY_ID, ByteArray(4), -80)
        runCurrent()

        assertEquals(1, repo.captures.size)
        assertEquals(
            RescuerScanState.Scanning(acceptedCount = 1, rejectedCount = 1, suppressedCount = 1),
            controller.state.value,
        )

        // Bluetooth kapanınca durur, tekrar açılınca kaldığı yerden tarar.
        facts = grantedFacts(bluetoothEnabled = false)
        controller.onBluetoothStateChanged(false)
        runCurrent()
        assertEquals(RescuerScanState.Error(RescuerScanError.BLUETOOTH_OFF), controller.state.value)

        facts = grantedFacts(bluetoothEnabled = true)
        controller.onBluetoothStateChanged(true)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(controller.state.value is RescuerScanState.Scanning)
        assertEquals(2, scanner.startCount)

        controller.stopScanning()
        assertEquals(RescuerScanState.Idle, controller.state.value)
        assertEquals(1, host.stopCount)
    }

    @Test
    fun repeatedOnServiceStartedDoesNotRestartActiveScan() = runTest {
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val controller = RescuerScanController(
            probe = { grantedFacts() },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 1_000L }),
            elapsedClockMs = { 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertEquals(RescuerScanGateResult.Allowed, controller.startScanning())
        controller.onServiceStarted(backgroundScope)
        runCurrent()
        assertEquals(1, scanner.startCount)

        // Etkin döngü sürerken onStartCommand yeniden gelirse throttle kotası yakılmamalı.
        controller.onServiceStarted(backgroundScope)
        runCurrent()
        assertEquals(1, scanner.startCount)
        assertTrue(controller.state.value is RescuerScanState.Scanning)

        controller.stopScanning()
    }

    @Test
    fun unexpectedServiceDestroyClearsScanningStateButPreservesBlockedError() = runTest {
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val controller = RescuerScanController(
            probe = { grantedFacts() },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 1_000L }),
            elapsedClockMs = { 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
        )

        assertEquals(RescuerScanGateResult.Allowed, controller.startScanning())
        controller.onServiceStarted(backgroundScope)
        runCurrent()
        assertTrue(controller.state.value is RescuerScanState.Scanning)

        // Servis OS tarafından öldürülürse UI Scanning durumunda takılı kalmamalı.
        controller.onServiceDestroyed()
        assertFalse(controller.isDesiredActive())
        assertEquals(RescuerScanState.Idle, controller.state.value)

        // Servis kapısı engelleyip onDestroy tetiklendiğinde hata durumu korunmalı.
        controller.onServiceBlocked(RescuerScanError.PERMISSION_MISSING)
        controller.onServiceDestroyed()
        assertEquals(RescuerScanState.Error(RescuerScanError.PERMISSION_MISSING), controller.state.value)
    }

    @Test
    fun sessionRevocationStopsScanningImmediatelyWithoutUi() = runTest {
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val sessionFlow = MutableStateFlow(true)
        val controller = RescuerScanController(
            probe = { grantedFacts() },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { testScheduler.currentTime + 1_000L }),
            elapsedClockMs = { testScheduler.currentTime + 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
            sessionActive = sessionFlow,
        )

        assertEquals(RescuerScanGateResult.Allowed, controller.startScanning())
        controller.onServiceStarted(backgroundScope)
        runCurrent()
        assertTrue(controller.state.value is RescuerScanState.Scanning)

        val firstPacket = SosCodec.encodeManufacturerData(SosPacket(sessionId = 101L, seqNum = 1, batteryPct = 80))
        scanner.emit(SosProtocol.COMPANY_ID, firstPacket, -58)
        runCurrent()
        assertEquals(1, repo.captures.size)

        // Ekran kapalıyken yetki iptali (403 DEVICE_REVOKED / logout -> grant == null):
        // UI kompozisyonu olmasa bile tarama ve ön plan servisi anında durmalı.
        sessionFlow.value = false
        runCurrent()

        assertFalse(controller.isDesiredActive())
        assertEquals(RescuerScanState.Idle, controller.state.value)
        assertTrue(scanner.stopCount >= 1)
        assertEquals(1, host.stopCount)

        // Yetki iptalinden sonra gelen çerçeve asla kaydedilmemeli.
        val afterRevoke = SosCodec.encodeManufacturerData(SosPacket(sessionId = 202L, seqNum = 1, batteryPct = 75))
        scanner.emit(SosProtocol.COMPANY_ID, afterRevoke, -55)
        runCurrent()
        assertEquals(1, repo.captures.size)
    }

    @Test
    fun inactiveOrUnreadableSessionAbortsBeforeStartingScanner() = runTest {
        val host = FakeHost()
        val scanner = FakeScanner()
        val repo = MemoryVictimRepository()
        val controller = RescuerScanController(
            probe = { grantedFacts() },
            host = host,
            scanner = scanner,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 1_000L }),
            elapsedClockMs = { 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
            sessionActive = MutableStateFlow(false),
        )

        assertEquals(RescuerScanGateResult.Allowed, controller.startScanning())
        controller.onServiceStarted(backgroundScope)
        runCurrent()

        assertEquals(0, scanner.startCount)
        assertEquals(1, host.stopCount)
        assertFalse(controller.isDesiredActive())
        assertEquals(RescuerScanState.Idle, controller.state.value)

        // Oturum akışı I/O hatası verirse fail-closed olarak tarama durmalı (çökme yok).
        val host2 = FakeHost()
        val scanner2 = FakeScanner()
        val failingController = RescuerScanController(
            probe = { grantedFacts() },
            host = host2,
            scanner = scanner2,
            processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 1_000L }),
            elapsedClockMs = { 1_000L },
            workerDispatcher = StandardTestDispatcher(testScheduler),
            sessionActive = flow { throw java.io.IOException("store unreadable") },
        )
        assertEquals(RescuerScanGateResult.Allowed, failingController.startScanning())
        failingController.onServiceStarted(backgroundScope)
        runCurrent()

        assertEquals(0, scanner2.startCount)
        assertEquals(1, host2.stopCount)
        assertFalse(failingController.isDesiredActive())
        assertEquals(RescuerScanState.Idle, failingController.state.value)
    }
}
