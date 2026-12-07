package com.connect.mobile.sos.trigger

import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.sos.trigger.system.AndroidNotificationPackageVerifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-90 (`FR-V-07`, `NFR-SEC-03`): Gerçek Android cihaz üzerinde `<queries>` paket görünürlüğü,
 * `PackageManager.hasSigningCertificate` (API 28+) / `GET_SIGNATURES` (API 26–27) SHA-256 imza
 * doğrulaması ve `com.google.android.gms` sistem uygulaması kontrolü.
 */
@RunWith(AndroidJUnit4::class)
class AndroidNotificationPackageVerifierTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun googlePlayServicesIsVerifiedAsSystemPackage() {
        val verifier = AndroidNotificationPackageVerifier(context)
        assumeTrue("Cihazda com.google.android.gms kurulu değil", isInstalled(EarthquakeNotificationFilter.GMS_PACKAGE))
        assertTrue(
            "com.google.android.gms sistem uygulaması olarak doğrulanmalı",
            verifier.isVerified(EarthquakeNotificationFilter.GMS_PACKAGE),
        )
    }

    @Test
    fun installedOfficialAppsPassRealDigestAndFailTamperedDigest() {
        val realVerifier = AndroidNotificationPackageVerifier(context)
        val tamperedVerifier = AndroidNotificationPackageVerifier(
            context = context,
            expectedSha256Hex = EarthquakeNotificationFilter.OFFICIAL_EARTHQUAKE_PACKAGES
                .associateWith { "0".repeat(64) },
        )

        val installed = EarthquakeNotificationFilter.OFFICIAL_EARTHQUAKE_PACKAGES.filter(::isInstalled)
        Log.i(TAG, "Installed official earthquake apps on device: $installed")
        assumeTrue("Cihazda resmi AFAD/Kandilli uygulamalarından en az biri kurulu olmalı", installed.isNotEmpty())

        for (pkg in installed) {
            assertTrue("$pkg gerçek Play Store imzasıyla doğrulanmalı", realVerifier.isVerified(pkg))
            assertFalse("$pkg sahte SHA-256 ile reddedilmeli", tamperedVerifier.isVerified(pkg))
        }
    }

    @Test
    fun selfAndUnknownPackagesAreAlwaysRejected() {
        val verifier = AndroidNotificationPackageVerifier(context)
        assertFalse(verifier.isVerified(context.packageName))
        assertFalse(verifier.isVerified("io.crossplatform.afad.deprem"))
        assertFalse(verifier.isVerified("com.nonexistent.fake.earthquake"))
    }

    private fun isInstalled(packageName: String): Boolean = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private companion object {
        const val TAG = "OSP90VerifierTest"
    }
}
