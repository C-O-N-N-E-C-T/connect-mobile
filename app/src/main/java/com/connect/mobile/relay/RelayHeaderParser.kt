package com.connect.mobile.relay

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosProtocol

/** Başlık ayrıştırmasının sonucu: ya başlık ya da (SosCodec ile aynı adlı) red nedeni. İstisna fırlatılmaz. */
sealed interface RelayParseResult {
    data class Ok(val header: RelayHeader) : RelayParseResult

    data class Rejected(val reason: RejectReason) : RelayParseResult
}

/**
 * OSP-100 (S6-1, FR-RL-03, K2): yalnızca başlık okuyan ayrıştırıcı. Aktarıcı tıbbi/gövde alanlarına hiç
 * dokunmaz: manufacturerData'nın yalnızca 0..[LAST_HEADER_INDEX] indeksleri okunur (uzunluk kontrolü hariç).
 *
 * Kontroller SosCodec.decode ile AYNI sırada ve aynı [RejectReason] adlarıyla yapılır:
 * COMPANY_ID, MAGIC, LEN, VERSION, SEGMENT, SESSION_ZERO, ROUTING_ZERO, HOPS_EXCEEDED.
 * Gövde gerektiren HEADCOUNT_ZERO, BATTERY_RANGE, ACTIVITY_INVALID, BLOOD_RANGE, AGE_RANGE bilerek yapılmaz:
 * gövdesi hatalı paket de olduğu gibi iletilir, tam doğrulamayı kurtarıcı yapar (K2).
 *
 * SosCodec'e dokunulmadı (davranışı ve test vektörleri aynen korunsun diye); bit düzeni oradan kopyalandı ve
 * tüm sabitler SosProtocol'den okunur. RelayHeaderParserTest, sonuçları SosCodec.decode ile karşılaştırır
 * (10 000 rastgele paketlik özellik testi dahil), yani iki uygulama birbirinden kayarsa test düşer.
 * Nesne durumsuzdur, iş parçacığı açısından güvenlidir; girdi dizisi değiştirilmez.
 */
object RelayHeaderParser {

    /** manufacturerData içinde başlık baytı (yük baytı 0). */
    const val HEADER_INDEX: Int = SosProtocol.MAGIC_SIZE

    /** sessionId'nin ilk baytı (yük baytı 1..4). */
    const val SESSION_INDEX: Int = SosProtocol.MAGIC_SIZE + 1

    /** seqNum'un ilk baytı (yük baytı 5..6). */
    const val SEQ_INDEX: Int = SosProtocol.MAGIC_SIZE + 5

    /** Routing baytı (yük baytı 7): TTL bit 7..4, hop bit 3..0. Aktarıcının yazdığı TEK bayttır. */
    const val ROUTING_INDEX: Int = SosProtocol.MAGIC_SIZE + 7

    /** Ayrıştırıcının okuduğu son indeks; bundan sonrası (10..19) gövdedir ve okunmaz. */
    const val LAST_HEADER_INDEX: Int = ROUTING_INDEX

    /**
     * Tarama sonucundaki üretici verisini başlık düzeyinde doğrular. [manufacturerData] null olabilir
     * (ScanRecord.getManufacturerSpecificData sonucu); null/boş/2 bayttan kısa veri SosCodec gibi MAGIC döner.
     */
    fun parse(companyId: Int, manufacturerData: ByteArray?): RelayParseResult {
        if (companyId != SosProtocol.COMPANY_ID) return reject(RejectReason.COMPANY_ID)
        // SosCodec ile aynı: önce "CN" var mı bakılır; null veya 2 bayttan kısa veri de MAGIC sayılır.
        if (manufacturerData == null ||
            manufacturerData.size < SosProtocol.MAGIC_SIZE ||
            u8(manufacturerData, 0) != SosProtocol.MAGIC_0 ||
            u8(manufacturerData, 1) != SosProtocol.MAGIC_1
        ) {
            return reject(RejectReason.MAGIC)
        }
        // Uzunluk tam olarak protokol uzunluğu olmalı (20); 19 veya 21 bayt LEN.
        if (manufacturerData.size != SosProtocol.MANUFACTURER_DATA_SIZE) return reject(RejectReason.LEN)

        val b = manufacturerData
        val header = u8(b, HEADER_INDEX)
        val version = header ushr 4
        val segIdx = (header ushr 2) and 0x03
        val segTotal = header and 0x03
        if (version != SosProtocol.VERSION) return reject(RejectReason.VERSION)
        if (segTotal == 0 || segIdx >= segTotal) return reject(RejectReason.SEGMENT)

        val sessionId = (u8(b, SESSION_INDEX).toLong() shl 24) or (u8(b, SESSION_INDEX + 1).toLong() shl 16) or
            (u8(b, SESSION_INDEX + 2).toLong() shl 8) or u8(b, SESSION_INDEX + 3).toLong()
        if (sessionId == 0L) return reject(RejectReason.SESSION_ZERO)

        // SosCodec burada HEADCOUNT_ZERO ve BATTERY_RANGE'e bakar; gövde olduğu için aktarıcı atlar (K2).
        val routing = u8(b, ROUTING_INDEX)
        val ttl = routing ushr 4
        val hop = routing and 0x0F
        if (ttl == 0 && hop == 0) return reject(RejectReason.ROUTING_ZERO)
        if (hop > SosProtocol.MAX_HOPS) return reject(RejectReason.HOPS_EXCEEDED)

        val seq = (u8(b, SEQ_INDEX) shl 8) or u8(b, SEQ_INDEX + 1)
        return RelayParseResult.Ok(
            RelayHeader(
                version = version,
                segIdx = segIdx,
                segTotal = segTotal,
                sessionId = sessionId,
                seq = seq,
                ttl = ttl,
                hop = hop,
            ),
        )
    }

    private fun reject(reason: RejectReason) = RelayParseResult.Rejected(reason)

    /** İşaretsiz bayt okuma (0..255); Kotlin Byte işaretli olduğu için `and 0xFF` şart. */
    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
}
