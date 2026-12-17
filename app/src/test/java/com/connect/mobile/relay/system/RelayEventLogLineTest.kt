package com.connect.mobile.relay.system

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.relay.DropReason
import com.connect.mobile.relay.LocalDropReason
import com.connect.mobile.relay.RelayEngineEvent
import com.connect.mobile.relay.RelayKey
import com.connect.mobile.sos.broadcast.BleFailure
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-102 (S6-3): S6-4 öncesi logcat satırları; yalnızca başlık alanları (T-3.14 kanıtı). */
class RelayEventLogLineTest {
    private val key = RelayKey(sessionId = 0xA1B2C3D4L, seq = 7, segIdx = 0)

    @Test fun rxLinesCarryHeaderFieldsAndReason() {
        assertEquals(
            "relay fwd sid=2712847316 seq=7 seg=0 hop=0 ttl=5 rssi=-60",
            RelayEngineEvent.Forwarded(key, 0, 5, -60).logLine(),
        )
        assertEquals(
            "relay dup sid=2712847316 seq=7 seg=0 hop=1 ttl=4 rssi=-70",
            RelayEngineEvent.Duplicate(key, 1, 4, -70).logLine(),
        )
        assertEquals(
            "relay drop why=parse:MAGIC rssi=-80",
            RelayEngineEvent.Dropped(DropReason.PARSE, null, null, null, -80, RejectReason.MAGIC).logLine(),
        )
        assertEquals(
            "relay drop why=hop_limit sid=2712847316 seq=7 seg=0 hop=3 ttl=2 rssi=-60",
            RelayEngineEvent.Dropped(DropReason.HOP_LIMIT, key, 3, 2, -60).logLine(),
        )
        assertEquals(
            "relay drop why=exp_filter sid=2712847316 seq=7 seg=0 hop=2 ttl=3 rssi=-60",
            RelayEngineEvent.Dropped(null, key, 2, 3, -60, local = LocalDropReason.HOP_FILTER).logLine(),
        )
        assertEquals(
            "relay drop why=internal_error rssi=-60",
            RelayEngineEvent.Dropped(null, null, null, null, -60, local = LocalDropReason.INTERNAL_ERROR).logLine(),
        )
    }

    @Test fun cycleTxAndFailureLines() {
        assertEquals("relay cycle sid=2712847316 seq=7 seg=0 hop=1 ttl=4", RelayEngineEvent.CycleStarted(key, 1, 4).logLine())
        assertEquals(
            "relay tx sid=2712847316 seq=7 seg=0 n=2 gen=9 air=true",
            RelayEngineEvent.Transmitted(key, 2, 9, true).logLine(),
        )
        assertEquals("relay replaced sid=1 seg=0 old=7 new=8", RelayEngineEvent.Replaced(1L, 0, 7, 8).logLine())
        assertEquals(
            "relay adv_error failure=Watchdog fatal=false sid=2712847316 seq=7 n=1",
            RelayEngineEvent.AdvertiserFailed(BleFailure.Watchdog, false, key, 1).logLine(),
        )
        assertEquals("relay scan_error code=2 fatal=true", RelayEngineEvent.ScannerFailed(2, true).logLine())
    }
}
