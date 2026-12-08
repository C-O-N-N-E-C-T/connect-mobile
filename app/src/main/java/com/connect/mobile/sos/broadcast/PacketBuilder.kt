package com.connect.mobile.sos.broadcast

import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosState

/** Kurulan paket ve yayına giden üretici verisi ("CN" + 18). Eşitlik içerikle karşılaştırılır. */
data class BuiltPacket(val packet: SosPacket, val manufacturerData: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is BuiltPacket && packet == other.packet && manufacturerData.contentEquals(other.manufacturerData)

    override fun hashCode(): Int = 31 * packet.hashCode() + manufacturerData.contentHashCode()
}

/**
 * OSP-88 (tasarım §4.5.1): SosActive + K3 girdileri + pil + süre → paket. sessionId/seq #4'ten aynen gelir
 * (bu sınıf asla üretmez ya da değiştirmez). Her girdi önce sınırlara kısılır; `SosPacket.require`
 * yalnızca #4'ün geçersiz sid/seq vermesi gibi bir programlama hatasında atar.
 */
object PacketBuilder {
    private const val MINUTE_MS = 60_000L

    fun build(active: SosState.SosActive, inputs: PacketInputs, batteryPct: Int, nowWallMs: Long): BuiltPacket {
        val packet = SosPacket(
            sessionId = active.sessionId,
            seqNum = active.seq,
            // Kaynak paket: TTL 5, atlama 0 (röle E4'te).
            ttl = SosProtocol.DEFAULT_TTL,
            hopCount = 0,
            headcount = inputs.headcount.coerceIn(1, SosProtocol.HEADCOUNT_MAX),
            batteryPct = batteryPct.coerceIn(0, SosProtocol.BATTERY_MAX),
            sosDurationMin = durationMin(active.startedAtEpochMs, nowWallMs),
            health = inputs.health,
        )
        return BuiltPacket(packet, SosCodec.encodeManufacturerData(packet))
    }

    /** Duvar saati sözleşmesi (OSP-87 C2): tam dakika; negatif fark 0, üst sınır 65535. */
    private fun durationMin(startedAtEpochMs: Long, nowWallMs: Long): Int {
        val delta = nowWallMs - startedAtEpochMs
        if (delta <= 0) return 0
        return (delta / MINUTE_MS).coerceAtMost(SosProtocol.UINT16_MAX.toLong()).toInt()
    }
}
