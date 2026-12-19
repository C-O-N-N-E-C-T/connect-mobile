package com.connect.mobile.relay.system

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayLog
import com.connect.mobile.relay.RelayOffWhy
import com.connect.mobile.relay.RelaySuspendWhy
import com.connect.mobile.sos.broadcast.JsonlBroadcastLog
import com.connect.mobile.sos.broadcast.JsonlBroadcastLogWriter
import com.connect.mobile.sos.broadcast.LineWriter
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.Instant

/**
 * OSP-103 (S6-4, K9): `files/relay_log.jsonl`, şema v1 (§6.4). Anahtarlar §6.4 tablosundaki sırayla yazılır (S6-6
 * denetimleri buna dayanır); bilinmeyen değerin anahtarı, broadcast_log'daki gibi, yazılmaz. Dosya, 1 MiB'ta döndürme ve
 * hata davranışı [JsonlBroadcastLogWriter]'ındır.
 */
class JsonlRelayLog(
    private val writer: LineWriter,
    private val wallClock: () -> Long,
    private val clock: MonotonicClock,
) : RelayLog {

    override fun relayOn(bat: Int?, cfg: RelayConfig) = write("relay_on") {
        bat?.let { put("bat", it) }
        putJsonObject("cfg") {
            put("hl", cfg.hopLimit)
            put("rt", cfg.retransmissions)
            put("tw", cfg.txWindowMs)
            put("jmin", cfg.jitterMinMs)
            put("jmax", cfg.jitterMaxMs)
            put("ri", cfg.perSessionMinIntervalMs)
            put("sm", cfg.scanMode.name)
        }
    }

    override fun relayOff(why: RelayOffWhy) = write("relay_off") { put("why", why.key) }

    override fun suspended(why: RelaySuspendWhy, bat: Int?) = write("suspend") {
        put("why", why.key)
        bat?.let { put("bat", it) }
    }

    override fun resumed(bat: Int?) = write("resume") { bat?.let { put("bat", it) } }

    override fun rxForwarded(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int) = write("rx") {
        packet(sid, seq, seg)
        put("hop", hop)
        put("ttl", ttl)
        put("rssi", rssi)
        put("act", "fwd")
    }

    override fun rxDropped(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int, why: String) = write("rx") {
        packet(sid, seq, seg)
        put("hop", hop)
        put("ttl", ttl)
        put("rssi", rssi)
        put("act", "drop")
        put("why", why)
    }

    override fun rxDroppedTotal(why: String, n: Int) = write("rx") {
        put("act", "drop")
        put("why", why)
        put("n", n)
    }

    override fun rxFiltered(sid: Long, seq: Int, seg: Int, hop: Int, n: Int) = write("rx") {
        packet(sid, seq, seg)
        put("hop", hop)
        put("act", "drop")
        put("why", "exp_filter")
        put("n", n)
    }

    override fun dup(sid: Long, seq: Int, seg: Int, n: Int, hops: List<Int>) = write("dup") {
        packet(sid, seq, seg)
        put("n", n)
        putJsonArray("hops") { hops.forEach { add(it) } }
    }

    override fun cycle(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int) = write("cycle") {
        packet(sid, seq, seg)
        put("hop", hop)
        put("ttl", ttl)
    }

    override fun tx(sid: Long, seq: Int, seg: Int, n: Int, air: Boolean) = write("tx") {
        packet(sid, seq, seg)
        put("n", n)
        put("air", air)
    }

    override fun replaced(sid: Long, seg: Int, old: Int, new: Int) = write("replaced") {
        put("sid", sid)
        put("seg", seg)
        put("old", old)
        put("new", new)
    }

    /** Kilit: motor ve denetleyici farklı iş parçacıklarından yazar; satırlar `el` sırasıyla kuyruğa girsin. */
    @Synchronized
    private fun write(ev: String, fields: JsonObjectBuilder.() -> Unit) {
        val json = buildJsonObject {
            put("v", SCHEMA_VERSION)
            put("ts", JsonlBroadcastLog.TS_FORMAT.format(Instant.ofEpochMilli(wallClock())))
            put("el", clock.elapsedRealtimeMillis())
            put("ev", ev)
            fields()
        }
        writer.append(json.toString())
    }

    private fun JsonObjectBuilder.packet(sid: Long, seq: Int, seg: Int) {
        put("sid", sid)
        put("seq", seq)
        put("seg", seg)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "relay_log.jsonl"

        /** Bir boşaltma örnek başına bir satır yazabilir; broadcast_log'un 256'lık kuyruğu yetmezdi. */
        const val QUEUE_CAPACITY = 2_048

        /** [scope] tek yazarlı olmalıdır (üretimde `Dispatchers.IO.limitedParallelism(1)`). */
        fun writer(dir: File, scope: CoroutineScope, log: AppLogger): LineWriter =
            JsonlBroadcastLogWriter(dir, scope, log, fileName = FILE_NAME, capacity = QUEUE_CAPACITY)
    }
}
