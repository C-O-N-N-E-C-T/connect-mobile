package com.connect.mobile.victim.profile

import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.broadcast.PacketBuilder
import com.connect.mobile.sos.broadcast.PacketInputs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * OSP-91 ↔ OSP-88 (K3, AC-21, AC-27): profil → BLE paket girdileri. Paket gerçek kodlayıcıyla kurulur ve
 * çözücüyle geri okunur; böylece "rıza kapalı alan baytlarda 0" ve "geri çekme sonrası boş" bayt düzeyinde doğrulanır.
 */
class ProfilePacketInputsTest {

    private class FakeStore(var stored: VictimProfile?) : VictimProfileStore {
        override suspend fun read(): VictimProfile? = stored
        override suspend fun write(profile: VictimProfile) {
            stored = profile
        }
        override suspend fun clear() {
            stored = null
        }
    }

    private val active = SosState.SosActive(sessionId = 0x1234L, seq = 7, startedAtEpochMs = 0L)

    /** Girdilerle gerçek paketi kurar ve çözücüden geçirir. */
    private fun onAir(inputs: PacketInputs): Pair<SosPacket, ByteArray> {
        val built = PacketBuilder.build(active, inputs, batteryPct = 50, nowWallMs = 0L)
        val decoded = SosCodec.decode(SosProtocol.COMPANY_ID, built.manufacturerData)
        return (decoded as DecodeResult.Ok).packet to built.manufacturerData
    }

    @Test fun noStoredProfileIsTheSameAsNoProfile() = runTest {
        val inputs = ProfilePacketInputs(FakeStore(null)).current()
        assertEquals(PacketInputs.NO_PROFILE, inputs)
    }

    @Test fun defaultProfileSendsNoHealthDataAndOnePerson() = runTest {
        val (packet, _) = onAir(ProfilePacketInputs(FakeStore(VictimProfile.DEFAULT)).current())
        assertEquals(1, packet.headcount)
        assertEquals(0, packet.health.consentMask)
    }

    @Test fun headcountAndOnlyConsentedFieldsGoOnAir() = runTest {
        val profile = VictimProfile(
            headcount = 5,
            bloodType = BloodType.A_POS,
            gender = Gender.FEMALE,
            chronicConditions = setOf(ChronicCondition.DIABETES_INSULIN),
            // Kan grubu ve kronik paylaşılıyor; cinsiyetin değeri var ama rızası kapalı.
            share = ShareSettings(bloodType = true, chronic = true),
        )
        val (packet, _) = onAir(ProfilePacketInputs(FakeStore(profile)).current())

        assertEquals(5, packet.headcount)
        assertEquals(BloodType.A_POS, packet.health.bloodType)
        assertEquals(setOf(ChronicCondition.DIABETES_INSULIN), packet.health.chronicConditions)
        assertNull("rızası kapalı alan pakete girmemeli", packet.health.gender)
    }

    @Test fun afterWithdrawalTheNextPacketCarriesNoHealthButKeepsHeadcount() = runTest {
        val store = FakeStore(
            VictimProfile(
                headcount = 3,
                bloodType = BloodType.O_NEG,
                share = ShareSettings(bloodType = true, ageGroup = true, gender = true, allergies = true, chronic = true),
            ),
        )
        val source = ProfilePacketInputs(store)
        store.stored = store.stored!!.withdrawConsents()

        val (packet, _) = onAir(source.current())
        assertEquals(0, packet.health.consentMask)
        assertNull(packet.health.bloodType)
        assertEquals(3, packet.headcount)
    }

    @Test fun afterDeletionTheNextPacketIsTheNoProfilePacket() = runTest {
        val store = FakeStore(VictimProfile(headcount = 4, bloodType = BloodType.B_POS, share = ShareSettings(bloodType = true)))
        val source = ProfilePacketInputs(store)
        store.clear()

        assertEquals(PacketInputs.NO_PROFILE, source.current())
    }

    @Test fun emergencyContactIsNeverInTheBroadcastBytes() = runTest {
        val contact = "Ayse 05551234567"
        val profile = VictimProfile(emergencyContact = contact, share = ShareSettings(bloodType = true))
        val (_, bytes) = onAir(ProfilePacketInputs(FakeStore(profile)).current())

        val needle = contact.toByteArray(Charsets.UTF_8)
        val found = (0..bytes.size - needle.size).any { i -> needle.indices.all { bytes[i + it] == needle[it] } }
        assertFalse("acil durum kişisi yayın baytlarında olmamalı", found)
    }
}
