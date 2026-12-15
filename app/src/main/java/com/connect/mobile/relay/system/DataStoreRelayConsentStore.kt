package com.connect.mobile.relay.system

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import com.connect.mobile.relay.RELAY_CONSENT_VERSION
import com.connect.mobile.relay.RelayConsentStore
import com.connect.mobile.relay.RelaySettings
import com.connect.mobile.util.AppLogger
import com.connect.mobile.util.causeChainMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * OSP-104 (S6-5): aktarıcı onayının düz Preferences DataStore'u (files/datastore/relay_prefs.preferences_pb).
 *
 * ŞİFRESİZDİR, bilerek: dosyada kişisel ya da sağlık verisi yoktur; yalnızca onay sürümü, onay zamanı ve
 * anahtar durumu tutulur. Keystore hatası aktarıcı tercihini okunamaz yapmamalıdır.
 *
 * Okuma hatası (bozuk dosya, IO) varsayılanı yayar: onay yok, kapalı (AC-08) ve loglanır; asla çökmez.
 * Bozuk dosya ayrıca boş tercihlerle değiştirilir.
 */
class DataStoreRelayConsentStore(
    private val dataStore: DataStore<Preferences>,
    private val log: AppLogger = AppLogger { },
) : RelayConsentStore {

    override val settings: Flow<RelaySettings> = dataStore.data
        .map(::parse)
        .catch { e ->
            if (e is CancellationException) throw e
            log.debug("relay_prefs okunamadı, varsayılan kullanılıyor: ${e.causeChainMessages()}")
            emit(RelaySettings.DEFAULT)
        }

    override suspend fun giveConsent(nowMs: Long) {
        dataStore.edit {
            it[CONSENT_VERSION] = RELAY_CONSENT_VERSION
            it[CONSENT_AT] = nowMs
            it[ENABLED] = false
        }
    }

    override suspend fun withdrawConsent() {
        dataStore.edit {
            it.remove(CONSENT_VERSION)
            it.remove(CONSENT_AT)
            it[ENABLED] = false
        }
    }

    override suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit {
            // Kontrol yazma işleminin içinde: aynı anda gelen bir geri çekme ile yarış olmaz.
            check(!enabled || it[CONSENT_VERSION] == RELAY_CONSENT_VERSION) { "relay consent missing" }
            it[ENABLED] = enabled
        }
    }

    /** Okunan değer; güncel olmayan onay sürümü de olduğu gibi döner (hasConsent false olur). */
    private fun parse(p: Preferences): RelaySettings = RelaySettings(
        consentVersion = p[CONSENT_VERSION],
        consentAtMs = p[CONSENT_AT],
        enabled = p[ENABLED] ?: false,
    )

    companion object {
        /** -> files/datastore/relay_prefs.preferences_pb */
        const val FILE_NAME = "relay_prefs"

        private val CONSENT_VERSION = intPreferencesKey("consent_version")
        private val CONSENT_AT = longPreferencesKey("consent_at_ms")
        private val ENABLED = booleanPreferencesKey("enabled")

        fun create(
            produceFile: () -> File,
            log: AppLogger = AppLogger { },
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ): DataStoreRelayConsentStore = DataStoreRelayConsentStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = produceFile,
            ),
            log,
        )
    }
}
