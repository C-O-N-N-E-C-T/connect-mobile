package com.connect.mobile.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-106 (S6-7, T-7.7, AC-S6-7.5): v1 → v2 geçişi. Room'un MigrationTestHelper'ı app/schemas/ altındaki 1.json ve
 * 2.json ile çalışır; geçişten sonra şemayı 2.json'a karşı doğrular. Şifresiz test veritabanıdır (SQL aynı).
 */
@RunWith(AndroidJUnit4::class)
class ConnectDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ConnectDatabase::class.java,
    )

    /** T-7.7: 2 afetzede, 3 gözlem, 1 not → geçiş + doğrulama → hepsi yerinde, yeni kolon var ve NULL. */
    @Test fun t7_7_migration1To2KeepsRowsAndAddsNullableColumn() {
        helper.createDatabase(DB, 1).use { db ->
            for ((sid, seq) in listOf(0x11L to 3, 0x22L to 5)) {
                db.execSQL(
                    """
                    INSERT INTO discovered_victims (session_id, last_seq_num, seq_first_seen_at, first_seen_at,
                        last_seen_at, headcount, battery_pct, sos_duration_min, baro_pressure, activity_state,
                        consent_mask, blood_type, age_group, gender, allergy_flags, chronic_flags, last_rssi,
                        last_hop_count, sync_status, updated_at)
                    VALUES ($sid, $seq, 1000, 1000, 2000, 2, 60, 4, NULL, 'DETECTED', 1, 3, NULL, NULL, NULL, NULL,
                        -70, 1, 'PENDING', 2000)
                    """.trimIndent(),
                )
            }
            for ((sid, at) in listOf(0x11L to 1000L, 0x11L to 2000L, 0x22L to 1500L)) {
                db.execSQL(
                    "INSERT INTO victim_observations (session_id, seq_num, rssi, hop_count, observed_at, raw_payload, " +
                        "location, sync_status) VALUES ($sid, 1, -70, 1, $at, X'00', NULL, 'PENDING')",
                )
            }
            db.execSQL(
                "INSERT INTO field_notes (id, session_id, note_text, created_at, sync_status) " +
                    "VALUES ('n1', ${0x11L}, 'Kapı sıkışmış', 3000, 'PENDING')",
            )
        }

        helper.runMigrationsAndValidate(DB, 2, true, Migrations.MIGRATION_1_2).use { db ->
            db.query("SELECT COUNT(*) FROM discovered_victims").use { c -> c.moveToFirst(); assertEquals(2, c.getInt(0)) }
            db.query("SELECT COUNT(*) FROM victim_observations").use { c -> c.moveToFirst(); assertEquals(3, c.getInt(0)) }
            db.query("SELECT note_text FROM field_notes").use { c ->
                c.moveToFirst()
                assertEquals("Kapı sıkışmış", c.getString(0))
            }
            db.query(
                "SELECT session_id, last_seq_num, activity_state, blood_type, last_hop_count, last_direct_seen_at " +
                    "FROM discovered_victims ORDER BY session_id",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0x11L, c.getLong(0))
                assertEquals(3, c.getInt(1))
                assertEquals("DETECTED", c.getString(2))
                assertEquals(3, c.getInt(3))
                assertEquals(1, c.getInt(4))
                assertTrue("yeni kolon NULL olmalı", c.isNull(5))
                assertTrue(c.moveToNext())
                assertEquals(5, c.getInt(1))
                assertTrue(c.isNull(5))
            }
        }
    }

    /** Kurucuya kayıtlı geçiş listesi v1 → v2'yi kapsar (yıkıcı geri dönüş yok; ConnectDatabase.openEncrypted). */
    @Test fun allMigrationsCoverEveryVersionStep() {
        assertEquals(listOf(1 to 2), Migrations.ALL.map { it.startVersion to it.endVersion })
    }

    private companion object {
        const val DB = "migration-test"
    }
}
