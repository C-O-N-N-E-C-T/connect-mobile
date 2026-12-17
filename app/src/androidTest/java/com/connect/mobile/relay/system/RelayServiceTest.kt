package com.connect.mobile.relay.system

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.AppContainer
import com.connect.mobile.ConnectApplication
import com.connect.mobile.MainActivity
import com.connect.mobile.readiness.ReadinessPermissions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-102 (S6-3, T-3.13, AC-S6-3.6/3.7): aktarıcı servisinin bildirimi ve yaşam döngüsü, gerçek cihazda.
 * BLE donanımının davranışına bakılmaz (emülatörde motor yalnızca hata olayları üretir); yalnızca 9103 bildirimi
 * ve servisin yok edilmesi denetlenir.
 *
 * İzinler UiAutomation ile verilir ki servis gerçekten startForeground'a ulaşsın (API 34+'da BT izni olmadan
 * connectedDevice ön plan servisi başlamaz). MainActivity açılır: ön plan servisi başlatma ön plandan yapılsın.
 */
@RunWith(AndroidJUnit4::class)
class RelayServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    /** AppContainer, yaşam döngüsü gözlemcisi eklediği için ana iş parçacığında kurulmalı. */
    private val container: AppContainer by lazy {
        var c: AppContainer? = null
        instrumentation.runOnMainSync { c = (context.applicationContext as ConnectApplication).container }
        checkNotNull(c)
    }
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var activity: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val sdk = Build.VERSION.SDK_INT
        val permissions = buildList {
            if (sdk >= ReadinessPermissions.SDK_S) addAll(ReadinessPermissions.BLUETOOTH_RUNTIME)
            else add(ReadinessPermissions.ACCESS_FINE_LOCATION)
            if (sdk >= ReadinessPermissions.SDK_TIRAMISU) add(ReadinessPermissions.POST_NOTIFICATIONS)
        }
        for (p in permissions) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, p)
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        runBlocking { container.relayServiceLauncher.stop() }
        waitUntil("servis kapanmadı") { !RelayService.alive }
        activity?.close()
    }

    @Test fun actionStopRemovesTheNotificationAndDestroysTheService() {
        startAndExpectNotification()

        context.startService(RelayService.intent(context, RelayService.ACTION_STOP))

        waitUntil("bildirim kalktı") { relayNotificationShown().not() }
        waitUntil("servis yok edildi") { !RelayService.alive }
    }

    @Test fun launcherStopRemovesTheNotificationAndDestroysTheService() {
        startAndExpectNotification()

        runBlocking { container.relayServiceLauncher.stop() }

        assertFalse(container.relayRunner.running.value)
        waitUntil("bildirim kalktı") { relayNotificationShown().not() }
        waitUntil("servis yok edildi") { !RelayService.alive }
    }

    /** ACTION_START (başlatıcı üzerinden) → 9103 / relay_service bildirimi görünür, servis yaşıyor. */
    private fun startAndExpectNotification() {
        assertTrue("başlatıcı servisi başlatamadı", container.relayServiceLauncher.start())
        waitUntil("9103 bildirimi relay_service kanalında görünmedi") { relayNotificationShown() }
        assertTrue(RelayService.alive)
        waitUntil("motor çalışmıyor") { container.relayRunner.running.value }
    }

    private fun relayNotificationShown(): Boolean = notifications.activeNotifications.any {
        it.id == RelayNotifications.NOTIFICATION_ID && it.notification.channelId == RelayNotifications.CHANNEL_ID
    }

    private fun waitUntil(message: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError(message)
            SystemClock.sleep(100)
        }
    }
}
