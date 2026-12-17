package com.connect.mobile.experiment

import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import kotlin.random.Random

/**
 * OSP-108 (S6-9, AC-S6-9.1, AC-S6-9.6): sentetik SOS paketleri. Yalnızca yapılandırmadaki sabit sentetik değerler
 * kullanılır; afetzede profili (victim.profile) hiç okunmaz (T-9.10 saflık testi). Paket gerçek kodlayıcıyla
 * kurulur, yani gerçek bir kurbanın paketiyle aynı biçimdedir ve SosCodec.decode onu kabul eder.
 */
object SyntheticPackets {

    /** healthAll = true gövdesinin sabit değerleri: her alan dolu, hiçbiri bir kişiden gelmez. */
    val SYNTHETIC_HEALTH: HealthInfo = HealthInfo(
        bloodType = BloodType.O_NEG,
        ageGroup = AgeGroup.AGE_18_64,
        gender = Gender.OTHER,
        allergies = Allergy.entries.toSet(),
        chronicConditions = ChronicCondition.entries.toSet(),
    )

    fun packet(sessionId: Long, seq: Int, body: SyntheticBody, ttl: Int, hop: Int): SosPacket = SosPacket(
        sessionId = sessionId,
        seqNum = seq,
        ttl = ttl,
        hopCount = hop,
        headcount = body.headcount,
        batteryPct = body.battery,
        health = if (body.healthAll) SYNTHETIC_HEALTH else HealthInfo.NONE,
    )

    /** Reklamda giden üretici verisi: "CN" + 18 baytlık yük (kurbanın yayınıyla aynı biçim). */
    fun manufacturerData(sessionId: Long, seq: Int, body: SyntheticBody, ttl: Int, hop: Int): ByteArray =
        SosCodec.encodeManufacturerData(packet(sessionId, seq, body, ttl, hop))

    /** [count] adet, birbirinden farklı, sıfırdan farklı oturum kimliği (1..0xFFFFFFFF). */
    fun sessionIds(count: Int, random: Random): List<Long> {
        val ids = LinkedHashSet<Long>()
        while (ids.size < count) ids += random.nextLong(1L, SosProtocol.UINT32_MAX + 1)
        return ids.toList()
    }
}
