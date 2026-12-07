package com.connect.mobile.sos.trigger

import java.util.Locale

/**
 * OSP-90 (`AC-22` gizlilik sınırı): Dinleyicinin okuduğu tek bildirim verisi paket adı, kanal,
 * etiket, anahtar ve bayrak meta verisidir. Bildirim başlığı, metni veya ekstra içerikleri
 * asla bu modele girmez.
 */
data class NotificationMetadata(
    val packageName: String,
    val channelId: String? = null,
    val tag: String? = null,
    val key: String? = null,
    val isOngoing: Boolean = false,
    val isGroupSummary: Boolean = false,
)

enum class NotificationTriggerMatch {
    OFFICIAL_AGENCY,
    GMS_EARTHQUAKE_ALERT,
    DEBUG_SHELL_TEST,
}

sealed interface NotificationFilterResult {
    data class Accepted(val match: NotificationTriggerMatch) : NotificationFilterResult
    data object Ignored : NotificationFilterResult
}

/**
 * OSP-90: Beyaz listeli resmi uygulamaların kriptografik APK imzasını (SHA-256) ve
 * `com.google.android.gms` için sistem uygulaması bayrağını doğrulayan port (`android.*` bağımsız).
 */
fun interface NotificationPackageVerifier {
    fun isVerified(packageName: String): Boolean
}

/**
 * OSP-90 (`FR-V-07`, `AC-22`): Katı beyaz listeli ve imza doğrulamalı resmi deprem bildirimi
 * süzgeci (`android.*` yok).
 *
 * Yalnızca Play Store'da doğrulanmış ve imzası eşleşen resmi paketleri (`tr.gov.icisleri.afad`,
 * `com.afad.deprembilgisistemi`, `edu.boun.rasathane`), sistem uygulaması olan
 * `com.google.android.gms` içindeki aktif deprem uyarı kanallarını (`eew_alert_v2`,
 * `eew_notification_v2` vb.; sessiz `eew_update` hariç) ve debug derlemede `com.android.shell`
 * test etiketini kabul eder; diğer tüm bildirimleri içerik okumadan ve loglamadan reddeder.
 */
class EarthquakeNotificationFilter(
    private val allowDebugShellTrigger: Boolean = false,
    private val dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS,
    private val packageVerifier: NotificationPackageVerifier = NotificationPackageVerifier { true },
) {
    init {
        require(dedupWindowMs >= 0L) { "dedupWindowMs >= 0 olmalı: $dedupWindowMs" }
        require(maxTrackedKeys > 0) { "maxTrackedKeys > 0 olmalı: $maxTrackedKeys" }
    }

    private val lock = Any()
    private val recentKeys = object : LinkedHashMap<String, Long>(maxTrackedKeys, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > maxTrackedKeys
    }

    fun isCandidatePackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName in OFFICIAL_EARTHQUAKE_PACKAGES ||
            packageName == GMS_PACKAGE ||
            (allowDebugShellTrigger && packageName == DEBUG_SHELL_PACKAGE)
    }

    fun evaluate(meta: NotificationMetadata, elapsedNowMs: Long): NotificationFilterResult {
        if (!isCandidatePackage(meta.packageName)) return NotificationFilterResult.Ignored
        if (meta.isOngoing || meta.isGroupSummary) return NotificationFilterResult.Ignored

        val match = when {
            meta.packageName in OFFICIAL_EARTHQUAKE_PACKAGES ->
                if (packageVerifier.isVerified(meta.packageName)) NotificationTriggerMatch.OFFICIAL_AGENCY else null
            meta.packageName == GMS_PACKAGE ->
                if (isGmsEarthquakeChannel(meta.channelId) && packageVerifier.isVerified(meta.packageName)) {
                    NotificationTriggerMatch.GMS_EARTHQUAKE_ALERT
                } else {
                    null
                }
            allowDebugShellTrigger && meta.packageName == DEBUG_SHELL_PACKAGE ->
                if (meta.tag == DEBUG_TEST_TAG) NotificationTriggerMatch.DEBUG_SHELL_TEST else null
            else -> null
        } ?: return NotificationFilterResult.Ignored

        val dedupKey = meta.key?.takeIf { it.isNotBlank() }
            ?: "${meta.packageName}|${meta.channelId.orEmpty()}|${meta.tag.orEmpty()}"

        synchronized(lock) {
            val prev = recentKeys[dedupKey]
            if (prev != null && elapsedNowMs >= prev && (elapsedNowMs - prev) < dedupWindowMs) {
                return NotificationFilterResult.Ignored
            }
            recentKeys[dedupKey] = elapsedNowMs
        }
        return NotificationFilterResult.Accepted(match)
    }

    /**
     * `EarthquakeNotificationListener` için test edilebilir gizlilik sınırı:
     * - Beyaz liste dışı veya elenen bildirimler hiç loglanmaz ve tetik üretmez.
     * - Kabul edilen bildirimde yalnızca sabit enum adı (`match.name`) loglanır; `packageName`,
     *   `channelId`, `tag`, `key` veya bildirim içeriği asla loga yazılmaz.
     */
    fun dispatch(
        meta: NotificationMetadata,
        elapsedNowMs: Long,
        onLog: (String) -> Unit,
        onTrigger: () -> Unit,
    ): NotificationFilterResult {
        val result = evaluate(meta, elapsedNowMs)
        if (result is NotificationFilterResult.Accepted) {
            onLog("OSP-90 notification trigger accepted: ${result.match.name}")
            onTrigger()
        }
        return result
    }

    fun reset() {
        synchronized(lock) {
            recentKeys.clear()
        }
    }

    private fun isGmsEarthquakeChannel(channelId: String?): Boolean {
        val normalized = channelId?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT) ?: return false
        if (GMS_EXCLUDED_CHANNEL_TOKENS.any { excluded -> excluded in normalized }) return false
        return GMS_EARTHQUAKE_CHANNEL_TOKENS.any { token -> token in normalized }
    }

    companion object {
        /**
         * Google Play Store üzerinden kurulmuş gerçek APK'lardan `apksigner verify --print-certs`
         * (Android SDK build-tools 37.0.0, HONOR DNY-NX9 / Android 16) ile doğrulanan SHA-256
         * sertifika özetleri (tümü tek imzacılı APK Signature Scheme v3.0):
         * - `tr.gov.icisleri.afad` (Afad Acil Çağrı v1.2.8)
         * - `com.afad.deprembilgisistemi` (Deprem AFAD v1.0.1)
         * - `edu.boun.rasathane` (Rasathane v1.0.12)
         */
        val OFFICIAL_SIGNING_SHA256_HEX: Map<String, String> = mapOf(
            "tr.gov.icisleri.afad" to "2c838aefface6f2b38ea298172343f5b3536bba1e8c7407250d14a57868507fd",
            "com.afad.deprembilgisistemi" to "dd0505fdd4759c25f4a0e085a869af3c94fa809dfcbb11fb7a52d7a2ea1fef66",
            "edu.boun.rasathane" to "97395bd0bb2b48c44660bd959c13f1453294e6e24371c55ba2c5d78bcc087d16",
        )

        val OFFICIAL_EARTHQUAKE_PACKAGES: Set<String> = OFFICIAL_SIGNING_SHA256_HEX.keys

        const val GMS_PACKAGE = "com.google.android.gms"
        const val DEBUG_SHELL_PACKAGE = "com.android.shell"
        const val DEBUG_TEST_TAG = "connect_test_earthquake"
        const val DEFAULT_DEDUP_WINDOW_MS = 30_000L
        const val DEFAULT_MAX_TRACKED_KEYS = 64

        /**
         * HONOR DNY-NX9 (Android 16) `dumpsys notification --noredact` çıktısında doğrulanan canlı
         * GMS kanalları:
         * - Kabul: `eew_alert_v2` (Deprem Erken Uyarısı), `eew_notification_v2` (Deprem Erken Uyarısı Bildirimi)
         * - Hariç: `eew_update` (Deprem Erken Uyarı Güncellemeleri, mSound=null — sessiz durum güncellemesi)
         */
        private val GMS_EARTHQUAKE_CHANNEL_TOKENS = listOf(
            "earthquake",
            "eew",
            "seismic",
            "ealert",
            "quake",
        )
        private val GMS_EXCLUDED_CHANNEL_TOKENS = listOf(
            "eew_update",
        )

        fun sha256HexToBytes(hex: String): ByteArray {
            require(hex.length == 64) { "SHA-256 hex 64 karakter olmalı: ${hex.length}" }
            return ByteArray(32) { i ->
                val hi = Character.digit(hex[i * 2], 16)
                val lo = Character.digit(hex[i * 2 + 1], 16)
                require(hi >= 0 && lo >= 0) { "Geçersiz hex karakteri (index=${i * 2})" }
                ((hi shl 4) or lo).toByte()
            }
        }
    }
}
