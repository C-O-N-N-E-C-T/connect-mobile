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
 * OSP-90 (`FR-V-07`, `AC-22`): Katı beyaz listeli resmi deprem bildirimi süzgeci (`android.*` yok).
 *
 * Yalnızca doğrulanmış resmi paketleri, `com.google.android.gms` içindeki deprem kanallarını ve
 * debug derlemede `com.android.shell` test etiketini kabul eder; diğer tüm bildirimleri içerik
 * okumadan ve loglamadan reddeder.
 */
class EarthquakeNotificationFilter(
    private val allowDebugShellTrigger: Boolean = false,
    private val dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS,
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
            meta.packageName in OFFICIAL_EARTHQUAKE_PACKAGES -> NotificationTriggerMatch.OFFICIAL_AGENCY
            meta.packageName == GMS_PACKAGE ->
                if (isGmsEarthquakeChannel(meta.channelId)) NotificationTriggerMatch.GMS_EARTHQUAKE_ALERT else null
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

    fun reset() {
        synchronized(lock) {
            recentKeys.clear()
        }
    }

    private fun isGmsEarthquakeChannel(channelId: String?): Boolean {
        val normalized = channelId?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT) ?: return false
        return GMS_EARTHQUAKE_CHANNEL_TOKENS.any { token -> token in normalized }
    }

    companion object {
        val OFFICIAL_EARTHQUAKE_PACKAGES: Set<String> = setOf(
            "tr.gov.icisleri.afad",
            "io.crossplatform.afad.deprem",
            "edu.boun.rasathane",
        )
        const val GMS_PACKAGE = "com.google.android.gms"
        const val DEBUG_SHELL_PACKAGE = "com.android.shell"
        const val DEBUG_TEST_TAG = "connect_test_earthquake"
        const val DEFAULT_DEDUP_WINDOW_MS = 30_000L
        const val DEFAULT_MAX_TRACKED_KEYS = 64

        private val GMS_EARTHQUAKE_CHANNEL_TOKENS = listOf("earthquake", "eew", "seismic")
    }
}
