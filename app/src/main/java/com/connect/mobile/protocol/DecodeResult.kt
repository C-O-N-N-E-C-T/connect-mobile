package com.connect.mobile.protocol

/**
 * OSP-84 (#1, K6): ortak 13 red kodu. Enum sırası KONTROL ÖNCELİĞİDİR: bir paket birden fazla kuralı
 * ihlal ederse ilk sıradaki kod döner. Aynı sıra protocol/test-vectors.json "rejectOrder" alanındadır;
 * backend (#14) ve tarayıcı (#10, red nedeni loglanır) aynı adları kullanır.
 */
enum class RejectReason {
    COMPANY_ID,
    MAGIC,
    LEN,
    VERSION,
    SEGMENT,
    SESSION_ZERO,
    HEADCOUNT_ZERO,
    BATTERY_RANGE,
    ROUTING_ZERO,
    HOPS_EXCEEDED,
    ACTIVITY_INVALID,
    BLOOD_RANGE,
    AGE_RANGE,
}

/** Çözücünün dönüş tipi: ya geçerli paket ya da red nedeni (istisna fırlatılmaz). */
sealed class DecodeResult {
    data class Ok(val packet: SosPacket) : DecodeResult()

    data class Rejected(val reason: RejectReason) : DecodeResult()
}
