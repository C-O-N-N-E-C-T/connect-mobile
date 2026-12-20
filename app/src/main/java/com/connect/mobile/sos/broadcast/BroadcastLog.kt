package com.connect.mobile.sos.broadcast

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.sos.AdvertisingError
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** `error` kaydındaki işlem adı (tasarım §4.7.3 `op`). */
enum class LogOp(val key: String) {
    START("start"),
    DATA("data"),
    PARAMS("params"),
    ENABLE("enable"),
    BUILD("build"),
    WATCHDOG("watchdog"),
}

/**
 * OSP-88 (K4, FR-V-13): yayın günlüğü. Her olay için bir yöntem; parametreler yalnızca ilkel değerlerdir
 * (tasarım §4.7.5). Sağlık bitleri, rıza maskesi, kişi sayısı ve yük baytları bu arayüzden GEÇEMEZ
 * (BroadcastLogTest yansımayla denetler).
 */
interface BroadcastLog {
    fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?)
    fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int)
    fun update(sid: Long, seq: Int, phase: AdvPhase, bat: Int?, onAir: Boolean, heartbeat: Boolean, lateMs: Long?)
    fun rotate(sid: Long, previousSid: Long, seq: Int)
    fun phase(from: AdvPhase, to: AdvPhase, bat: Int?)
    fun interrupted(sid: Long, seq: Int)

    /** Art arda aynı hatalar (aynı err, op, sid) bir kez yazılır; koşu bitince `n` ile özet yazılır. */
    fun error(sid: Long, seq: Int, err: AdvertisingError, op: LogOp)
    fun resumed(sid: Long, seq: Int, phase: AdvPhase)
    fun stop(sid: Long, seq: Int)
    fun stopped(sid: Long)

    companion object {
        val NONE: BroadcastLog = object : BroadcastLog {
            override fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?) = Unit
            override fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int) = Unit
            override fun update(sid: Long, seq: Int, phase: AdvPhase, bat: Int?, onAir: Boolean, heartbeat: Boolean, lateMs: Long?) = Unit
            override fun rotate(sid: Long, previousSid: Long, seq: Int) = Unit
            override fun phase(from: AdvPhase, to: AdvPhase, bat: Int?) = Unit
            override fun interrupted(sid: Long, seq: Int) = Unit
            override fun error(sid: Long, seq: Int, err: AdvertisingError, op: LogOp) = Unit
            override fun resumed(sid: Long, seq: Int, phase: AdvPhase) = Unit
            override fun stop(sid: Long, seq: Int) = Unit
            override fun stopped(sid: Long) = Unit
        }
    }
}

/** Satır yazıcısı: bloklamadan kuyruğa ekler (gerçeği [JsonlBroadcastLogWriter]). */
fun interface LineWriter {
    fun append(line: String)
}

/**
 * JSONL kaydı kurar (şema v1, tasarım §4.7.3): duvar saati (`ts`, insan için) ve elapsedRealtime (`el`,
 * aralık ölçümü için). Olmayan anahtarlar yazılmaz. Yalnızca yayıncı aktöründen çağrılır (iş parçacığı
 * güvenli değildir); diske yazma [LineWriter]'ın işidir.
 */
class JsonlBroadcastLog(
    private val writer: LineWriter,
    private val wallClock: () -> Long,
    private val clock: MonotonicClock,
) : BroadcastLog {

    private data class ErrorRun(val sid: Long, val seq: Int, val err: AdvertisingError, val op: LogOp, val n: Int)

    private var run: ErrorRun? = null

    override fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?) = record("start") {
        put("sid", sid)
        put("seq", seq)
        phase(phase)
        bat?.let { put("bat", it) }
    }

    override fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int) = record("on_air") {
        put("sid", sid)
        put("seq", seq)
        phase(phase)
        put("tx", txDbm)
    }

    override fun update(sid: Long, seq: Int, phase: AdvPhase, bat: Int?, onAir: Boolean, heartbeat: Boolean, lateMs: Long?) =
        record("update") {
            put("sid", sid)
            put("seq", seq)
            put("ph", phase.name)
            bat?.let { put("bat", it) }
            if (!onAir) put("air", false)
            if (heartbeat) put("hb", true)
            lateMs?.let { put("late", it) }
        }

    override fun rotate(sid: Long, previousSid: Long, seq: Int) = record("rotate") {
        put("sid", sid)
        put("psid", previousSid)
        put("seq", seq)
    }

    override fun phase(from: AdvPhase, to: AdvPhase, bat: Int?) = record("phase") {
        put("from", from.name)
        phase(to)
        bat?.let { put("bat", it) }
    }

    override fun interrupted(sid: Long, seq: Int) = record("interrupted") {
        put("sid", sid)
        put("seq", seq)
        put("err", AdvertisingError.BLUETOOTH_OFF.name)
    }

    override fun error(sid: Long, seq: Int, err: AdvertisingError, op: LogOp) {
        val current = run
        if (current != null && current.sid == sid && current.err == err && current.op == op) {
            run = current.copy(seq = seq, n = current.n + 1)
            return
        }
        endRun()
        write("error") {
            put("sid", sid)
            put("seq", seq)
            put("err", err.name)
            put("op", op.key)
        }
        run = ErrorRun(sid, seq, err, op, 1)
    }

    override fun resumed(sid: Long, seq: Int, phase: AdvPhase) = record("resumed") {
        put("sid", sid)
        put("seq", seq)
        phase(phase)
    }

    override fun stop(sid: Long, seq: Int) = record("stop") {
        put("sid", sid)
        put("seq", seq)
    }

    override fun stopped(sid: Long) = record("stopped") { put("sid", sid) }

    /** Başka her olay hata koşusunu bitirir (K5 tekilleştirme). */
    private fun record(ev: String, fields: JsonObjectBuilder.() -> Unit) {
        endRun()
        write(ev, fields)
    }

    /** Koşu birden uzunsa toplam sayıyla tek özet `error` kaydı. Süreç çökerse yalnızca sayı kaybolur. */
    private fun endRun() {
        val r = run ?: return
        run = null
        if (r.n <= 1) return
        write("error") {
            put("sid", r.sid)
            put("seq", r.seq)
            put("err", r.err.name)
            put("op", r.op.key)
            put("n", r.n)
        }
    }

    private fun write(ev: String, fields: JsonObjectBuilder.() -> Unit) {
        val json = buildJsonObject {
            put("v", SCHEMA_VERSION)
            put("ts", TS_FORMAT.format(Instant.ofEpochMilli(wallClock())))
            put("el", clock.elapsedRealtimeMillis())
            put("ev", ev)
            fields()
        }
        writer.append(json.toString())
    }

    private fun JsonObjectBuilder.phase(phase: AdvPhase) {
        put("ph", phase.name)
        put("iv", phase.intervalMs)
    }

    companion object {
        const val SCHEMA_VERSION = 1

        /** UTC, her zaman milisaniyeli (Instant.toString sıfır milisaniyeyi atardı). relay_log da kullanır (OSP-103). */
        internal val TS_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }
}
