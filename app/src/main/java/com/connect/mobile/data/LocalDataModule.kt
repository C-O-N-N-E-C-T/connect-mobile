package com.connect.mobile.data

import android.content.Context
import android.util.Log
import androidx.work.Configuration
import androidx.work.WorkManager
import com.connect.mobile.BuildConfig
import com.connect.mobile.data.crypto.AndroidKeystoreMasterKey
import com.connect.mobile.data.db.ConnectDatabase
import com.connect.mobile.data.db.DbKeyProvider
import com.connect.mobile.data.db.EncryptedDbOpener
import com.connect.mobile.data.victims.RoomVictimRepository
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.data.victims.retention.LocalDataMaintenance
import com.connect.mobile.data.victims.retention.RetentionPurger
import com.connect.mobile.data.victims.retention.RetentionWork
import com.connect.mobile.data.victims.retention.RetentionWorkerFactory
import com.connect.mobile.util.AppLogger
import java.io.File

/**
 * OSP-85: şifreli yerel veri katmanının elle bağımlılık enjeksiyonu (AppContainer'dan ayrı).
 *
 * Neden ayrı: WorkManager işçiyi arka plan iş parçacığında ve uygulama arayüzü hiç açılmadan (yalnızca
 * iş için başlatılan süreçte) kurabilir. AppContainer ise kurulurken ana iş parçacığı gerektiren
 * ProcessLifecycleOwner gözlemcileri ekler ve ağ izlemeyi başlatır. Bu modül yalnızca tembel nesneler
 * içerir, kurucusu IO yapmaz ve her iş parçacığından güvenle oluşturulabilir.
 */
class LocalDataModule(context: Context, private val log: AppLogger) {
    private val appContext = context.applicationContext

    /** databases/connect_local.db; DbKeyProvider'ın "şifreli veri var mı" sorusunun gerçek cevabı. */
    private val databaseFile: File get() = appContext.getDatabasePath(ConnectDatabase.NAME)

    // OSP-75: SQLCipher parolası; oturum deposundan AYRI dosya (no_backup/connect_db_key.enc).
    // Logout/403/clearAuth bu nesneye erişmez. OSP-85: encryptedDataExists gerçek DB dosyasını gösterir;
    // anahtar dosyası yokken DB varsa sessizce yeni anahtar üretilmez (kurtarma kararı açıcıdadır).
    val dbKeyProvider: DbKeyProvider by lazy {
        DbKeyProvider(
            keyFile = File(appContext.noBackupFilesDir, DbKeyProvider.FILE_NAME),
            masterKey = AndroidKeystoreMasterKey(AndroidKeystoreMasterKey.DB_ALIAS),
            encryptedDataExists = { databaseFile.exists() },
        )
    }

    // OSP-85: DB ilk kullanımda IO iş parçacığında açılır. Kurtarma olayı (anahtar kaybı → DB silindi)
    // release'de de uyarı olarak loglanır; mesajlarda anahtar/kayıt içeriği yoktur. DB ilk kez
    // oluşturulduğunda günlük temizlik işi planlanır (WorkManager'ı ayrıca OSP-87 nöbet öz denetimi başlatır).
    private val databaseOpener: EncryptedDbOpener<ConnectDatabase> by lazy {
        EncryptedDbOpener(
            dbFile = databaseFile,
            keyProvider = dbKeyProvider,
            open = { passphrase -> ConnectDatabase.openEncrypted(appContext, ConnectDatabase.NAME, passphrase) },
            close = { it.close() },
            eventLog = { Log.w(DB_LOG_TAG, it) },
            onDatabaseCreated = ::scheduleRetentionWork,
        )
    }

    /**
     * OSP-85: #6 tarayıcı ve #10 liste ekranı bu arayüzü kullanır. Ön plan modu: kesin anahtar kaybında
     * DB silinip yeniden kurulur (bkz. EncryptedDbOpener).
     */
    val victimRepository: VictimRepository by lazy {
        RoomVictimRepository(database = { databaseOpener.get(EncryptedDbOpener.OpenMode.FOREGROUND) })
    }

    // OSP-85: yalnızca temizlik için arka plan modu: anahtar kurtarılamazsa bile DB SİLİNMEZ (hata yükselir,
    // iş yeniden dener); silme yalnızca ön plandaki kullanıcı akışında yapılır.
    private val backgroundRepository: VictimRepository by lazy {
        RoomVictimRepository(database = { databaseOpener.get(EncryptedDbOpener.OpenMode.BACKGROUND) })
    }

    /** OSP-85: 30 gün temizliği (arka plan modu); DB dosyası yoksa hiçbir şey açmaz/oluşturmaz. */
    val retentionPurger: RetentionPurger by lazy {
        RetentionPurger(backgroundRepository, databaseExists = databaseOpener::databaseExists)
    }

    /** OSP-85: açılış bakımı (süreç başına bir kez); AppContainer.startLocalDataMaintenance çağırır. */
    val maintenance: LocalDataMaintenance by lazy {
        LocalDataMaintenance(
            purge = { retentionPurger.purgeNow() },
            databaseExists = databaseOpener::databaseExists,
            scheduleDaily = ::scheduleRetentionWork,
            log = log,
        )
    }

    /** Günlük temizlik işini KEEP ile kuyruğa alır; WorkManager burada ya da OSP-87 öz denetiminde (isteğe bağlı) başlar. */
    private fun scheduleRetentionWork() {
        RetentionWork.schedule(WorkManager.getInstance(appContext))
    }

    /**
     * OSP-85: WorkManager isteğe bağlı (on-demand) başlatma yapılandırması; ConnectApplication bunu
     * Configuration.Provider olarak verir. Kendi fabrikamız işçiye bağımlılıklarını kurucuyla geçirir.
     */
    val workManagerConfiguration: Configuration by lazy {
        Configuration.Builder()
            .setWorkerFactory(RetentionWorkerFactory(purger = { retentionPurger }, log = log))
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.INFO else Log.ERROR)
            .build()
    }

    private companion object {
        const val DB_LOG_TAG = "CONNECT-DB"
    }
}
