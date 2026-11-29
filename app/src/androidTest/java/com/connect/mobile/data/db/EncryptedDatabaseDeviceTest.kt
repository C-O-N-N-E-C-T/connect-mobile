package com.connect.mobile.data.db

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.data.crypto.AndroidKeystoreMasterKey
import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.RoomVictimRepository
import com.connect.mobile.data.victims.retention.RetentionPolicy
import com.connect.mobile.data.victims.retention.RetentionPurger
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.google.crypto.tink.integration.android.AndroidKeystore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * OSP-85: gerçek Room + SQLCipher + Android Keystore ile şifreli yerel DB'nin kabul kriterleri.
 *
 * Her test kendi DB adını, anahtar dosyasını ve Keystore alias'ını kullanır; uygulamanın gerçek DB'sine
 * (connect_local.db), anahtar dosyasına ve DB_ALIAS'ına dokunmaz ve sonunda kendini temizler.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "connect_test_osp85_${UUID.randomUUID()}"
    private val dbName = "osp85-test-${UUID.randomUUID()}.db"
    private val dbFile: File = context.getDatabasePath(dbName)
    private val keyFile = File(context.cacheDir, "osp85-${UUID.randomUUID()}.key")
    private val openers = mutableListOf<EncryptedDbOpener<ConnectDatabase>>()
    private val events = mutableListOf<String>()

    /** Testte sabit duvar saati. */
    private var now = 1_800_000_000_000L

    private fun keyProvider() = DbKeyProvider(
        keyFile = keyFile,
        masterKey = AndroidKeystoreMasterKey(alias),
        // Uygulamadaki bağlamayla aynı: gerçek DB dosyasının varlığı.
        encryptedDataExists = { context.getDatabasePath(dbName).exists() },
    )

    private fun opener() = EncryptedDbOpener(
        dbFile = dbFile,
        keyProvider = keyProvider(),
        open = { pass -> ConnectDatabase.openEncrypted(context, dbName, pass) },
        close = { it.close() },
        eventLog = { synchronized(events) { events += it } },
    ).also { openers += it }

    private fun repository(opener: EncryptedDbOpener<ConnectDatabase>) =
        RoomVictimRepository(database = { opener.get() }, nowMs = { now })

    @After fun cleanUp() = runBlocking {
        openers.forEach { it.close() }
        context.deleteDatabase(dbName)
        DbRecovery.databaseFiles(dbFile).forEach { it.delete() }
        keyFile.delete()
        File(keyFile.path + ".tmp").delete()
        if (AndroidKeystore.hasKey(alias)) AndroidKeystore.deleteKey(alias)
    }

    private fun packet(
        sessionId: Long = 0xABCDEF01L,
        seq: Int,
        battery: Int = 50,
        hop: Int = 0,
        health: HealthInfo = HealthInfo.NONE,
    ) = SosPacket(
        sessionId = sessionId,
        seqNum = seq,
        hopCount = hop,
        batteryPct = battery,
        activityState = ActivityState.INCONCLUSIVE,
        health = health,
    )

    private fun raw(p: SosPacket) = SosCodec.encodePayload(p)

    private suspend fun RoomVictimRepository.capture(p: SosPacket, rssi: Int, at: Long) =
        recordCapture(p, rssi, raw(p), at)

    @Test fun databaseFileIsEncryptedAndKeyProviderSeesRealFile() = runBlocking {
        val provider = keyProvider()
        assertFalse(dbFile.exists())
        val opener = EncryptedDbOpener(
            dbFile = dbFile,
            keyProvider = provider,
            open = { pass -> ConnectDatabase.openEncrypted(context, dbName, pass) },
            close = { it.close() },
            eventLog = { events += it },
        ).also { openers += it }
        val repo = repository(opener)
        repo.capture(packet(seq = 1, health = HealthInfo(bloodType = BloodType.AB_NEG)), -60, now)
        repo.addFieldNote(0xABCDEF01L, "PLAINTEXT-NOTE-osp85")
        opener.close()

        assertTrue(dbFile.exists())
        val bytes = dbFile.readBytes()
        assertNotEquals("SQLite format 3\u0000", String(bytes.copyOf(16), Charsets.US_ASCII))
        for (f in DbRecovery.databaseFiles(dbFile).filter { it.exists() }) {
            assertFalse(f.name, String(f.readBytes(), Charsets.ISO_8859_1).contains("PLAINTEXT-NOTE-osp85"))
        }

        // Anahtar dosyası silinirse sağlayıcı DB'yi görür ve sessizce yeni anahtar ÜRETMEZ.
        keyFile.delete()
        try {
            provider.getOrCreateKey()
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            // beklenen: encryptedDataExists gerçek dosyayı gösteriyor
        }
    }

    @Test fun foreignKeysAreEnforced() = runBlocking {
        val opener = opener()
        val db = opener.get()
        db.openHelper.readableDatabase.query("PRAGMA foreign_keys").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        try {
            repository(opener).addFieldNote(sessionId = 42L, text = "afetzede yok")
            fail("expected foreign key violation")
        } catch (e: SQLiteConstraintException) {
            // beklenen
        }
    }

    @Test fun sequenceAwareUpsertNeverLetsOlderOrEqualSeqOverwrite() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        val dao = opener.get().victimDao()
        val id = 0xABCDEF01L
        val t1 = 1_000_000L

        repo.capture(packet(seq = 12, battery = 50, hop = 1), rssi = -70, at = t1)
        // Gecikmeli eski paket (röle): yeni veriyi ezmemeli.
        repo.capture(packet(seq = 10, battery = 90, hop = 3), rssi = -90, at = t1 + 1_000)
        var row = checkNotNull(dao.getById(id))
        assertEquals(12, row.lastSeqNum)
        assertEquals(50, row.batteryPct)
        assertEquals(t1, row.seqFirstSeenAt)
        assertEquals(t1, row.firstSeenAt)
        // Eski seq "son görülme" alanlarını da değiştirmez.
        assertEquals(t1, row.lastSeenAt)
        assertEquals(-70, row.lastRssi)
        assertEquals(1, row.lastHopCount)

        // Eşit seq içeriği ezmez ama "son görülme"yi günceller (afetzede aynı seq'i yayınlıyor).
        repo.capture(packet(seq = 12, battery = 5, hop = 2), rssi = -65, at = t1 + 2_000)
        row = checkNotNull(dao.getById(id))
        assertEquals(12, row.lastSeqNum)
        assertEquals(50, row.batteryPct)
        assertEquals(t1, row.seqFirstSeenAt)
        assertEquals(t1 + 2_000, row.lastSeenAt)
        assertEquals(-65, row.lastRssi)
        assertEquals(2, row.lastHopCount)

        // Daha büyük seq kabul edilir: içerik ve seq_first_seen_at güncellenir, first_seen_at değişmez.
        repo.capture(packet(seq = 13, battery = 40), rssi = -60, at = t1 + 3_000)
        row = checkNotNull(dao.getById(id))
        assertEquals(13, row.lastSeqNum)
        assertEquals(40, row.batteryPct)
        assertEquals(t1 + 3_000, row.seqFirstSeenAt)
        assertEquals(t1, row.firstSeenAt)
        assertEquals(t1 + 3_000, row.lastSeenAt)

        // Eski seq (ve zamanca daha eski) yakalama "son görülme"yi geri almaz.
        repo.capture(packet(seq = 11), rssi = -99, at = t1 - 5_000)
        repo.capture(packet(seq = 11), rssi = -98, at = t1 + 9_000)
        row = checkNotNull(dao.getById(id))
        assertEquals(t1 + 3_000, row.lastSeenAt)
        assertEquals(-60, row.lastRssi)
        assertEquals(t1, row.firstSeenAt)

        // Her yakalama (eski seq dahil) ayrı gözlem satırı.
        val obs = dao.observationsFor(id)
        assertEquals(listOf(12, 10, 12, 13, 11, 11), obs.map { it.seqNum })
        assertEquals(18, obs[1].rawPayload.size)
        assertTrue(raw(packet(seq = 10, battery = 90, hop = 3)).contentEquals(obs[1].rawPayload))
        assertNull(obs[0].location)
    }

    @Test fun newerSeqWithoutConsentClearsHealthColumns() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        val dao = opener.get().victimDao()
        repo.capture(packet(sessionId = 3L, seq = 1, health = HealthInfo(bloodType = BloodType.O_POS, allergies = emptySet())), -50, now)
        assertEquals(BloodType.O_POS.code, checkNotNull(dao.getById(3L)).bloodType)

        // Kullanıcı rızasını geri çekti: yeni seq HealthInfo.NONE → sağlık kolonları NULL olmalı.
        repo.capture(packet(sessionId = 3L, seq = 2, health = HealthInfo.NONE), -50, now + 1)
        val row = checkNotNull(dao.getById(3L))
        assertEquals(0, row.consentMask)
        assertNull(row.bloodType)
        assertNull(row.ageGroup)
        assertNull(row.gender)
        assertNull(row.allergyFlags)
        assertNull(row.chronicFlags)
        opener.get().openHelper.readableDatabase
            .query("SELECT blood_type IS NULL, allergy_flags IS NULL FROM discovered_victims WHERE session_id = 3").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertEquals(1, c.getInt(1))
            }
    }

    @Test fun syncedRowBecomesPendingOnlyWhenNewerSeqArrives() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        val db = opener.get()
        repo.capture(packet(sessionId = 8L, seq = 5), -50, now)
        // Sprint 6 senkronunun yapacağı işaretleme (henüz DAO yöntemi yok).
        db.openHelper.writableDatabase.execSQL("UPDATE discovered_victims SET sync_status = 'SYNCED' WHERE session_id = 8")

        repo.capture(packet(sessionId = 8L, seq = 5), -45, now + 1) // eşit seq: içerik değişmedi
        assertEquals(SyncStatus.SYNCED, checkNotNull(db.victimDao().getById(8L)).syncStatus)
        repo.capture(packet(sessionId = 8L, seq = 4), -45, now + 2) // eski seq
        assertEquals(SyncStatus.SYNCED, checkNotNull(db.victimDao().getById(8L)).syncStatus)

        repo.capture(packet(sessionId = 8L, seq = 6, battery = 20), -45, now + 3) // yeni içerik
        assertEquals(SyncStatus.PENDING, checkNotNull(db.victimDao().getById(8L)).syncStatus)
    }

    @Test fun backgroundModeDoesNotWipeOnLostKey() = runBlocking {
        val first = opener()
        repository(first).capture(packet(sessionId = 5L, seq = 1), -50, now)
        first.close()
        val wrapped = keyFile.readBytes()
        AndroidKeystore.deleteKey(alias)

        val bg = opener()
        try {
            bg.get(EncryptedDbOpener.OpenMode.BACKGROUND)
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            assertEquals(DbKeyUnrecoverableException.Reason.MASTER_KEY_MISSING, e.reason)
        }
        assertTrue(dbFile.exists())
        assertTrue(wrapped.contentEquals(keyFile.readBytes()))
    }

    @Test fun deletingVictimCascadesToObservationsAndNotes() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        val db = opener.get()
        repo.capture(packet(sessionId = 1L, seq = 1), -50, 100L)
        repo.capture(packet(sessionId = 1L, seq = 2), -50, 200L)
        repo.addFieldNote(1L, "not 1")
        repo.capture(packet(sessionId = 2L, seq = 1), -50, 10_000L)
        repo.addFieldNote(2L, "kalan not")

        assertEquals(1, repo.purgeExpiredRecords(cutoffEpochMs = 5_000L))
        assertNull(db.victimDao().getById(1L))
        assertTrue(db.victimDao().observationsFor(1L).isEmpty())
        assertTrue(db.fieldNoteDao().notesFor(1L).isEmpty())
        assertEquals(1, db.victimDao().observationCount())
        assertEquals(listOf("kalan not"), db.fieldNoteDao().notesFor(2L).map { it.noteText })
    }

    @Test fun purgeBoundaryIsExactlyThirtyDays() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        val day = 24L * 60 * 60 * 1000
        val exactly = now - 30 * day
        repo.capture(packet(sessionId = 1L, seq = 1), -50, exactly) // tam 30 gün: kalır
        repo.capture(packet(sessionId = 2L, seq = 1), -50, exactly - 1) // 30 gün + 1 ms: silinir
        repo.capture(packet(sessionId = 3L, seq = 1), -50, now) // yeni: kalır
        // Eski görünen ama yeniden görülmüş afetzede: last_seen_at güncellendiği için kalır.
        repo.capture(packet(sessionId = 4L, seq = 1), -50, exactly - day)
        repo.capture(packet(sessionId = 4L, seq = 1), -50, now - day)

        val purger = RetentionPurger(repo, databaseExists = opener::databaseExists, nowMs = { now })
        assertEquals(1, purger.purgeNow())
        val left = repo.observeVictims().first().map { it.sessionId }.sorted()
        assertEquals(listOf(1L, 3L, 4L), left)
        assertEquals(now - RetentionPolicy.RETENTION_MS, exactly)
    }

    @Test fun multipleFieldNotesSurviveReopen() = runBlocking {
        val first = opener()
        val repo = repository(first)
        repo.capture(packet(sessionId = 7L, seq = 1), -50, now)
        now += 1
        val a = repo.addFieldNote(7L, "  enkaz altında ses var  ")
        now += 1
        val b = repo.addFieldNote(7L, "sol bacak sıkışmış")
        first.close() // uygulama kapandı

        val second = opener() // yeniden başlatma: aynı anahtar dosyası + Keystore anahtarı
        val notes = repository(second).observeFieldNotes(7L).first()
        assertEquals(listOf(a, b), notes.map { it.id })
        assertEquals(listOf("enkaz altında ses var", "sol bacak sıkışmış"), notes.map { it.text })
        assertTrue(events.isEmpty())
    }

    @Test fun observeVictimEmitsUpdates() = runBlocking {
        val opener = opener()
        val repo = repository(opener)
        assertNull(repo.observeVictim(9L).first())
        repo.capture(packet(sessionId = 9L, seq = 3, battery = 33), -40, now)
        val v = withTimeout(5_000) { repo.observeVictim(9L).first { it != null } }
        assertEquals(33, checkNotNull(v).batteryPct)
        assertEquals(1, withTimeout(5_000) { repo.observeVictims().first { it.isNotEmpty() } }.size)
    }

    @Test fun lostKeystoreKeyWipesAndRecreatesDatabase() = runBlocking {
        val first = opener()
        repository(first).capture(packet(sessionId = 5L, seq = 1), -50, now)
        first.close()
        val oldWrapped = keyFile.readBytes()

        // Keystore anahtarı kayboldu (ör. Keystore sıfırlandı): eski DB hiçbir anahtarla açılamaz.
        AndroidKeystore.deleteKey(alias)

        val second = opener()
        val repo = repository(second)
        assertTrue(repo.observeVictims().first().isEmpty())
        assertEquals(2, events.size)
        assertTrue(events[0].contains("DbKeyUnrecoverableException"))
        assertTrue(keyFile.exists())
        assertFalse(oldWrapped.contentEquals(keyFile.readBytes()))

        // Yeni DB de şifreli ve kullanılabilir.
        repo.capture(packet(sessionId = 6L, seq = 1), -50, now)
        assertNotNull(second.get().victimDao().getById(6L))
        second.close()
        assertNotEquals("SQLite format 3\u0000", String(dbFile.readBytes().copyOf(16), Charsets.US_ASCII))
    }
}
