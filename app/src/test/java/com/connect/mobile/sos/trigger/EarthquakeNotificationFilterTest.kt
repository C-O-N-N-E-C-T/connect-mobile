package com.connect.mobile.sos.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * OSP-90 (`FR-V-07`, `AC-22`): Katı beyaz listeli, imza doğrulamalı resmi deprem bildirimi
 * süzgeci ve davranışsal gizlilik testleri.
 */
class EarthquakeNotificationFilterTest {

    @Test
    fun officialAgencyPackagesTriggerWhenSignatureVerified() {
        val filter = EarthquakeNotificationFilter(
            allowDebugShellTrigger = false,
            packageVerifier = NotificationPackageVerifier { true },
        )
        val packages = listOf(
            "tr.gov.icisleri.afad",
            "com.afad.deprembilgisistemi",
            "edu.boun.rasathane",
        )

        packages.forEachIndexed { index, pkg ->
            assertTrue("$pkg aday olmalı", filter.isCandidatePackage(pkg))
            val result = filter.evaluate(
                NotificationMetadata(packageName = pkg, key = "k-$index"),
                elapsedNowMs = 1_000L + index,
            )
            assertEquals(
                NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
                result,
            )
        }
    }

    @Test
    fun spoofedOrUnverifiedSignatureIsRejectedEvenForWhitelistedPackages() {
        val checkedPackages = mutableListOf<String>()
        val rejectingFilter = EarthquakeNotificationFilter(
            allowDebugShellTrigger = false,
            packageVerifier = NotificationPackageVerifier { pkg ->
                checkedPackages += pkg
                false
            },
        )

        for (pkg in listOf("tr.gov.icisleri.afad", "com.afad.deprembilgisistemi", "edu.boun.rasathane")) {
            val res = rejectingFilter.evaluate(
                NotificationMetadata(packageName = pkg, key = "forged-$pkg"),
                elapsedNowMs = 1_000L,
            )
            assertEquals("Sahte imzalı $pkg reddedilmeli", NotificationFilterResult.Ignored, res)
        }

        val gmsRes = rejectingFilter.evaluate(
            NotificationMetadata(
                packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                channelId = "eew_alert_v2",
                key = "forged-gms",
            ),
            elapsedNowMs = 2_000L,
        )
        assertEquals("Sistem bayrağı olmayan sahte GMS reddedilmeli", NotificationFilterResult.Ignored, gmsRes)
        assertEquals(
            listOf(
                "tr.gov.icisleri.afad",
                "com.afad.deprembilgisistemi",
                "edu.boun.rasathane",
                "com.google.android.gms",
            ),
            checkedPackages,
        )
    }

    @Test
    fun nonEarthquakeGmsChannelsNeverInvokePackageVerifier() {
        var verifierCalls = 0
        val filter = EarthquakeNotificationFilter(
            allowDebugShellTrigger = false,
            packageVerifier = NotificationPackageVerifier {
                verifierCalls++
                true
            },
        )

        val res = filter.evaluate(
            NotificationMetadata(
                packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                channelId = "backup_status",
                key = "gms-other",
            ),
            elapsedNowMs = 1_000L,
        )
        assertEquals(NotificationFilterResult.Ignored, res)
        assertEquals("Deprem kanalı dışındaki GMS bildirimlerinde PackageManager çağrılmamalı", 0, verifierCalls)
    }

    @Test
    fun gmsTriggersOnlyOnExactVerifiedEarthquakeChannels() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            // HONOR DNY-NX9 (Android 16) cihazında canlı doğrulanan yalnızca 2 birebir kanal kabul edilir
            val acceptedChannels = listOf(
                "eew_alert_v2",
                "eew_notification_v2",
            )
            acceptedChannels.forEachIndexed { i, channel ->
                val result = filter.evaluate(
                    NotificationMetadata(
                        packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                        channelId = channel,
                        key = "gms-ok-$i",
                    ),
                    elapsedNowMs = 1_000L + i,
                )
                assertEquals(
                    "$channel kabul edilmeliydi",
                    NotificationFilterResult.Accepted(NotificationTriggerMatch.GMS_EARTHQUAKE_ALERT),
                    result,
                )
            }

            // Sessiz `eew_update`, alt-string içeren gevşek adlar ve diğer GMS kanalları reddedilmeli
            val ignoredChannels = listOf(
                "eew_update",
                "EEW_ALERT_V2",
                "eew_alert_v2_extra",
                "earthquake_alerts",
                "ANDROID_EEW_CHANNEL",
                "SEISMIC_WARNING",
                "com.google.android.gms.location.quake.ealert",
                "QUAKE_TAKE_ACTION",
                "location_updates",
                "backup_status",
                "",
                null,
            )
            ignoredChannels.forEachIndexed { i, channel ->
                val result = filter.evaluate(
                    NotificationMetadata(
                        packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                        channelId = channel,
                        key = "gms-no-$i",
                    ),
                    elapsedNowMs = 2_000L + i,
                )
                assertEquals("$channel reddedilmeliydi", NotificationFilterResult.Ignored, result)
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun nonWhitelistedAndRemovedInvalidPackagesAreRejected() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = true)
        val rejected = listOf(
            "io.crossplatform.afad.deprem", // Play Store'da olmayan eski/hatalı paket adı reddedilmeli
            "com.whatsapp",
            "com.google.android.gm",
            "tr.gov.icisleri.afad.fake",
            "com.afad.unofficial",
            "",
        )

        for (pkg in rejected) {
            assertFalse("$pkg reddedilmeli", filter.isCandidatePackage(pkg))
            val res = filter.evaluate(NotificationMetadata(packageName = pkg, channelId = "earthquake"), 1_000L)
            assertEquals(NotificationFilterResult.Ignored, res)
        }
    }

    @Test
    fun officialSigningDigestsDecodeTo32BytesAndRejectInvalidHex() {
        assertEquals(3, EarthquakeNotificationFilter.OFFICIAL_SIGNING_SHA256_HEX.size)
        for ((pkg, hex) in EarthquakeNotificationFilter.OFFICIAL_SIGNING_SHA256_HEX) {
            val bytes = EarthquakeNotificationFilter.sha256HexToBytes(hex)
            assertEquals("$pkg SHA-256 32 bayt olmalı", 32, bytes.size)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EarthquakeNotificationFilter.sha256HexToBytes("abcd")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EarthquakeNotificationFilter.sha256HexToBytes("z".repeat(64))
        }
    }

    @Test
    fun debugShellTriggerRequiresDebugFlagAndExactTag() {
        val releaseFilter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)
        assertFalse(releaseFilter.isCandidatePackage(EarthquakeNotificationFilter.DEBUG_SHELL_PACKAGE))
        assertEquals(
            NotificationFilterResult.Ignored,
            releaseFilter.evaluate(
                NotificationMetadata(
                    packageName = EarthquakeNotificationFilter.DEBUG_SHELL_PACKAGE,
                    tag = EarthquakeNotificationFilter.DEBUG_TEST_TAG,
                ),
                elapsedNowMs = 1_000L,
            ),
        )

        val debugFilter = EarthquakeNotificationFilter(allowDebugShellTrigger = true)
        assertEquals(
            NotificationFilterResult.Ignored,
            debugFilter.evaluate(
                NotificationMetadata(
                    packageName = EarthquakeNotificationFilter.DEBUG_SHELL_PACKAGE,
                    tag = "other_shell_tag",
                ),
                elapsedNowMs = 1_000L,
            ),
        )
        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.DEBUG_SHELL_TEST),
            debugFilter.evaluate(
                NotificationMetadata(
                    packageName = EarthquakeNotificationFilter.DEBUG_SHELL_PACKAGE,
                    tag = EarthquakeNotificationFilter.DEBUG_TEST_TAG,
                    key = "shell-1",
                ),
                elapsedNowMs = 1_500L,
            ),
        )
    }

    @Test
    fun ongoingAndGroupSummaryNotificationsAreIgnored() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)

        assertEquals(
            NotificationFilterResult.Ignored,
            filter.evaluate(
                NotificationMetadata(
                    packageName = "tr.gov.icisleri.afad",
                    isOngoing = true,
                    key = "ongoing",
                ),
                elapsedNowMs = 1_000L,
            ),
        )
        assertEquals(
            NotificationFilterResult.Ignored,
            filter.evaluate(
                NotificationMetadata(
                    packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                    channelId = "eew_alert_v2",
                    isGroupSummary = true,
                    key = "summary",
                ),
                elapsedNowMs = 1_000L,
            ),
        )
    }

    @Test
    fun duplicateNotificationKeyIsSuppressedWithinDedupWindow() {
        val filter = EarthquakeNotificationFilter(dedupWindowMs = 30_000L)
        val meta = NotificationMetadata(packageName = "com.afad.deprembilgisistemi", key = "0|afad|1")

        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
            filter.evaluate(meta, elapsedNowMs = 10_000L),
        )
        assertEquals(
            NotificationFilterResult.Ignored,
            filter.evaluate(meta, elapsedNowMs = 25_000L),
        )
        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
            filter.evaluate(meta, elapsedNowMs = 40_000L),
        )
    }

    @Test
    fun dispatchNeverLogsNonWhitelistedNotificationsOrMetadataSecrets() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)
        val logs = mutableListOf<String>()
        var triggerCount = 0

        val ignoredResult = filter.dispatch(
            meta = NotificationMetadata(
                packageName = "com.whatsapp",
                channelId = "direct_chat_secret_channel",
                tag = "private-otp-tag",
                key = "0|com.whatsapp|99|secret-conversation-id",
            ),
            elapsedNowMs = 1_000L,
            onLog = { logs += it },
            onTrigger = { triggerCount++ },
        )
        assertEquals(NotificationFilterResult.Ignored, ignoredResult)
        assertTrue("Beyaz liste dışı bildirim hiç loglanmamalı: $logs", logs.isEmpty())
        assertEquals(0, triggerCount)

        val acceptedResult = filter.dispatch(
            meta = NotificationMetadata(
                packageName = "com.afad.deprembilgisistemi",
                channelId = "high_importance_channel",
                tag = "afad-tag-42",
                key = "0|com.afad.deprembilgisistemi|42|unique-key",
            ),
            elapsedNowMs = 2_000L,
            onLog = { logs += it },
            onTrigger = { triggerCount++ },
        )
        assertEquals(NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY), acceptedResult)
        assertEquals(1, triggerCount)
        assertEquals(listOf("OSP-90 notification trigger accepted: OFFICIAL_AGENCY"), logs)

        val joined = logs.joinToString("\n")
        assertFalse(joined.contains("com.afad.deprembilgisistemi"))
        assertFalse(joined.contains("high_importance_channel"))
        assertFalse(joined.contains("afad-tag-42"))
        assertFalse(joined.contains("unique-key"))
    }
}
