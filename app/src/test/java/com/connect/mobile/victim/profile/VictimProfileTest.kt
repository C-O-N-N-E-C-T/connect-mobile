package com.connect.mobile.victim.profile

import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-91: profil varsayılanları, headcount doğrulaması, BLE eşlemesi ve rıza geri çekme kuralları. */
class VictimProfileTest {

    @Test fun defaultsAreHeadcountOneAndEveryConsentOff() {
        val p = VictimProfile.DEFAULT
        assertEquals(1, p.headcount)
        assertFalse(p.share.anyEnabled)
        assertFalse(p.share.bloodType || p.share.ageGroup || p.share.gender || p.share.allergies || p.share.chronic)
    }

    @Test fun headcountIsValidOnlyBetweenOneAndTwoFiftyFive() {
        assertFalse(VictimProfile.isValidHeadcount(0))
        assertTrue(VictimProfile.isValidHeadcount(1))
        assertTrue(VictimProfile.isValidHeadcount(255))
        assertFalse(VictimProfile.isValidHeadcount(256))
    }

    @Test fun withAllConsentsDeclinedBleCarriesNoHealthData() {
        val p = VictimProfile(
            bloodType = BloodType.A_POS,
            ageGroup = AgeGroup.UNSPECIFIED,
            gender = Gender.FEMALE,
            allergies = setOf(Allergy.LATEX),
            chronicConditions = setOf(ChronicCondition.DIABETES_INSULIN),
        )
        val info = p.toHealthInfo()
        assertNull(info.bloodType)
        assertNull(info.ageGroup)
        assertNull(info.gender)
        assertNull(info.allergies)
        assertNull(info.chronicConditions)
        assertEquals(0, info.consentMask)
    }

    @Test fun enabledConsentWithoutValueIsSentAsUnspecifiedNotAsDeclined() {
        val p = VictimProfile(share = ShareSettings(bloodType = true, gender = true))
        val info = p.toHealthInfo()
        assertEquals(BloodType.UNSPECIFIED, info.bloodType)
        assertEquals(Gender.UNSPECIFIED, info.gender)
        assertNull(info.allergies)
    }

    @Test fun enabledAllergiesWithEmptySetIsConsentWithNoMarkedItems() {
        val p = VictimProfile(share = ShareSettings(allergies = true))
        assertEquals(emptySet<Allergy>(), p.toHealthInfo().allergies)
    }

    @Test fun emergencyContactIsNeverPartOfBleData() {
        val p = VictimProfile(emergencyContact = "Ayşe 0555", share = ShareSettings(bloodType = true))
        val info = p.toHealthInfo()
        // HealthInfo alanlarında acil durum kişisine karşılık gelen bir alan yoktur.
        assertEquals(BloodType.UNSPECIFIED, info.bloodType)
    }

    @Test fun withdrawConsentsClearsSharedDataButKeepsHeadcount() {
        val p = VictimProfile(
            headcount = 4,
            bloodType = BloodType.O_NEG,
            allergies = setOf(Allergy.NSAID),
            emergencyContact = "Ali",
            share = ShareSettings(bloodType = true, allergies = true),
        )
        val w = p.withdrawConsents()
        assertEquals(4, w.headcount)
        assertNull(w.bloodType)
        assertEquals(emptySet<Allergy>(), w.allergies)
        assertFalse(w.share.anyEnabled)
        assertEquals("Ali", w.emergencyContact)
        assertEquals(0, w.toHealthInfo().consentMask)
    }
}
