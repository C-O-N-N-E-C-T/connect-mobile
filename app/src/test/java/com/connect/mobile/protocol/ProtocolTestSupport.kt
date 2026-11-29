package com.connect.mobile.protocol

/** Test yardımcıları: onaltılık metin ↔ bayt dizisi (büyük harf, ayraçsız). */
internal fun hex(s: String): ByteArray {
    require(s.length % 2 == 0) { "çift uzunluk gerekli: $s" }
    return ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }

/** Sprint 5 varsayılanına yakın geçerli bir paket (V1 test vektörüyle aynı alanlar). */
internal fun minimalPacket() = SosPacket(sessionId = 0x12345678L, seqNum = 1, batteryPct = 73)

/** Çözümün Ok olduğunu doğrular ve paketi döner; değilse anlaşılır mesajla düşer. */
internal fun DecodeResult.okPacket(): SosPacket = when (this) {
    is DecodeResult.Ok -> packet
    is DecodeResult.Rejected -> throw AssertionError("Ok bekleniyordu, Rejected($reason) geldi")
}
