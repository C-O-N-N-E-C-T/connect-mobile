package com.connect.mobile.relay

import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.protocol.okPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-100 (S6-1, AC-S6-1.3, AC-S6-1.4): §6.2 iletme kuralı ve routing baytı yeniden yazımı. */
class RelayRulesTest {
    private val hl5 = RelayConfig(hopLimit = 5)
    private val hl3 = RelayConfig(hopLimit = 3)

    private fun header(hop: Int, ttl: Int) = RelayHeader(1, 0, 1, 0x12345678L, 1, ttl = ttl, hop = hop)

    private fun decide(hop: Int, ttl: Int, config: RelayConfig = hl5) = RelayRules.decide(header(hop, ttl), config)

    /** T-1.10: hopLimit 5. Forward(ttl, hop) yeni değerlerdir. */
    @Test fun t1_10_hopLimitFive() {
        assertEquals(RelayDecision.Forward(ttl = 4, hop = 1), decide(hop = 0, ttl = 5))
        assertEquals(RelayDecision.Forward(ttl = 0, hop = 5), decide(hop = 4, ttl = 1))
        assertEquals(RelayDecision.Forward(ttl = 1, hop = 5), decide(hop = 4, ttl = 2))
        assertEquals(RelayDecision.Drop(DropReason.HOP_LIMIT), decide(hop = 5, ttl = 1))
        assertEquals(RelayDecision.Drop(DropReason.TTL_EXHAUSTED), decide(hop = 3, ttl = 0))
        assertEquals(RelayDecision.Forward(ttl = 0, hop = 1), decide(hop = 0, ttl = 1))
    }

    @Test fun t1_11_hopLimitThree() {
        assertEquals(RelayDecision.Forward(ttl = 2, hop = 3), decide(hop = 2, ttl = 3, config = hl3))
        assertEquals(RelayDecision.Drop(DropReason.HOP_LIMIT), decide(hop = 3, ttl = 2, config = hl3))
    }

    /** T-1.12: iki sınır birden aşıldığında TTL önce denetlenir (belgelenmiş sıra). */
    @Test fun t1_12_ttlIsCheckedFirst() {
        assertEquals(RelayDecision.Drop(DropReason.TTL_EXHAUSTED), decide(hop = 5, ttl = 0))
        assertEquals(RelayDecision.Drop(DropReason.TTL_EXHAUSTED), decide(hop = 3, ttl = 0, config = hl3))
    }

    /** AC-S6-1.3 tam tablo: geçerli her (ttl, hop, hopLimit) için forward ⇔ ttl ≥ 1 ∧ hop + 1 ≤ hopLimit. */
    @Test fun ruleHoldsForEveryValidCombination() {
        for (limit in RelayConfig.HOP_LIMIT_MIN..SosProtocol.MAX_HOPS) {
            val cfg = RelayConfig(hopLimit = limit)
            for (ttl in 0..SosProtocol.NIBBLE_MAX) for (hop in 0..SosProtocol.MAX_HOPS) {
                if (ttl == 0 && hop == 0) continue // ROUTING_ZERO: ayrıştırıcıdan hiç geçmez
                val expected = when {
                    ttl < 1 -> RelayDecision.Drop(DropReason.TTL_EXHAUSTED)
                    hop + 1 > limit -> RelayDecision.Drop(DropReason.HOP_LIMIT)
                    else -> RelayDecision.Forward(ttl - 1, hop + 1)
                }
                assertEquals("ttl=$ttl hop=$hop limit=$limit", expected, RelayRules.decide(header(hop, ttl), cfg))
            }
        }
    }

    /**
     * T-1.13 (zincir): kurbanın paketi (hop 0 / ttl 5) 5 kez decide + rewrite'tan geçer; hop 1..5, ttl 4..0 üretilir,
     * her ara çıktı Ok ayrıştırılır ve 6. karar Drop(TTL_EXHAUSTED) olur.
     */
    @Test fun t1_13_fiveHopChain() {
        var data = distinctivePacket(ttl = 5, hop = 0).bytes()
        val seen = mutableListOf<Pair<Int, Int>>()
        repeat(5) {
            val h = RelayHeaderParser.parse(SosProtocol.COMPANY_ID, data).okHeader()
            val d = RelayRules.decide(h, RelayConfig.DEFAULT) as RelayDecision.Forward
            data = RelayRules.rewrite(data, d.ttl, d.hop)
            val out = RelayHeaderParser.parse(SosProtocol.COMPANY_ID, data).okHeader()
            seen += out.hop to out.ttl
        }
        assertEquals(listOf(1 to 4, 2 to 3, 3 to 2, 4 to 1, 5 to 0), seen)
        val last = RelayHeaderParser.parse(SosProtocol.COMPANY_ID, data).okHeader()
        assertEquals(RelayDecision.Drop(DropReason.TTL_EXHAUSTED), RelayRules.decide(last, RelayConfig.DEFAULT))
        // Kurtarıcı tam çözücüyle de okuyabilmeli.
        assertTrue(SosCodec.decode(SosProtocol.COMPANY_ID, data) is DecodeResult.Ok)
    }

    /** T-1.14: yalnızca indeks 9 değişir, yeni dizi döner, girdi dokunulmadan kalır. */
    @Test fun t1_14_rewriteChangesOnlyRoutingByte() {
        val input = distinctivePacket(ttl = 5, hop = 0).bytes()
        val before = input.copyOf()
        val out = RelayRules.rewrite(input, newTtl = 3, newHop = 2)
        assertNotSame(input, out)
        assertEquals(0x32, out[9].toInt() and 0xFF)
        assertArrayEquals(input.copyOfRange(0, 9), out.copyOfRange(0, 9))
        assertArrayEquals(input.copyOfRange(10, 20), out.copyOfRange(10, 20))
        assertArrayEquals(before, input)
        assertEquals(1, input.indices.count { input[it] != out[it] })
    }

    /** T-1.15: yeniden yazılan paket SosCodec ile çözülünce yalnızca ttl/hop farklıdır. */
    @Test fun t1_15_rewrittenPacketDecodesToSamePacketExceptRouting() {
        val input = distinctivePacket(ttl = 5, hop = 0).bytes()
        val original = SosCodec.decode(SosProtocol.COMPANY_ID, input).okPacket()
        val rewritten = SosCodec.decode(SosProtocol.COMPANY_ID, RelayRules.rewrite(input, 3, 2)).okPacket()
        assertEquals(original.copy(ttl = 3, hopCount = 2), rewritten)
    }

    /** T-1.16: hop 0, hop 6, ttl 16, ttl −1 reddedilir; ek olarak protokol dışı uzunluk da. */
    @Test fun t1_16_rewriteRejectsOutOfRangeValues() {
        val input = distinctivePacket().bytes()
        val before = input.copyOf()
        assertThrows(IllegalArgumentException::class.java) { RelayRules.rewrite(input, 4, 0) }
        assertThrows(IllegalArgumentException::class.java) { RelayRules.rewrite(input, 4, 6) }
        assertThrows(IllegalArgumentException::class.java) { RelayRules.rewrite(input, 16, 1) }
        assertThrows(IllegalArgumentException::class.java) { RelayRules.rewrite(input, -1, 1) }
        assertThrows(IllegalArgumentException::class.java) { RelayRules.rewrite(input.copyOf(19), 4, 1) }
        assertArrayEquals(before, input)
        // Sınır içi uçlar kabul edilir.
        assertEquals(0x01, RelayRules.rewrite(input, 0, 1)[9].toInt() and 0xFF)
        assertEquals(0xF5, RelayRules.rewrite(input, 15, 5)[9].toInt() and 0xFF)
    }
}
