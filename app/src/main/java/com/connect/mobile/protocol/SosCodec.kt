package com.connect.mobile.protocol

/**
 * OSP-84 (#1): 18 baytlık SOS paketinin kodlayıcısı ve çözücüsü (spesifikasyon v2.3, big-endian).
 *
 * Bayt haritası (magic hariç yük):
 *  0      header        [7..4] version, [3..2] segIdx, [1..0] segTotal
 *  1..4   sessionId     UInt32
 *  5..6   seqNum        UInt16
 *  7      routing       [7..4] ttl, [3..0] hopCount
 *  8      headcount     UInt8
 *  9      batteryPct    UInt8
 *  10..11 sosDurationMin UInt16
 *  12..13 baroPressure  UInt16 (500 hPa ofsetli, 0xFFFF = N/A)
 *  14     flags         [7..6] activityState, [5] baroCalibrated, [4..0] reserved
 *  15     consentMask   bit0..4 rıza, bit5..7 reserved
 *  16     bloodAndAge   [7..4] bloodType, [3..0] ageGroup
 *  17     medFlags      [7..6] gender, [5..3] alerji bayrakları, [2..0] kronik bayrakları
 *
 * Kotlin'de Byte işaretlidir: 0x80 üstü baytlar negatif okunur. Bu yüzden her okuma `toInt() and 0xFF`
 * ile işaretsiz yapılır; aksi halde örneğin pil 0xFF (255) -1 görünüp BATTERY_RANGE kuralından kaçardı.
 * Nesne durumsuzdur ve iş parçacığı açısından güvenlidir; girdi dizileri asla değiştirilmez.
 */
object SosCodec {

    /**
     * Paketi 18 baytlık yüke çevirir (magic hariç). Rıza verilmeyen alanların veri bitleri ve tüm
     * reserved bitler 0 yazılır (AC-27).
     */
    fun encodePayload(packet: SosPacket): ByteArray {
        val out = ByteArray(SosProtocol.PAYLOAD_SIZE)
        val h = packet.health
        // v1 tek paket için başlık 0x11 olur.
        out[0] = ((SosProtocol.VERSION shl 4) or (packet.segIdx shl 2) or packet.segTotal).toByte()
        putUInt32(out, 1, packet.sessionId)
        putUInt16(out, 5, packet.seqNum)
        out[7] = ((packet.ttl shl 4) or packet.hopCount).toByte()
        out[8] = packet.headcount.toByte()
        out[9] = packet.batteryPct.toByte()
        putUInt16(out, 10, packet.sosDurationMin)
        putUInt16(out, 12, packet.baroPressureRaw)
        out[14] = ((packet.activityState.code shl 6) or (if (packet.baroCalibrated) BARO_CALIBRATED_BIT else 0)).toByte()
        out[15] = h.consentMask.toByte()
        out[16] = (((h.bloodType?.code ?: 0) shl 4) or (h.ageGroup?.code ?: 0)).toByte()
        val allergyFlags = h.allergies?.let(Allergy::toFlags) ?: 0
        val chronicFlags = h.chronicConditions?.let(ChronicCondition::toFlags) ?: 0
        out[17] = (((h.gender?.code ?: 0) shl 6) or (allergyFlags shl 3) or chronicFlags).toByte()
        return out
    }

    /**
     * "CN" + 18 baytlık yük = 20 bayt. #9 bunu `AdvertiseData.Builder().addManufacturerData(0xFFFF, …)`
     * ile verir; şirket kimliği (0xFFFF) ve AD başlığını Android kendisi ekler.
     */
    fun encodeManufacturerData(packet: SosPacket): ByteArray =
        SosProtocol.magic() + encodePayload(packet)

    /**
     * BLE taramasından gelen üretici verisini doğrular ve çözer. #10 bunu
     * `ScanRecord.getManufacturerSpecificData(0xFFFF)` sonucuyla çağırır ([manufacturerData] null olabilir).
     * Kurallar spesifikasyondaki sırayla uygulanır; ilk ihlal edilen kural döner.
     */
    fun decode(companyId: Int, manufacturerData: ByteArray?): DecodeResult {
        if (companyId != SosProtocol.COMPANY_ID) return DecodeResult.Rejected(RejectReason.COMPANY_ID)
        if (manufacturerData == null ||
            manufacturerData.size < SosProtocol.MAGIC_SIZE ||
            u8(manufacturerData, 0) != SosProtocol.MAGIC_0 ||
            u8(manufacturerData, 1) != SosProtocol.MAGIC_1
        ) {
            return DecodeResult.Rejected(RejectReason.MAGIC)
        }
        if (manufacturerData.size - SosProtocol.MAGIC_SIZE != SosProtocol.PAYLOAD_SIZE) {
            return DecodeResult.Rejected(RejectReason.LEN)
        }
        return decodeAt(manufacturerData, SosProtocol.MAGIC_SIZE)
    }

    /**
     * Magic'siz 18 baytlık yükü çözer (ör. Room/backend'de saklanan raw_payload). Şirket kimliği ve
     * magic kontrolü yapılmaz; uzunluk 18 değilse LEN döner.
     */
    fun decodePayload(payload: ByteArray): DecodeResult {
        if (payload.size != SosProtocol.PAYLOAD_SIZE) return DecodeResult.Rejected(RejectReason.LEN)
        return decodeAt(payload, 0)
    }

    /** [o] ofsetinden başlayan 18 baytı doğrular; diziyi yalnızca okur. */
    private fun decodeAt(b: ByteArray, o: Int): DecodeResult {
        val header = u8(b, o)
        val version = header ushr 4
        val segIdx = (header ushr 2) and 0x03
        val segTotal = header and 0x03
        if (version != SosProtocol.VERSION) return reject(RejectReason.VERSION)
        if (segTotal == 0 || segIdx >= segTotal) return reject(RejectReason.SEGMENT)

        val sessionId = uInt32(b, o + 1)
        if (sessionId == 0L) return reject(RejectReason.SESSION_ZERO)

        val headcount = u8(b, o + 8)
        if (headcount == 0) return reject(RejectReason.HEADCOUNT_ZERO)

        val batteryPct = u8(b, o + 9)
        if (batteryPct > SosProtocol.BATTERY_MAX) return reject(RejectReason.BATTERY_RANGE)

        val routing = u8(b, o + 7)
        val ttl = routing ushr 4
        val hopCount = routing and 0x0F
        if (ttl == 0 && hopCount == 0) return reject(RejectReason.ROUTING_ZERO)
        if (hopCount > SosProtocol.MAX_HOPS) return reject(RejectReason.HOPS_EXCEEDED)

        val flags = u8(b, o + 14)
        // flags [4..0] reserved: ileriye uyumluluk için 1 olsa da reddedilmez, yalnızca yok sayılır.
        val activity = ActivityState.fromCode(flags ushr 6) ?: return reject(RejectReason.ACTIVITY_INVALID)

        // Aralık kontrolleri rıza bitinden BAĞIMSIZ olarak ham nibble'a uygulanır: rıza kapalıyken bile
        // geçersiz kod taşıyan paket bozuk sayılır (kodlayıcı rızasız alanlara her zaman 0 yazar).
        val bloodAndAge = u8(b, o + 16)
        val bloodType = BloodType.fromCode(bloodAndAge ushr 4) ?: return reject(RejectReason.BLOOD_RANGE)
        val ageGroup = AgeGroup.fromCode(bloodAndAge and 0x0F) ?: return reject(RejectReason.AGE_RANGE)

        // Rıza koruması (AC-27): ilgili rıza biti 0 olan sağlık alanı veri bitleri ne olursa olsun null döner.
        val consent = u8(b, o + 15) and ConsentBit.DEFINED_MASK
        val med = u8(b, o + 17)
        val health = HealthInfo(
            bloodType = bloodType.takeIf { consent has ConsentBit.BLOOD_TYPE },
            ageGroup = ageGroup.takeIf { consent has ConsentBit.AGE_GROUP },
            gender = if (consent has ConsentBit.GENDER) Gender.fromCode(med ushr 6) else null,
            allergies = if (consent has ConsentBit.ALLERGIES) Allergy.fromFlags((med ushr 3) and 0x07) else null,
            chronicConditions = if (consent has ConsentBit.CHRONIC) ChronicCondition.fromFlags(med and 0x07) else null,
        )

        return DecodeResult.Ok(
            SosPacket(
                sessionId = sessionId,
                seqNum = uInt16(b, o + 5),
                ttl = ttl,
                hopCount = hopCount,
                headcount = headcount,
                batteryPct = batteryPct,
                sosDurationMin = uInt16(b, o + 10),
                baroPressureRaw = uInt16(b, o + 12),
                activityState = activity,
                baroCalibrated = flags and BARO_CALIBRATED_BIT != 0,
                health = health,
                segIdx = segIdx,
                segTotal = segTotal,
            ),
        )
    }

    /** flags baytında baroCalibrated biti (bit5). */
    private const val BARO_CALIBRATED_BIT = 0x20

    private fun reject(reason: RejectReason) = DecodeResult.Rejected(reason)

    private infix fun Int.has(bit: ConsentBit): Boolean = this and bit.bit != 0

    /** İşaretsiz bayt okuma (0..255). */
    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    private fun uInt16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)

    private fun uInt32(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or
            (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()

    private fun putUInt16(out: ByteArray, i: Int, v: Int) {
        out[i] = (v ushr 8).toByte()
        out[i + 1] = v.toByte()
    }

    private fun putUInt32(out: ByteArray, i: Int, v: Long) {
        out[i] = (v ushr 24).toByte()
        out[i + 1] = (v ushr 16).toByte()
        out[i + 2] = (v ushr 8).toByte()
        out[i + 3] = v.toByte()
    }
}
