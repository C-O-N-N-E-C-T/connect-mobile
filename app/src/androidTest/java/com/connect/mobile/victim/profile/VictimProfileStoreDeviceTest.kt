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
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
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
    private fun open(): DataStoreVictimProfileStore {
        val job = SupervisorJob()
        jobs += job
        return DataStoreVictimProfileStore.create({ file }, aead, CoroutineScope(Dispatchers.IO + job))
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
