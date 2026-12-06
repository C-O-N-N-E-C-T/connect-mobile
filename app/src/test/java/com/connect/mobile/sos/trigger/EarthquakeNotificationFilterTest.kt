package com.connect.mobile.sos.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * OSP-90 (`FR-V-07`, `AC-22`): Katı beyaz listeli resmi deprem bildirimi süzgeci testleri.
 */
class EarthquakeNotificationFilterTest {

    @Test
    fun officialAgencyPackagesTrigger() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)
        val packages = listOf(
            "tr.gov.icisleri.afad",
            "io.crossplatform.afad.deprem",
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
    fun gmsTriggersOnlyOnEarthquakeChannelsEvenUnderTurkishLocale() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = false)
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            val acceptedChannels = listOf(
                "earthquake_alerts",
                "ANDROID_EEW_CHANNEL",
                "SEISMIC_WARNING",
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

            val ignoredChannels = listOf("location_updates", "backup_status", "", null)
            ignoredChannels.forEachIndexed { i, channel ->
                val result = filter.evaluate(
                    NotificationMetadata(
                        packageName = EarthquakeNotificationFilter.GMS_PACKAGE,
                        channelId = channel,
                        key = "gms-no-$i",
                    ),
                    elapsedNowMs = 2_000L + i,
                )
                assertEquals(NotificationFilterResult.Ignored, result)
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun nonWhitelistedAndSpoofedPackagesAreRejected() {
        val filter = EarthquakeNotificationFilter(allowDebugShellTrigger = true)
        val rejected = listOf(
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
                    channelId = "earthquake_alerts",
                    isGroupSummary = true,
                    key = "summary",
                ),
                elapsedNowMs = 1_000L,
            ),
        )
    }

    @Test
    fun duplicateNotificationKeySuppressedWithinWindowAndBounded() {
        val filter = EarthquakeNotificationFilter(
            allowDebugShellTrigger = false,
            dedupWindowMs = 30_000L,
            maxTrackedKeys = 2,
        )

        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
            filter.evaluate(NotificationMetadata(packageName = "tr.gov.icisleri.afad", key = "k1"), 1_000L),
        )
        assertEquals(
            NotificationFilterResult.Ignored,
            filter.evaluate(NotificationMetadata(packageName = "tr.gov.icisleri.afad", key = "k1"), 15_000L),
        )
        // Farklı key kabul edilir; toplam 2 anahtar sınırı k1'i k3 eklenince çıkarır.
        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
            filter.evaluate(NotificationMetadata(packageName = "tr.gov.icisleri.afad", key = "k2"), 15_000L),
        )
        assertEquals(
            NotificationFilterResult.Accepted(NotificationTriggerMatch.OFFICIAL_AGENCY),
            filter.evaluate(NotificationMetadata(packageName = "tr.gov.icisleri.afad", key = "k1"), 31_000L),
        )
    }
}
