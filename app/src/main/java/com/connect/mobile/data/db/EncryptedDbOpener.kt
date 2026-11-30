package com.connect.mobile.data.db

import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * OSP-85: şifreli DB'yi tembel (ilk kullanımda) ve ana iş parçacığı dışında açan, süreç boyunca tek örnek
 * tutan tutucu. Tip parametresi [T] Room'dan bağımsızdır ki kurtarma mantığı JVM testinde sahte bir
 * "DB" ile sınanabilsin; uygulamada [T] = [ConnectDatabase].
 *
 * Anahtar kurtarma kuralı (kabul kriteri 2). Silme geri dönüşsüzdür, bu yüzden yalnızca KESİN durumda:
 * - Kesin ([DbRecovery.isDefinite]): Keystore'da alias yok, sarılmış anahtar bozuk / AEAD etiketi tutmuyor,
 *   anahtar dosyası yok ama DB var. Eski veri hiçbir anahtarla açılamaz; silmemek uygulamayı kalıcı
 *   olarak kilitlerdi.
 * - Belirsiz (Keystore anahtarı var ama UnrecoverableKeyException / ClassCastException vb.): keystore2 bunu
 *   OTA sonrası veya servis yeniden başlarken geçici olarak da atabilir. Kısa bir beklemeyle bir kez daha
 *   denenir; hâlâ hata varsa ve alias Keystore'da YOKSA kesin sayılır, alias VARSA hiçbir şey silinmez ve
 *   hata yükselir.
 * - Silme yalnızca [OpenMode.FOREGROUND] açılışta (kullanıcı akışı) yapılır. [OpenMode.BACKGROUND]
 *   (temizlik işi, açılış bakımı) kesin durumda bile silmez, hatayı yükseltir; iş daha sonra yeniden dener.
 * - Düz IOException (Keystore meşgul vb.) ve diğer tüm hatalar hiçbir şey SİLMEZ.
 * - Kurtarma tek açılış denemesinde en fazla bir kez yapılır (silme döngüsü yok).
 *
 * TODO(OSP-85 sonrası): anahtar doğru çözülüyor ama SQLCipher DB'yi açamıyorsa ("file is not a database",
 * bozuk DB dosyası) bilerek silinmez ve hata yükselir; uygulama DB'yi kullanamaz. Elle sıfırlama akışı mı
 * otomatik silme mi olacağı ürün kararı bekliyor.
 *
 * Log'a anahtar, parola veya kayıt içeriği yazılmaz; yalnızca istisna sınıfı/nedeni ve sabit İngilizce mesaj.
 */
class EncryptedDbOpener<T : Any>(
    private val dbFile: File,
    private val keyProvider: DbKeyProvider,
    /** Verilen parolayla DB'yi açar (bloklayan çağrı; IO iş parçacığında çalıştırılır). */
    private val open: (passphrase: ByteArray) -> T,
    private val close: (T) -> Unit,
    /** Kurtarma olayı günlüğü; release'de de yazar (hassas veri içermez). */
    private val eventLog: AppLogger,
    /** DB dosyası bu açılışta ilk kez oluşturulduysa çağrılır (ör. günlük temizlik işini planlamak için). */
    private val onDatabaseCreated: () -> Unit = {},
    /** Belirsiz Keystore hatasından sonra tek yeniden denemeden önceki bekleme. */
    private val ambiguousRetryDelayMs: Long = AMBIGUOUS_RETRY_DELAY_MS,
) {
    /** Açılış modu: silmeye izin verilip verilmediği. */
    enum class OpenMode {
        /** Kullanıcı akışı (repository'nin normal açılışı): kesin anahtar kaybında DB silinip yeniden kurulur. */
        FOREGROUND,

        /** Arka plan (temizlik işi, açılış bakımı): asla silmez; kurtarılamaz durumda hata yükselir. */
        BACKGROUND,
    }

    private class Opened<T>(val db: T, val passphrase: ByteArray)

    private val mutex = Mutex()

    @Volatile private var opened: Opened<T>? = null

    /** DB dosyası diskte var mı (açmadan, anahtar üretmeden). Temizlik "DB yoksa hiçbir şey yapma" der. */
    fun databaseExists(): Boolean = dbFile.exists()

    /** Açık DB'yi döndürür; gerekiyorsa açar. Başarısız açılış önbelleğe alınmaz. */
    suspend fun get(mode: OpenMode = OpenMode.FOREGROUND): T {
        opened?.let { return it.db }
        return mutex.withLock {
            opened?.db ?: withContext(Dispatchers.IO) { openWithRecovery(mode) }
        }
    }

    /** DB'yi kapatır ve parolayı bellekten siler. Sonraki [get] yeniden açar (testlerde "yeniden başlatma"). */
    suspend fun close() = mutex.withLock {
        val current = opened ?: return@withLock
        opened = null
        try {
            close(current.db)
        } finally {
            current.passphrase.fill(0)
        }
    }

    private suspend fun openWithRecovery(mode: OpenMode): T {
        val passphrase = obtainPassphrase(mode)
        // Kurtarma silmiş olabilir; "ilk kez oluşturuldu" bilgisi anahtar alındıktan sonra okunur.
        val existedBefore = dbFile.exists()
        val db = try {
            open(passphrase)
        } catch (e: Throwable) {
            passphrase.fill(0)
            throw e
        }
        opened = Opened(db, passphrase)
        if (!existedBefore) {
            try {
                onDatabaseCreated()
            } catch (e: Exception) {
                // Planlama hatası DB açılışını bozmaz; açılış bakımı bir sonraki açılışta yeniden dener.
                eventLog.debug("onDatabaseCreated failed: ${e.javaClass.simpleName}")
            }
        }
        return db
    }

    private suspend fun obtainPassphrase(mode: OpenMode): ByteArray {
        val first = try {
            return keyProvider.sqlCipherPassphrase()
        } catch (e: DbKeyUnrecoverableException) {
            e
        }
        val definite = if (DbRecovery.isDefinite(first)) {
            first
        } else {
            // Belirsiz: keystore2 geçici durumda olabilir. Kısa bekle, bir kez daha dene.
            delay(ambiguousRetryDelayMs)
            val second = try {
                return keyProvider.sqlCipherPassphrase()
            } catch (e: DbKeyUnrecoverableException) {
                e
            }
            if (!DbRecovery.isDefinite(second) && !masterKeyAbsent()) {
                eventLog.debug("encrypted db key unusable but present (${second.reason}); not wiping")
                throw second
            }
            second
        }
        if (mode == OpenMode.BACKGROUND) {
            eventLog.debug("encrypted db key unrecoverable (${definite.reason}); wipe deferred to foreground")
            throw definite
        }
        eventLog.debug("encrypted db key unrecoverable (${definite.javaClass.simpleName}: ${definite.reason}); wiping local db")
        wipe()
        eventLog.debug("encrypted local db wiped; recreating with a new key")
        // İkinci başarısızlık (geçici ya da kalıcı) aynen yükselir: döngü yok.
        return keyProvider.sqlCipherPassphrase()
    }

    /** Alias Keystore'da kesin olarak yok mu. Keystore sorgusu başarısızsa "yok" SAYILMAZ (silme yok). */
    private suspend fun masterKeyAbsent(): Boolean = try {
        !keyProvider.masterKeyExists()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** Önce DB dosyaları, sonra anahtar: arada çökme olursa sonraki açılış yine kurtarılamaz hata görür. */
    private suspend fun wipe() {
        for (f in DbRecovery.databaseFiles(dbFile)) {
            if (f.exists() && !f.delete()) throw IOException("local db file could not be deleted")
        }
        keyProvider.discardAfterUnrecoverable()
    }

    companion object {
        const val AMBIGUOUS_RETRY_DELAY_MS: Long = 300
    }
}

/** OSP-85: kurtarma kararının saf (JVM ile test edilebilir) kısmı. */
object DbRecovery {
    /**
     * Kesin anahtar kaybı mı (silme gerekçesi)? Yalnızca alias yok / sarılmış anahtar bozuk / anahtar dosyası
     * yok ama DB var. "Anahtar var ama kullanılamıyor" belirsizdir: önce yeniden denenir ve hasKey sorulur.
     */
    fun isDefinite(e: DbKeyUnrecoverableException): Boolean =
        e.reason != DbKeyUnrecoverableException.Reason.MASTER_KEY_UNUSABLE

    /** Ana DB dosyası ve SQLite'ın yan dosyaları (WAL, paylaşılan bellek, geri alma günlüğü). */
    fun databaseFiles(dbFile: File): List<File> =
        listOf(dbFile) + listOf("-wal", "-shm", "-journal").map { File(dbFile.path + it) }
}
