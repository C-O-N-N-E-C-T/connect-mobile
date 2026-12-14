package com.connect.mobile.relay

import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket

/**
 * OSP-100 (S6-1): relay testlerinin ortak yardımcıları (§6.6 "RelayTestDoubles"). Mock yok; paketler gerçek
 * SosCodec ile üretilir ki ayrıştırıcı ve kurallar üretimdeki bayt düzenine karşı denensin.
 */

/** SosCodec.decode'un yalnızca başlıkla ilgili red nedenleri (aktarıcının da üretebildikleri). */
internal val HEADER_REJECT_REASONS: Set<RejectReason> = setOf(
    RejectReason.COMPANY_ID,
    RejectReason.MAGIC,
    RejectReason.LEN,
    RejectReason.VERSION,
    RejectReason.SEGMENT,
    RejectReason.SESSION_ZERO,
    RejectReason.ROUTING_ZERO,
    RejectReason.HOPS_EXCEEDED,
)

/**
 * Gövdesi "ayırt edici" (her alan sıfırdan ve varsayılandan farklı) geçerli bir paket; yeniden yazımın gövdeyi
 * bayt bayt koruduğunu görmek için kullanılır.
 */
internal fun distinctivePacket(ttl: Int = 5, hop: Int = 0, sessionId: Long = 0xA1B2C3D4L, seq: Int = 0x1234) = SosPacket(
    sessionId = sessionId,
    seqNum = seq,
    ttl = ttl,
    hopCount = hop,
    headcount = 7,
    batteryPct = 42,
    sosDurationMin = 0x0BCD,
    baroPressureRaw = 0x8765,
    activityState = ActivityState.DETECTED,
    baroCalibrated = true,
    health = HealthInfo(bloodType = BloodType.AB_NEG, ageGroup = AgeGroup.AGE_65_PLUS),
)

/** Paketi SosCodec ile 20 baytlık manufacturerData'ya çevirir. */
internal fun SosPacket.bytes(): ByteArray = SosCodec.encodeManufacturerData(this)

/** Ok bekleyen ayrıştırma; değilse anlaşılır mesajla düşer. */
internal fun RelayParseResult.okHeader(): RelayHeader = when (this) {
    is RelayParseResult.Ok -> header
    is RelayParseResult.Rejected -> throw AssertionError("Ok bekleniyordu, Rejected($reason) geldi")
}

/** SosCodec sonucunu ayrıştırıcının sonucuyla karşılaştırılabilir biçime çevirir (null = Ok). */
internal fun DecodeResult.rejectReasonOrNull(): RejectReason? = (this as? DecodeResult.Rejected)?.reason

/** Ayrıştırıcı sonucundaki red nedeni (null = Ok). */
internal fun RelayParseResult.rejectReasonOrNull(): RejectReason? = (this as? RelayParseResult.Rejected)?.reason
