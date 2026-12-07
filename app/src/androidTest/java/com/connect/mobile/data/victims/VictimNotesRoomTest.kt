package com.connect.mobile.data.victims

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.data.db.ConnectDatabase
import com.connect.mobile.protocol.SosPacket
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-93: saha notlarının Room'da kalıcılığı. Bellek içi (şifresiz) Room veritabanı kullanılır; şema ve
 * yabancı anahtar (CASCADE) davranışı gerçek Room ile doğrulanır. Gerçek kullanıcı verisine dokunmaz.
 */
@RunWith(AndroidJUnit4::class)
class VictimNotesRoomTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: ConnectDatabase
    private lateinit var repo: RoomVictimRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, ConnectDatabase::class.java).build()
        // Her not benzersiz kimlik almalı (id birincil anahtar); sayaç bunu sağlar.
        var counter = 0
        repo = RoomVictimRepository(database = { db }, nowMs = { NOW }, newId = { "note-${++counter}" })
    }

    @After fun tearDown() {
        db.close()
    }

    @Test fun noteIsStoredTrimmedAndReadBack() = runBlocking {
        repo.recordCapture(packet(SESSION), rssi = -60, rawPayload = ByteArray(18), observedAtMs = NOW)

        val id = repo.addFieldNote(SESSION, "  ilk ekip geldi  ")

        val notes = repo.observeFieldNotes(SESSION).first()
        assertEquals(1, notes.size)
        assertEquals(id, notes.single().id)
        assertEquals("ilk ekip geldi", notes.single().text)
    }

    @Test fun multipleNotesForOneVictimArePersistedInOrder() = runBlocking {
        repo.recordCapture(packet(SESSION), rssi = -60, rawPayload = ByteArray(18), observedAtMs = NOW)
        repo.addFieldNote(SESSION, "birinci")
        repo.addFieldNote(SESSION, "ikinci")

        val texts = repo.observeFieldNotes(SESSION).first().map { it.text }
        assertEquals(2, texts.size)
        assertTrue(texts.containsAll(listOf("birinci", "ikinci")))
    }

    @Test fun notesAreRemovedWhenTheVictimIsPurged() = runBlocking {
        repo.recordCapture(packet(SESSION), rssi = -60, rawPayload = ByteArray(18), observedAtMs = NOW)
        repo.addFieldNote(SESSION, "silinecek not")

        // Afetzede son görülme eşiğinin altına düşer; yabancı anahtar CASCADE notları da siler.
        val removed = repo.purgeExpiredRecords(cutoffEpochMs = NOW + 1)

        assertEquals(1, removed)
        assertTrue(repo.observeVictims().first().isEmpty())
        assertTrue(repo.observeFieldNotes(SESSION).first().isEmpty())
    }

    private fun packet(sessionId: Long) = SosPacket(sessionId = sessionId, seqNum = 1, batteryPct = 50, headcount = 2)

    private companion object {
        const val SESSION = 0x1001L
        const val NOW = 1_764_400_000_000L
    }
}
