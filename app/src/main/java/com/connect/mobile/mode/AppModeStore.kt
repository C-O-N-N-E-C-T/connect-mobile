package com.connect.mobile.mode

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * OSP-84 (#1): seçilen modun kalıcı deposu (onaylı karar: mod seçimi uygulama yeniden açılınca korunur).
 * Okuma/yazma hatası IOException olarak yukarı çıkar; karar [com.connect.mobile.ui.AppModeViewModel]'dedir
 * (okunamazsa mod seçimi ekranı, Afetzede erişimi asla engellenmez).
 */
interface AppModeStore {
    /** Kayıtlı mod; hiç seçilmediyse ya da tanınmayan bir değer varsa null. */
    suspend fun read(): AppMode?

    suspend fun write(mode: AppMode)

    /** "Mod değiştir": kaydı siler, sonraki açılış mod seçimiyle başlar. */
    suspend fun clear()
}

/**
 * Düz (şifresiz) DataStore: mod bilgisi kişisel veri veya sır değildir ve Afetzede modu Keystore'a
 * bağımlı olmamalıdır (Keystore bozulsa da afetzede uygulamayı açabilmeli). Dosya
 * files/datastore/connect_app_mode.preferences_pb; yedekleme kuralları uygulama genelinde kapalı.
 */
class DataStoreAppModeStore(private val dataStore: DataStore<Preferences>) : AppModeStore {

    override suspend fun read(): AppMode? {
        val raw = dataStore.data.first()[MODE] ?: return null
        // Eski/bozuk bir değer çökertmesin: tanınmayan ad "seçilmemiş" sayılır.
        return AppMode.entries.firstOrNull { it.name == raw }
    }

    override suspend fun write(mode: AppMode) {
        dataStore.edit { it[MODE] = mode.name }
    }

    override suspend fun clear() {
        dataStore.edit { it.remove(MODE) }
    }

    companion object {
        const val FILE_NAME = "connect_app_mode.preferences_pb"

        internal val MODE = stringPreferencesKey("app_mode")

        /**
         * [produceFile] testlerde geçici dosya verir. Bozuk dosya boş tercihlerle değiştirilir: her
         * açılışta çökmek yerine kullanıcı yeniden mod seçer.
         */
        fun create(
            produceFile: () -> File,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ): DataStoreAppModeStore = DataStoreAppModeStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = produceFile,
            ),
        )
    }
}
