package com.connect.mobile.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room şema geçişleri. Her sürüm artışı burada elle yazılır ve [ConnectDatabase.openEncrypted]'a kaydedilir;
 * yıkıcı geri dönüş (fallbackToDestructiveMigration) KULLANILMAZ: afetzede kayıtları ve saha notları kaybolmamalı.
 * Her şema app/schemas/ altına dışa aktarılır ve repoya girer; cihaz testi ConnectDatabaseMigrationTest doğrular.
 */
object Migrations {

    /**
     * OSP-106 (S6-7, K11): v1 → v2. `discovered_victims.last_direct_seen_at` (nullable, varsayılansız) eklenir.
     * Var olan satırlar aynen kalır; yeni kolon NULL başlar (bu satırlar için henüz doğrudan kopya bilinmiyor).
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `discovered_victims` ADD COLUMN `last_direct_seen_at` INTEGER")
        }
    }

    /** Veritabanı kurucusuna verilen bütün geçişler, sürüm sırasıyla. */
    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
