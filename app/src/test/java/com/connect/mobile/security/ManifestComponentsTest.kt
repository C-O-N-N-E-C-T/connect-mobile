package com.connect.mobile.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * OSP-84 (#1, K7): ortak manifestin statik denetimi. İzin ve bileşen tanımları bu PR'da tek seferde
 * eklendi; kazara silinmeleri veya fazladan hassas izin eklenmesi burada yakalanır. Dosya yolu app/
 * dizinine görelidir (NetworkSecurityConfigTest ile aynı desen).
 */
class ManifestComponentsTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private val doc = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))

    private fun elements(tag: String): List<Element> {
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.attr(name: String): String? = getAttributeNS(androidNs, name).ifEmpty { null }

    private val permissions: Map<String, Element> by lazy {
        elements("uses-permission").associateBy { requireNotNull(it.attr("name")) }
    }

    private fun component(tag: String, name: String): Element =
        elements(tag).firstOrNull { it.attr("name") == name } ?: throw AssertionError("$tag $name manifestte yok")

    @Test fun sprint5PermissionsAreDeclared() {
        val required = listOf(
            "INTERNET", "ACCESS_NETWORK_STATE", "RECEIVE_BOOT_COMPLETED",
            "BLUETOOTH_SCAN", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT", "BLUETOOTH", "BLUETOOTH_ADMIN",
            "ACCESS_FINE_LOCATION", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_CONNECTED_DEVICE",
            "POST_NOTIFICATIONS", "WAKE_LOCK", "USE_FULL_SCREEN_INTENT",
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "VIBRATE",
        ).map { "android.permission.$it" }
        val missing = required.filterNot { it in permissions }
        assertTrue("eksik izinler: $missing", missing.isEmpty())
    }

    @Test fun forbiddenPermissionsAreAbsent() {
        // Sprint 5 kapsamı dışı veya gereksiz hassas izinler (arka plan konumu, mikrofon E7'de vb.).
        val forbidden = listOf(
            "ACCESS_BACKGROUND_LOCATION", "FOREGROUND_SERVICE_LOCATION", "SCHEDULE_EXACT_ALARM",
            "HIGH_SAMPLING_RATE_SENSORS", "RECORD_AUDIO", "ACCESS_COARSE_LOCATION",
        ).map { "android.permission.$it" }
        val present = forbidden.filter { it in permissions }
        assertTrue("yasak izinler: $present", present.isEmpty())
    }

    @Test fun scanDoesNotDeriveLocationAndLegacyPermissionsAreCapped() {
        assertEquals("neverForLocation", permissions.getValue("android.permission.BLUETOOTH_SCAN").attr("usesPermissionFlags"))
        for (legacy in listOf("BLUETOOTH", "BLUETOOTH_ADMIN", "ACCESS_FINE_LOCATION")) {
            assertEquals(legacy, "30", permissions.getValue("android.permission.$legacy").attr("maxSdkVersion"))
        }
    }

    @Test fun bluetoothLeIsOptionalFeature() {
        val feature = elements("uses-feature").first { it.attr("name") == "android.hardware.bluetooth_le" }
        assertEquals("false", feature.attr("required"))
    }

    @Test fun foregroundServicesArePrivateConnectedDeviceServices() {
        for (name in listOf(".sos.service.VictimSosService", ".rescuer.scan.RescuerScanService", ".relay.system.RelayService")) {
            val s = component("service", name)
            assertEquals(name, "false", s.attr("exported"))
            assertEquals(name, "connectedDevice", s.attr("foregroundServiceType"))
        }
    }

    @Test fun notificationListenerIsBoundOnlyBySystem() {
        val s = component("service", ".sos.trigger.EarthquakeNotificationListener")
        assertEquals("false", s.attr("exported"))
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", s.attr("permission"))
        assertEquals("@string/sos_notification_listener_label", s.attr("label"))
        val actions = s.getElementsByTagName("action")
        assertEquals(1, actions.length)
        assertEquals(
            "android.service.notification.NotificationListenerService",
            (actions.item(0) as Element).getAttributeNS(androidNs, "name"),
        )
    }

    @Test fun sosAlertActivityShowsOverLockScreenAndIsPrivate() {
        val a = component("activity", ".ui.sos.SosAlertActivity")
        assertEquals("false", a.attr("exported"))
        assertEquals("true", a.attr("showWhenLocked"))
        assertEquals("true", a.attr("turnScreenOn"))
        assertEquals("true", a.attr("excludeFromRecents"))
        assertEquals("", a.getAttributeNS(androidNs, "taskAffinity"))
        assertTrue(a.hasAttributeNS(androidNs, "taskAffinity"))
        assertEquals("singleTop", a.attr("launchMode"))
        // Uygulama dışından açılabilen tek bileşen launcher Activity'si olmalı.
        val exported = (elements("activity") + elements("service") + elements("receiver"))
            .filter { it.attr("exported") == "true" }
            .map { it.attr("name") }
        assertEquals(listOf(".MainActivity"), exported)
        assertFalse(exported.contains(".ui.sos.SosAlertActivity"))
    }

    /**
     * OSP-85: WorkManager isteğe bağlı başlatılır (ConnectApplication = Configuration.Provider). Otomatik
     * başlatıcı geri gelirse WorkManager iki kez yapılandırılmaya çalışılır ve kendi fabrikamız devre dışı
     * kalır; bu yüzden kaldırma girdisi korunmalı. Sağlayıcı dışa açık olmamalı.
     */
    @Test fun workManagerAutoInitializerIsRemoved() {
        val toolsNs = "http://schemas.android.com/tools"
        val provider = component("provider", "androidx.startup.InitializationProvider")
        assertEquals("false", provider.attr("exported"))
        val metas = provider.getElementsByTagName("meta-data")
        val wm = (0 until metas.length).map { metas.item(it) as Element }
            .single { it.attr("name") == "androidx.work.WorkManagerInitializer" }
        assertEquals("remove", wm.getAttributeNS(toolsNs, "node"))
    }

    /**
     * OSP-90: Android 11+ imza doğrulaması için `<queries>` bloğu yalnızca 4 doğrulanmış resmi
     * paketi içermeli; `QUERY_ALL_PACKAGES` izni asla eklenmemelidir.
     */
    @Test fun queriesBlockIsRestrictedToVerifiedEarthquakePackages() {
        assertFalse("QUERY_ALL_PACKAGES eklenmemeli", "android.permission.QUERY_ALL_PACKAGES" in permissions)
        val queriesNodes = elements("queries")
        assertEquals(1, queriesNodes.size)
        val pkgNodes = queriesNodes.single().getElementsByTagName("package")
        val queried = (0 until pkgNodes.length)
            .map { requireNotNull((pkgNodes.item(it) as Element).attr("name")) }
            .toSet()
        assertEquals(
            setOf(
                "tr.gov.icisleri.afad",
                "com.afad.deprembilgisistemi",
                "edu.boun.rasathane",
                "com.google.android.gms",
            ),
            queried,
        )
    }
}
