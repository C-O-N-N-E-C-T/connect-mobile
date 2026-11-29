package com.connect.mobile.data.db

import com.connect.mobile.data.crypto.FakeMasterKey
import com.connect.mobile.data.crypto.MasterKey
import com.connect.mobile.data.crypto.MasterKeyMissingException
import com.google.crypto.tink.Aead
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.UnrecoverableKeyException

/**
 * OSP-85 (kabul kriteri 2): şifreli DB açıcısının kurtarma kararı. Room/SQLCipher yerine sahte bir "DB"
 * kullanılır; DB dosyaları gerçek geçici dosyalardır. Gerçek SQLCipher ile uçtan uca sınama cihaz
 * testindedir (EncryptedDatabaseDeviceTest).
 */
class EncryptedDbOpenerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Sahte DB: hangi parolayla açıldığını ve kapatılıp kapatılmadığını kaydeder. */
    private class FakeDb(val passphrase: ByteArray) {
        var closed = false
    }

    private class Harness(root: File, val master: FakeMasterKey = FakeMasterKey()) {
        /** Sağlayıcının kullandığı ana anahtar; testler [master]'ı saran hata üreten bir sürüm koyabilir. */
        var keyMaster: MasterKey = master
        var created = 0
        val dbFile = File(File(root, "databases").apply { mkdirs() }, "test.db")
        val keyFile = File(File(root, "no_backup").apply { mkdirs() }, DbKeyProvider.FILE_NAME)
        val logs = mutableListOf<String>()
        val opened = mutableListOf<FakeDb>()
        var openFailure: Exception? = null

        val keyProvider: DbKeyProvider get() = DbKeyProvider(keyFile, keyMaster, encryptedDataExists = { dbFile.exists() })

        fun opener() = EncryptedDbOpener(
            dbFile = dbFile,
            keyProvider = keyProvider,
            open = { pass ->
                openFailure?.let { throw it }
                // Gerçek SQLCipher gibi: açılışta dosya oluşur.
                dbFile.writeBytes(byteArrayOf(1, 2, 3))
                FakeDb(pass).also { opened += it }
            },
            close = { it.closed = true },
            eventLog = { logs += it },
            onDatabaseCreated = { created++ },
            ambiguousRetryDelayMs = 1,
        )

        fun companions() = listOf("-wal", "-shm", "-journal").map { File(dbFile.path + it) }
    }

    private fun harness() = Harness(tmp.newFolder())

    @Test fun firstOpenCreatesKeyAndOpensWithRawKeyPassphrase() = runTest {
        val h = harness()
        val opener = h.opener()
        assertFalse(opener.databaseExists())
        val db = opener.get()
        assertTrue(opener.databaseExists())
        assertTrue(h.keyFile.exists())
        // x'<64 hex>' = 67 bayt.
        assertEquals(67, db.passphrase.size)
        assertEquals('x'.code.toByte(), db.passphrase[0])
        assertTrue(h.logs.isEmpty())
    }

    @Test fun getReturnsSameInstanceAndConcurrentCallsOpenOnce() = runTest {
        val h = harness()
        val opener = h.opener()
        val all = (1..8).map { async { opener.get() } }.awaitAll()
        all.forEach { assertTrue(it === all[0]) }
        assertEquals(1, h.opened.size)
    }

    @Test fun closeWipesPassphraseAndNextGetReopensWithSameKey() = runTest {
        val h = harness()
        val opener = h.opener()
        val first = opener.get()
        val expected = first.passphrase.copyOf()
        opener.close()
        assertTrue(first.closed)
        assertTrue("passphrase must be zeroed after close", first.passphrase.all { it == 0.toByte() })

        val second = opener.get()
        assertTrue(expected.contentEquals(second.passphrase))
        assertEquals(1, h.master.generated)
    }

    @Test fun lostMasterKeyWipesDbFilesAndKeyThenRecreates() = runTest {
        val h = harness()
        val first = h.opener().get()
        val oldPass = first.passphrase.copyOf()
        h.companions().forEach { it.writeText("x") }
        h.master.lose() // Keystore sıfırlandı

        val db = h.opener().get()
        assertFalse(oldPass.contentEquals(db.passphrase))
        assertTrue(h.companions().none { it.exists() })
        assertTrue(h.keyFile.exists())
        assertEquals(1, h.master.deleted)
        assertEquals(2, h.master.generated)
        assertEquals(2, h.logs.size)
        assertTrue(h.logs[0].contains("DbKeyUnrecoverableException"))
        // Log'da anahtar/parola yok.
        val keyHex = String(db.passphrase, Charsets.US_ASCII).removePrefix("x'").removeSuffix("'")
        val oldHex = String(oldPass, Charsets.US_ASCII).removePrefix("x'").removeSuffix("'")
        h.logs.forEach { assertFalse(it.contains(keyHex)); assertFalse(it.contains(oldHex)) }
    }

    @Test fun missingKeyFileWithExistingDbWipesAndRecreates() = runTest {
        val h = harness()
        h.opener().get()
        h.keyFile.delete()

        val db = h.opener().get()
        assertNotNull(db)
        assertTrue(h.keyFile.exists())
        assertEquals(1, h.master.deleted)
        assertEquals(2, h.logs.size)
    }

    @Test fun corruptWrappedKeyWipesAndRecreates() = runTest {
        val h = harness()
        h.opener().get()
        val bytes = h.keyFile.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        h.keyFile.writeBytes(bytes)

        h.opener().get()
        assertEquals(1, h.master.deleted)
        assertEquals(2, h.logs.size)
    }

    @Test fun transientKeystoreFailureDeletesNothing() = runTest {
        val h = harness()
        val pass = h.opener().get().passphrase.copyOf()
        val wrapped = h.keyFile.readBytes()
        h.master.failure = GeneralSecurityException("keystore busy")

        val opener = h.opener()
        try {
            opener.get()
            fail("expected IOException")
        } catch (e: DbKeyUnrecoverableException) {
            fail("transient failure must not be unrecoverable")
        } catch (e: IOException) {
            // beklenen
        }
        assertTrue(h.dbFile.exists())
        assertTrue(wrapped.contentEquals(h.keyFile.readBytes()))
        assertEquals(0, h.master.deleted)
        assertTrue(h.logs.isEmpty())

        // Başarısız açılış önbelleğe alınmadı: hata geçince aynı örnek aynı anahtarla açılır.
        h.master.failure = null
        assertTrue(pass.contentEquals(opener.get().passphrase))
    }

    @Test fun databaseOpenFailureWithValidKeyDeletesNothingAndWipesPassphrase() = runTest {
        val h = harness()
        h.opener().get()
        val wrapped = h.keyFile.readBytes()
        var captured: ByteArray? = null
        val opener = EncryptedDbOpener(
            dbFile = h.dbFile,
            keyProvider = h.keyProvider,
            open = { pass -> captured = pass; throw IllegalStateException("file is not a database") },
            close = { _: FakeDb -> },
            eventLog = { h.logs += it },
        )
        try {
            opener.get()
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            // beklenen
        }
        assertTrue(h.dbFile.exists())
        assertTrue(wrapped.contentEquals(h.keyFile.readBytes()))
        assertEquals(0, h.master.deleted)
        assertTrue(checkNotNull(captured).all { it == 0.toByte() })
    }

    @Test fun recoveryIsAttemptedOnlyOnce() = runTest {
        val h = harness()
        h.opener().get()
        // Kesin kayıp (alias yok) ve yeniden üretim de başarısız: tek silme, döngü yok.
        h.keyMaster = object : MasterKey by h.master {
            override fun getExistingAead(): Aead = throw MasterKeyMissingException("test")
            override fun getOrCreateAead(): Aead = throw UnrecoverableKeyException("still broken")
        }
        try {
            h.opener().get()
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            assertEquals(DbKeyUnrecoverableException.Reason.MASTER_KEY_UNUSABLE, e.reason)
        }
        assertEquals(1, h.master.deleted)
        assertFalse(h.dbFile.exists())
        assertEquals(1, h.opened.size) // yalnızca ilk (kurtarma öncesi) açılış
    }

    /** Belirsiz hata (UnrecoverableKeyException) + alias Keystore'da VAR → hiçbir şey silinmez. */
    @Test fun ambiguousFailureWithKeyPresentDeletesNothing() = runTest {
        val h = harness()
        h.opener().get()
        val wrapped = h.keyFile.readBytes()
        h.master.failure = GeneralSecurityException("wrapped", UnrecoverableKeyException("Failed to obtain information about key"))
        try {
            h.opener().get()
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            assertEquals(DbKeyUnrecoverableException.Reason.MASTER_KEY_UNUSABLE, e.reason)
        }
        assertTrue(h.dbFile.exists())
        assertTrue(wrapped.contentEquals(h.keyFile.readBytes()))
        assertEquals(0, h.master.deleted)
        assertTrue(h.logs.single().contains("not wiping"))
    }

    /** Belirsiz hata kısa beklemeden sonra geçerse normal açılır; silme yok. */
    @Test fun ambiguousFailureThatClearsOnRetryOpensWithSameKey() = runTest {
        val h = harness()
        val pass = h.opener().get().passphrase.copyOf()
        var failures = 1
        h.keyMaster = object : MasterKey by h.master {
            override fun getExistingAead(): Aead {
                if (failures-- > 0) throw ClassCastException("keystore2 restarting")
                return h.master.getExistingAead()
            }
        }
        val db = h.opener().get()
        assertTrue(pass.contentEquals(db.passphrase))
        assertEquals(0, h.master.deleted)
        assertTrue(h.logs.isEmpty())
    }

    /** Belirsiz hata sürüyor ve alias Keystore'da YOK → kesin sayılır, silinip yeniden kurulur. */
    @Test fun ambiguousFailureWithKeyAbsentIsWiped() = runTest {
        val h = harness()
        h.opener().get()
        // Keystore girdisi okunamıyor ve alias görünmüyor; silinip yeniden üretilince düzelir.
        var broken = true
        h.keyMaster = object : MasterKey by h.master {
            override fun getExistingAead(): Aead =
                if (broken) throw UnrecoverableKeyException("entry unreadable") else h.master.getExistingAead()
            override fun hasKey(): Boolean = !broken && h.master.hasKey()
            override fun deleteKey() {
                broken = false
                h.master.deleteKey()
            }
        }
        val db = h.opener().get()
        assertNotNull(db)
        assertEquals(1, h.master.deleted)
        assertEquals(2, h.master.generated)
        assertTrue(h.logs.any { it.contains("wiping") })
    }

    /** Hasar sorgusu (hasKey) da başarısızsa "yok" sayılmaz: silme yok. */
    @Test fun ambiguousFailureWithHasKeyErrorDeletesNothing() = runTest {
        val h = harness()
        h.opener().get()
        h.keyMaster = object : MasterKey by h.master {
            override fun getExistingAead(): Aead = throw UnrecoverableKeyException("entry unreadable")
            override fun hasKey(): Boolean = throw GeneralSecurityException("keystore down")
        }
        try {
            h.opener().get()
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            // beklenen
        }
        assertTrue(h.dbFile.exists())
        assertEquals(0, h.master.deleted)
    }

    /** Arka plan modu (temizlik işi) kesin kayıpta bile silmez; ön plan açılışı siler. */
    @Test fun backgroundModeNeverWipes() = runTest {
        val h = harness()
        h.opener().get()
        val wrapped = h.keyFile.readBytes()
        h.master.lose()

        val opener = h.opener()
        try {
            opener.get(EncryptedDbOpener.OpenMode.BACKGROUND)
            fail("expected DbKeyUnrecoverableException")
        } catch (e: DbKeyUnrecoverableException) {
            assertEquals(DbKeyUnrecoverableException.Reason.MASTER_KEY_MISSING, e.reason)
        }
        assertTrue(h.dbFile.exists())
        assertTrue(wrapped.contentEquals(h.keyFile.readBytes()))
        assertEquals(0, h.master.deleted)
        assertTrue(h.logs.single().contains("deferred"))

        // Aynı açıcı ön planda: silinip yeniden kurulur.
        assertNotNull(opener.get(EncryptedDbOpener.OpenMode.FOREGROUND))
        assertEquals(1, h.master.deleted)
    }

    @Test fun onDatabaseCreatedRunsOnlyWhenFileIsNew() = runTest {
        val h = harness()
        val first = h.opener()
        first.get()
        assertEquals(1, h.created)
        first.close()
        h.opener().get() // yeniden açılış: dosya zaten var
        assertEquals(1, h.created)
        h.master.lose()
        h.opener().get() // kesin kayıp → silindi → yeniden oluşturuldu
        assertEquals(2, h.created)
    }

    @Test fun recoveryDecisionIsOnlyForDefiniteKeyLoss() {
        fun ex(r: DbKeyUnrecoverableException.Reason) = DbKeyUnrecoverableException("x", reason = r)
        assertTrue(DbRecovery.isDefinite(ex(DbKeyUnrecoverableException.Reason.MASTER_KEY_MISSING)))
        assertTrue(DbRecovery.isDefinite(ex(DbKeyUnrecoverableException.Reason.WRAPPED_KEY_CORRUPT)))
        assertTrue(DbRecovery.isDefinite(ex(DbKeyUnrecoverableException.Reason.KEY_FILE_MISSING_WITH_DATA)))
        assertFalse(DbRecovery.isDefinite(ex(DbKeyUnrecoverableException.Reason.MASTER_KEY_UNUSABLE)))
    }

    @Test fun databaseFilesIncludeSqliteCompanions() {
        val db = File("/data/x/databases/connect_local.db")
        assertEquals(
            listOf("connect_local.db", "connect_local.db-wal", "connect_local.db-shm", "connect_local.db-journal"),
            DbRecovery.databaseFiles(db).map { it.name },
        )
    }
}
