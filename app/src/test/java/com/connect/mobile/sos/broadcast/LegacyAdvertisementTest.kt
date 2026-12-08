package com.connect.mobile.sos.broadcast

import android.bluetooth.le.AdvertisingSetParameters
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-88 review R11: AndroidBleAdvertiser'ın Builder'lara birebir uyguladığı K1 tanımı. Builder eşlemesinin
 * kendisi (android.jar taslakları) yalnızca cihazda kanıtlanır (§7.2 adım 1 `dumpsys`).
 */
class LegacyAdvertisementTest {
    @Test fun everyPhaseRequestsALegacyNonConnectableNonScannableSetWithoutTxFieldAtHighPower() {
        AdvPhase.entries.forEach { phase ->
            val p = LegacyAdvertisement.parameters(AdvParams(phase, BleSosBroadcaster.TX_POWER_HIGH_DBM))
            assertTrue("$phase", p.legacyMode)
            assertFalse("$phase", p.connectable)
            assertFalse("$phase", p.scannable)
            assertFalse("$phase", p.includeTxPower)
            assertEquals(phase.interval, p.interval)
            assertEquals(AdvertisingSetParameters.TX_POWER_HIGH, p.txPowerLevel)
        }
    }

    @Test fun dataIsOnlyManufacturerDataWithoutNameOrTxPower() {
        val d = LegacyAdvertisement.data(ByteArray(SosProtocol.MANUFACTURER_DATA_SIZE))
        assertEquals(SosProtocol.COMPANY_ID, d.companyId)
        assertFalse(d.includeDeviceName)
        assertFalse(d.includeTxPowerLevel)
    }

    @Test fun realPacketIs24BytesOnAir() {
        val active = SosState.SosActive(sessionId = 1L, seq = 0, startedAtEpochMs = 0L)
        val data = PacketBuilder.build(active, PacketInputs.NO_PROFILE, 50, 0L).manufacturerData
        assertEquals(24, LegacyAdvertisement.data(data).totalBytes())
        assertTrue(LegacyAdvertisement.fits(data))
    }

    /** R4: Flags sayılmaz; 4 + 27 = 31 sığar, 4 + 28 = 32 sığmaz. */
    @Test fun sizeCheckBoundaryIs31Bytes() {
        assertTrue(LegacyAdvertisement.fits(ByteArray(27)))
        assertFalse(LegacyAdvertisement.fits(ByteArray(28)))
        assertEquals(SosProtocol.LEGACY_ADV_MAX_BYTES, LegacyAdvertisement.data(ByteArray(27)).totalBytes())
    }
}
