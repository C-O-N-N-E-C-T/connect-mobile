package com.connect.mobile.victim.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.data.crypto.AndroidKeystoreMasterKey
import com.connect.mobile.data.session.AeadSupplier
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.ProviderException
import java.util.UUID
import kotlin.random.Random

/**
 * OSP-91: afetzede profilinin şifreli deposu gerçek Android Keystore + Tink ile (cihaz/emülatör gerekir).
 * Kaydet → yeniden aç → geri oku, silme, bozuk dosya ve dosyada düz metin bulunmaması doğrulanır.
 * Her test kendi Keystore alias'ını ve geçici dosyasını kullanır; uygulamanın gerçek profiline dokunmaz.
 */
@RunWith(AndroidJUnit4::class)
class VictimProfileStoreDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "osp91-test-${UUID.randomUUID()}"
    private val dir = File(context.cacheDir, "osp91-${UUID.randomUUID()}").also { it.mkdirs() }
    private val file = File(dir, DataStoreVictimProfileStore.FILE_NAME)
    private val aead = AeadSupplier { AndroidKeystoreMasterKey(alias).getOrCreateAead() }
    private val jobs = mutableListOf<Job>()

    /** Aynı dosya için aynı anda tek DataStore olmalı; yeniden açmadan önce [closeAll] çağrılır. */
    private fun open(supplier: AeadSupplier = aead): DataStoreVictimProfileStore {
        val job = SupervisorJob()
        jobs += job
        return DataStoreVictimProfileStore.create({ file }, supplier, CoroutineScope(Dispatchers.IO + job))
    }

    /** Keystore geçici hatası (ör. kilit ekranı/donanım meşgul): okuma ve yazma IOException olur. */
    private val busyKeystore = AeadSupplier { throw ProviderException("keystore busy") }

    /**
     * R6 / KVKK: profil okunamıyorken (Keystore geçici hatası) silme yine de çalışmalı. Şifreli silme yeniden
     * şifreleme gerektirdiği için başarısız olur; depo okunamayan dosyayı doğrudan siler.
     */
    @Test fun clearWorksEvenWhenTheProfileCannotBeDecrypted() = runBlocking {
        open().write(VictimProfile(headcount = 2, bloodType = BloodType.AB_POS, share = ShareSettings(bloodType = true)))
        closeAll()

        val store = open(busyKeystore)
        val readError = runCatching { store.read() }.exceptionOrNull()
        assertTrue("okuma hata vermeli: $readError", readError is IOException)

        store.clear()

        assertFalse("şifreli dosya diskten silinmeli", file.exists())
        assertNull(store.read())
        closeAll()
        assertNull(open().read())
    }

    /** Silinen dosyadan sonra yeni profil normal yazılır ve eski veriden hiçbir şey taşınmaz. */
    @Test fun writeAfterForcedClearStartsFromAnEmptyProfile() = runBlocking {
        val store = open()
        store.write(VictimProfile(headcount = 5, bloodType = BloodType.O_NEG, share = ShareSettings(bloodType = true)))
        assertEquals(5, store.read()?.headcount)
        file.delete() // dosyanın DataStore dışında silinmesi (zorunlu silme yolu) ile aynı durum
        store.write(VictimProfile(headcount = 1))
        closeAll()

        assertEquals(VictimProfile(headcount = 1), open().read())
    }

    private fun closeAll() = runBlocking {
        jobs.forEach { it.cancelAndJoin() }
        jobs.clear()
    }

    @After fun tearDown() {
        closeAll()
        dir.deleteRecursively()
        AndroidKeystoreMasterKey(alias).deleteKey()
    }

    @Test fun savedProfileIsReadBackAfterReopening() = runBlocking {
        val profile = VictimProfile(
            headcount = 4,
            bloodType = BloodType.A_POS,
            ageGroup = AgeGroup.AGE_18_64,
            gender = Gender.FEMALE,
            allergies = setOf(Allergy.LATEX),
            chronicConditions = setOf(ChronicCondition.DIABETES_INSULIN),
            emergencyContact = "Ayse 0555",
            share = ShareSettings(bloodType = true, chronic = true),
        )
        open().write(profile)
        closeAll()

        assertEquals(profile, open().read())
    }

    @Test fun clearRemovesTheProfile() = runBlocking {
        val store = open()
        store.write(VictimProfile(headcount = 3, share = ShareSettings(gender = true)))
        store.clear()
        assertNull(store.read())
        closeAll()

        assertNull(open().read())
    }

    @Test fun corruptFileReadsAsNoProfileWithoutCrashing() = runBlocking {
        file.writeBytes(Random.nextBytes(64))
        assertNull(open().read())
    }

    @Test fun fileOnDiskContainsNoPlainText() = runBlocking {
        val contact = "Ayse 05551234567"
        open().write(VictimProfile(emergencyContact = contact, bloodType = BloodType.O_NEG))
        closeAll()

        val onDisk = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse("acil durum kişisi dosyada düz metin olmamalı", onDisk.contains("Ayse"))
        assertFalse("anahtar adları dosyada düz metin olmamalı", onDisk.contains("profile_headcount"))
    }
}
