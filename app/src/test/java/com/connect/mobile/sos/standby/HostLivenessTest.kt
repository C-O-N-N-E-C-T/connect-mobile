package com.connect.mobile.sos.standby

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-87 review L1/L2: servis yaşam durumu. */
class HostLivenessTest {
    @Test fun runningServiceIsReused() {
        val l = HostLiveness()
        l.onCreate()
        assertTrue(l.isRunning())
    }

    /** L1: durdurma istendi, onDestroy henüz gelmedi: "çalışıyor" sayılmaz, host yeniden başlatır. */
    @Test fun pendingStopIsNotReused() {
        val l = HostLiveness()
        val a = l.onCreate()
        l.onStartCommand()
        assertTrue(l.onStopRequested())
        assertFalse(l.isRunning())
        l.onDestroy(a)
        assertFalse(l.isRunning())
    }

    /** L2: startForegroundService sonrası, onStartCommand'dan önce stopService çağrılmaz. */
    @Test fun stopWhileStartPendingDoesNotCallStopService() {
        val l = HostLiveness()
        l.onStartRequested()
        assertFalse(l.onStopRequested())
        // Servis yine de gelir, startForeground'ı çağırır; sonra durdurulabilir.
        l.onCreate()
        l.onStartCommand()
        assertTrue(l.onStopRequested())
    }

    @Test fun newStartCancelsPendingStop() {
        val l = HostLiveness()
        l.onCreate()
        l.onStartCommand()
        l.onStopRequested()
        l.onStartRequested()
        assertTrue(l.isRunning())
    }

    @Test fun failedStartLeavesNoPendingStart() {
        val l = HostLiveness()
        l.onStartRequested()
        l.onStartFailed()
        assertTrue(l.onStopRequested())
    }

    @Test fun processDeathResetsEverything() {
        assertFalse(HostLiveness().isRunning())
    }

    /** Review N9: eski örneğin onDestroy'u, arada istenen yeni başlatmanın bekleme bayrağını silmez. */
    @Test fun oldInstanceDestroyKeepsNewPendingStart() {
        val l = HostLiveness()
        val a = l.onCreate()
        l.onStartCommand()
        assertTrue(l.onStopRequested()) // A için stopService
        l.onStartRequested() // B istendi
        l.onDestroy(a) // A'nın onDestroy'u B'nin onStartCommand'ından önce
        assertFalse("B başlamadan stopService çağrılmamalı (L2)", l.onStopRequested())
    }

    @Test fun oldInstanceDestroyDoesNotHideNewRunningInstance() {
        val l = HostLiveness()
        val a = l.onCreate()
        l.onStartRequested()
        val b = l.onCreate()
        l.onStartCommand()
        l.onDestroy(a)
        assertTrue(l.isRunning())
        l.onDestroy(b)
        assertFalse(l.isRunning())
    }
}
