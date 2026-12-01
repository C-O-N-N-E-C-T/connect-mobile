package com.connect.mobile.sos.standby.system

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.standby.CountdownSettings
import com.connect.mobile.sos.standby.PersistedSos
import com.connect.mobile.sos.standby.SosStateStore
import com.connect.mobile.sos.standby.clampCountdownMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * OSP-87 (#4, D4): SOS durumunun düz Preferences DataStore'u (files/datastore/connect_sos_state.preferences_pb).
 * Şifresizdir: sağlık verisi yoktur, sessionId zaten açık yayınlanır ve Keystore hatası geri yüklemeyi asla
 * engellememelidir. Bozuk dosya boş sayılır (→ Off).
 *
 * Aynı dosya [CountdownSettings]'i de taşır (D17): ayar ham yazılır, okurken 30–60 sn'ye kısılır. Arayüzü
 * yoktur; [setCountdownMs] ileride bir ayar ekranı için durur. Denetleyicinin kaydı ayarı taşımaz
 * (`countdownDurationMs = null`); [write] null'da kayıtlı ayara dokunmaz.
 */
class DataStoreSosStateStore(
    produceFile: () -> File,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(io + SupervisorJob()),
) : SosStateStore, CountdownSettings {

    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = produceFile,
    )

    /** Son okunan/yazılan ham ayar; senkron [countdownMs] bunu okur (null → varsayılan). */
    @Volatile private var countdownDurationMs: Long? = null

    /**
     * Okuma deponun kendi kapsamında ayrı bir iş olarak çalışır; çağıran yalnızca [timeoutMs] kadar bekler
     * (dosya açma/okuma çağıran iş parçacığında bloklasa bile süre aşılmaz). Süre dolarsa iş arka planda
     * biter ve DataStore önbelleğini ısıtır; denetleyici sonucu [read] ile alır.
     */
    override fun readBlocking(timeoutMs: Long): PersistedSos? = try {
        val pending = scope.async { read() }
        runBlocking { withTimeoutOrNull(timeoutMs) { pending.await() } }
    } catch (e: CancellationException) {
        null
    } catch (e: Exception) {
        // IOException vb.: okunamayan kayıt Off sayılır (asla istisna atmaz).
        null
    }

    override suspend fun read(): PersistedSos? = parse(dataStore.data.first())

    override suspend fun write(record: PersistedSos) {
        dataStore.edit { p ->
            p[SCHEMA_VERSION] = record.schemaVersion
            p[KIND] = record.kind.name
            p[STANDBY_ENABLED] = record.standbyEnabled
            p.setOrRemove(COUNTDOWN_SOURCE, record.countdownSource?.name)
            p.setOrRemove(COUNTDOWN_DEADLINE, record.countdownDeadlineElapsedMs)
            p.setOrRemove(COUNTDOWN_BOOT, record.countdownBootCount)
            p.setOrRemove(SESSION_ID, record.sessionId)
            p.setOrRemove(SEQ, record.seq)
            p.setOrRemove(STARTED_AT, record.startedAtEpochMs)
            p.setOrRemove(BATTERY_BASELINE, record.batteryExemptBaseline)
            record.countdownDurationMs?.let { p[COUNTDOWN_DURATION] = it }
        }
        record.countdownDurationMs?.let { countdownDurationMs = it }
    }

    /** D17: geri sayım süresi, 30–60 sn'ye kısılmış. */
    override fun countdownMs(): Long = clampCountdownMs(countdownDurationMs)

    /** D17 ayarını yazar (ham; okurken kısılır). OSP-87'de çağıran arayüz yoktur. */
    suspend fun setCountdownMs(ms: Long) {
        dataStore.edit { it[COUNTDOWN_DURATION] = ms }
        countdownDurationMs = ms
    }

    private fun parse(p: Preferences): PersistedSos? {
        countdownDurationMs = p[COUNTDOWN_DURATION]
        val kind = p[KIND]?.let { name -> PersistedSos.Kind.entries.firstOrNull { it.name == name } } ?: return null
        return PersistedSos(
            schemaVersion = p[SCHEMA_VERSION] ?: return null,
            kind = kind,
            standbyEnabled = p[STANDBY_ENABLED] ?: false,
            // Tanınmayan kaynak null olur; geri yükleme bunu bozuk kayıt sayar.
            countdownSource = p[COUNTDOWN_SOURCE]?.let { name -> TriggerSource.entries.firstOrNull { it.name == name } },
            countdownDeadlineElapsedMs = p[COUNTDOWN_DEADLINE],
            countdownBootCount = p[COUNTDOWN_BOOT],
            sessionId = p[SESSION_ID],
            seq = p[SEQ],
            startedAtEpochMs = p[STARTED_AT],
            countdownDurationMs = p[COUNTDOWN_DURATION],
            batteryExemptBaseline = p[BATTERY_BASELINE],
        )
    }

    private fun <T> MutablePreferences.setOrRemove(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else set(key, value)
    }

    companion object {
        /** -> files/datastore/connect_sos_state.preferences_pb */
        const val FILE_NAME = "connect_sos_state"

        private val SCHEMA_VERSION = intPreferencesKey("schema_version")
        private val KIND = stringPreferencesKey("kind")
        private val STANDBY_ENABLED = booleanPreferencesKey("standby_enabled")
        private val COUNTDOWN_SOURCE = stringPreferencesKey("countdown_source")
        private val COUNTDOWN_DEADLINE = longPreferencesKey("countdown_deadline_elapsed_ms")
        private val COUNTDOWN_BOOT = intPreferencesKey("countdown_boot_count")
        private val SESSION_ID = longPreferencesKey("session_id")
        private val SEQ = intPreferencesKey("seq")
        private val STARTED_AT = longPreferencesKey("started_at_epoch_ms")
        private val COUNTDOWN_DURATION = longPreferencesKey("countdown_duration_ms")
        private val BATTERY_BASELINE = booleanPreferencesKey("battery_exempt_baseline")
    }
}
