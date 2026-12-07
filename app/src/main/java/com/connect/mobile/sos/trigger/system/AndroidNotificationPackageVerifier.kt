package com.connect.mobile.sos.trigger.system

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.connect.mobile.sos.trigger.EarthquakeNotificationFilter
import com.connect.mobile.sos.trigger.NotificationPackageVerifier
import java.security.MessageDigest

/**
 * OSP-90 (`FR-V-07`, `NFR-SEC-03`): Beyaz listeli resmi deprem uygulamalarının APK imzasını
 * (SHA-256) ve `com.google.android.gms` için sistem uygulaması bayrağını doğrulayan Android
 * gerçekleştirimi (`minSdk = 26` uyumlu).
 *
 * - `API >= 28` (Android 9+): `PackageManager.hasSigningCertificate(..., CERT_INPUT_SHA256)`
 *   kullanır (APK Signature Scheme v3 anahtar rotasyon zincirini otomatik destekler; Android 11+
 *   görünürlüğü `AndroidManifest.xml` `<queries>` bloğuyla sağlanır).
 * - `API 26–27` (Android 8 / 8.1 yedeği): `GET_SIGNATURES` üzerinden SHA-256 hesaplayıp
 *   `MessageDigest.isEqual` ile sabit-zamanlı karşılaştırma yapar.
 * - Herhangi bir `NameNotFoundException` veya sistem hatasında fail-closed (`false`) döner.
 */
class AndroidNotificationPackageVerifier(
    context: Context,
    expectedSha256Hex: Map<String, String> = EarthquakeNotificationFilter.OFFICIAL_SIGNING_SHA256_HEX,
) : NotificationPackageVerifier {

    private val appContext = context.applicationContext
    private val expectedDigests: Map<String, ByteArray> =
        expectedSha256Hex.mapValues { (_, hex) -> EarthquakeNotificationFilter.sha256HexToBytes(hex) }

    override fun isVerified(packageName: String): Boolean {
        val pm = try {
            appContext.packageManager
        } catch (_: RuntimeException) {
            return false
        } ?: return false

        if (packageName == EarthquakeNotificationFilter.GMS_PACKAGE) {
            return isSystemPackage(pm, packageName)
        }

        val expected = expectedDigests[packageName] ?: return false
        return hasMatchingCertificate(pm, packageName, expected)
    }

    private fun isSystemPackage(pm: PackageManager, packageName: String): Boolean = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        }
        val flags = info.flags
        (flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
            (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    private fun hasMatchingCertificate(
        pm: PackageManager,
        packageName: String,
        expectedSha256: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.hasSigningCertificate(packageName, expectedSha256, PackageManager.CERT_INPUT_SHA256)
        } else {
            verifyLegacySignaturesApi26To27(pm, packageName, expectedSha256)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    @Suppress("DEPRECATION")
    private fun verifyLegacySignaturesApi26To27(
        pm: PackageManager,
        packageName: String,
        expectedSha256: ByteArray,
    ): Boolean {
        val pkgInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        val sigs = pkgInfo.signatures ?: return false
        if (sigs.isEmpty()) return false
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.any { sig ->
            val digest = md.digest(sig.toByteArray())
            MessageDigest.isEqual(digest, expectedSha256)
        }
    }
}
