package com.connect.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.connect.mobile.data.db.dao.FieldNoteDao
import com.connect.mobile.data.db.dao.VictimDao
import com.connect.mobile.data.db.entity.DiscoveredVictimEntity
import com.connect.mobile.data.db.entity.FieldNoteEntity
import com.connect.mobile.data.db.entity.VictimObservationEntity
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * OSP-85 (E8): SQLCipher ile şifrelenmiş yerel veritabanı.
 *
 * exportSchema = true: şema JSON'u app/schemas/ altına yazılır ve repoya girer; migration yazmak ve test etmek
 * için eski şemaya ihtiyaç var. Sürüm 2 (OSP-106: `last_direct_seen_at`); geçişler [Migrations]'ta, yıkıcı geri
 * dönüş yok.
 *
 * Yabancı anahtar zorlaması: entity'lerde ForeignKey tanımlı olduğu için Room her bağlantı açılışında
 * `PRAGMA foreign_keys = ON` çalıştırır (cihaz testi doğrular); CASCADE silme buna dayanır.
 */
@Database(
    entities = [DiscoveredVictimEntity::class, VictimObservationEntity::class, FieldNoteEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class ConnectDatabase : RoomDatabase() {
    abstract fun victimDao(): VictimDao
    abstract fun fieldNoteDao(): FieldNoteDao

    companion object {
        /** -> databases/connect_local.db (+ -wal / -shm / -journal). allowBackup=false: yedeğe girmez. */
        const val NAME = "connect_local.db"

        /**
         * Room'u SQLCipher fabrikasıyla kurar ve bağlantıyı HEMEN açar (şema oluşturma, yanlış anahtar
         * hatası burada, IO iş parçacığında ortaya çıksın; ilk UI sorgusunda değil). Ana iş parçacığında
         * çağrılmamalıdır.
         *
         * [passphrase] fabrikaya referans olarak verilir ve SQLCipher bunu DB açık kaldıkça yeni bağlantılar
         * (WAL okuyucuları) için kullanır; bu yüzden burada silinmez. DB kapatıldıktan sonra
         * [EncryptedDbOpener] siler.
         */
        fun openEncrypted(context: Context, name: String, passphrase: ByteArray): ConnectDatabase {
            loadSqlCipher()
            val db = Room.databaseBuilder(context.applicationContext, ConnectDatabase::class.java, name)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(*Migrations.ALL)
                .build()
            try {
                db.openHelper.writableDatabase
            } catch (e: Throwable) {
                db.close()
                throw e
            }
            return db
        }

        /** SQLCipher yerel kütüphanesi süreç başına bir kez yüklenir (tekrar çağrı zararsızdır). */
        @Volatile private var sqlCipherLoaded = false

        private fun loadSqlCipher() {
            if (sqlCipherLoaded) return
            synchronized(this) {
                if (!sqlCipherLoaded) {
                    System.loadLibrary("sqlcipher")
                    sqlCipherLoaded = true
                }
            }
        }
    }
}
