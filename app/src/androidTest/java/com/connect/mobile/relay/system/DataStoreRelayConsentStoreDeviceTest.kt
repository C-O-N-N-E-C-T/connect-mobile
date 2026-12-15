package com.connect.mobile.relay.system

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.relay.RELAY_CONSENT_VERSION
import com.connect.mobile.relay.RelaySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * OSP-104 (S6-5, T-5.7): aktarıcı onay deposu gerçek DataStore ile, geçici dosyada (cihaz/emülatör gerekir).
 * Uygulamanın gerçek relay_prefs dosyasına dokunmaz. JVM'de değil cihazda: Windows'ta DataStore yeniden
 * adlandırma hatası verir (known-failures.txt).
 */
@RunWith(AndroidJUnit4::class)
class DataStoreRelayConsentStoreDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "osp104-${UUID.randomUUID()}").also { it.mkdirs() }
    private val file = File(dir, "${DataStoreRelayConsentStore.FILE_NAME}.preferences_pb")
    private val jobs = mutableListOf<Job>()

    /** Aynı dosya için aynı anda tek DataStore olmalı; yeniden açmadan önce [closeAll]. */
    private fun open(): DataStoreRelayConsentStore {
        val job = SupervisorJob()
        jobs += job
        return DataStoreRelayConsentStore.create({ file }, scope = CoroutineScope(Dispatchers.IO + job))
    }

    private suspend fun closeAll() {
        jobs.forEach { it.cancelAndJoin() }
        jobs.clear()
    }

    @After fun tearDown() = runBlocking {
        closeAll()
        dir.deleteRecursively()
        Unit
    }

    /** Varsayılan: onay yok, kapalı (AC-08). */
    @Test fun freshStoreHasNoConsentAndIsDisabled() = runBlocking {
        val s = open().settings.first()
        assertEquals(RelaySettings.DEFAULT, s)
        assertFalse(s.hasConsent)
        assertFalse(s.enabled)
    }

    /** T-5.7: onay ve açık bayrak yeniden açılan depoda korunur; geri çekme ikisini de temizler. */
    @Test fun t5_7_consentAndEnabledSurviveRecreation() = runBlocking {
        val first = open()
        first.giveConsent(nowMs = 1_234L)
        first.setEnabled(true)
        closeAll()

        val second = open()
        val restored = second.settings.first()
        assertEquals(RELAY_CONSENT_VERSION, restored.consentVersion)
        assertEquals(1_234L, restored.consentAtMs)
        assertTrue(restored.enabled)
        assertTrue(restored.hasConsent)

        second.withdrawConsent()
        closeAll()

        val third = open().settings.first()
        assertNull(third.consentVersion)
        assertNull(third.consentAtMs)
        assertFalse(third.enabled)
    }

    /** T-5.7: bozuk dosya varsayılanı verir, çökmez; sonra yazma yine çalışır. */
    @Test fun t5_7_corruptedFileFallsBackToDefaults() = runBlocking {
        file.writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x37, 0x42, 0x00, 0x00, 0x01))
        val store = open()
        assertEquals(RelaySettings.DEFAULT, store.settings.first())

        store.giveConsent(nowMs = 5L)
        assertTrue(store.settings.first().hasConsent)
    }

    /** RelayConsentStore sözleşmesi: onay yokken açmak IllegalStateException; kapatmak her zaman serbest. */
    @Test fun enablingWithoutConsentThrows() = runBlocking {
        val store = open()
        assertThrows(IllegalStateException::class.java) { runBlocking { store.setEnabled(true) } }
        assertFalse(store.settings.first().enabled)
        store.setEnabled(false)
        assertFalse(store.settings.first().enabled)
    }
}
