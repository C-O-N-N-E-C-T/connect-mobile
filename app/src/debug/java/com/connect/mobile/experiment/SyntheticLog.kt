package com.connect.mobile.experiment

import com.connect.mobile.sos.broadcast.AdvPhase
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * OSP-108 (S6-9, AC-S6-9.2): `files/synthetic_log.jsonl`. broadcast_log.jsonl şeması (JsonlBroadcastLog, v1):
 * `v, ts, el, ev` + olay alanları (`sid, seq, ph`, start/on_air'de `iv`, on_air'de `tx`) ve ek olarak
 * `"syn":true`. Olaylar: start, on_air, update, stop. `update`, setData BAŞARILI olduğunda yazılır; o satırın
 * `ts`/`el` değeri S6-10'un t0'ıdır. Sağlık/kişi sayısı/yük baytı yazılmaz.
 *
 * Yayıncı geri çağrısı (on_air) başka iş parçacığından gelebildiği için yazım senkronizedir.
 */
class SyntheticLog(
    private val append: (String) -> Unit,
    private val wallClock: () -> Long,
    private val elapsedClock: () -> Long,
) {
    private val lock = Any()

    fun start(sid: Long, seq: Int, phase: AdvPhase) = write("start") {
        put("sid", sid)
        put("seq", seq)
        put("ph", phase.name)
        put("iv", phase.intervalMs)
    }

    fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int) = write("on_air") {
        put("sid", sid)
        put("seq", seq)
        put("ph", phase.name)
        put("iv", phase.intervalMs)
        put("tx", txDbm)
    }

    fun update(sid: Long, seq: Int, phase: AdvPhase) = write("update") {
        put("sid", sid)
        put("seq", seq)
        put("ph", phase.name)
    }

    fun stop(sid: Long, seq: Int) = write("stop") {
        put("sid", sid)
        put("seq", seq)
    }

    private fun write(ev: String, fields: JsonObjectBuilder.() -> Unit) {
        synchronized(lock) {
            val json = buildJsonObject {
                put("v", SCHEMA_VERSION)
                put("ts", TS_FORMAT.format(Instant.ofEpochMilli(wallClock())))
                put("el", elapsedClock())
                put("ev", ev)
                fields()
                put("syn", true)
            }
            append(json.toString())
        }
    }

    companion object {
        const val FILE_NAME = "synthetic_log.jsonl"

        /** broadcast_log ile aynı şema sürümü (JsonlBroadcastLog.SCHEMA_VERSION). */
        const val SCHEMA_VERSION = 1

        /** JsonlBroadcastLog ile aynı biçim: UTC, her zaman milisaniyeli. */
        private val TS_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

        /** Dosyaya satır ekleyen yazıcı. G/Ç hatası yutulur: günlük, yayını asla durdurmaz. */
        fun fileAppender(file: File, onError: (Exception) -> Unit = {}): (String) -> Unit = { line ->
            try {
                file.parentFile?.mkdirs()
                FileOutputStream(file, true).use { it.write((line + "\n").toByteArray(Charsets.UTF_8)) }
            } catch (e: Exception) {
                onError(e)
            }
        }
    }
}
