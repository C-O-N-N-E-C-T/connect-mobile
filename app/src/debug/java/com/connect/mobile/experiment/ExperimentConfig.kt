package com.connect.mobile.experiment

import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayScanMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * OSP-108 (S6-9): `files/experiment_config.json` içeriği (yalnızca debug). Alan yoksa varsayılan geçerlidir;
 * `relayAcceptHop` / `rescuerAcceptHop` null ise süzgeç yoktur (hepsi kabul).
 */
data class ExperimentConfig(
    val relayAcceptHop: Set<Int>? = null,
    val rescuerAcceptHop: Set<Int>? = null,
    val relayConfig: RelayConfigOverride? = null,
    val synthetic: SyntheticConfig = SyntheticConfig(),
)

/** Aktarıcı yapılandırmasının dosyadan gelen alanları; null alan [RelayConfig] varsayılanında kalır. */
data class RelayConfigOverride(
    val hopLimit: Int? = null,
    val retransmissions: Int? = null,
    val txWindowMs: Long? = null,
    val jitterMinMs: Long? = null,
    val jitterMaxMs: Long? = null,
    val scanMode: RelayScanMode? = null,
) {
    /** RelayConfig'in kendi aralık denetimi (init require) uygulanır: aralık dışıysa IllegalArgumentException. */
    fun applyTo(base: RelayConfig): RelayConfig = base.copy(
        hopLimit = hopLimit ?: base.hopLimit,
        retransmissions = retransmissions ?: base.retransmissions,
        txWindowMs = txWindowMs ?: base.txWindowMs,
        jitterMinMs = jitterMinMs ?: base.jitterMinMs,
        jitterMaxMs = jitterMaxMs ?: base.jitterMaxMs,
        scanMode = scanMode ?: base.scanMode,
    )
}

/** Sentetik üreteç ayarları (Jira S6-9 madde 2 ve 4). */
data class SyntheticConfig(
    val ratePerMin: Int = 6,
    val durationMin: Int = 10,
    val sessions: Int = 1,
    val ttl: Int = SosProtocol.DEFAULT_TTL,
    val hop: Int = 0,
    val bodies: List<SyntheticBody> = listOf(SyntheticBody()),
) {
    /** Oturum başına seq artış aralığı: 60 000 / ratePerMin ms (tam sayı bölme). */
    val intervalMs: Long get() = MS_PER_MIN / ratePerMin

    val durationMs: Long get() = durationMin * MS_PER_MIN

    companion object {
        const val MS_PER_MIN = 60_000L
        val RATE_RANGE = 1..60
        val DURATION_RANGE = 1..120
        val SESSIONS_RANGE = 1..8
        val BODIES_RANGE = 1..8
    }
}

/**
 * Sentetik gövde: yalnızca sabit sentetik değerler (AC-S6-9.6). `healthAll` true ise bütün sağlık alanları
 * [SyntheticPackets.SYNTHETIC_HEALTH] sabitleriyle doldurulur; gerçek profil hiç okunmaz.
 */
data class SyntheticBody(
    val headcount: Int = 1,
    val healthAll: Boolean = false,
    val battery: Int = DEFAULT_BATTERY,
) {
    companion object {
        /** Jira'da varsayılan yok; sabit sentetik değer. */
        const val DEFAULT_BATTERY = 100
    }
}

/**
 * Okuma sonucu: [config] her zaman kullanılabilir (hata varsa tamamen varsayılan). [errors] dolu ise dosya
 * UYGULANMADI ([applied] false); [warnings] (ör. bilinmeyen anahtar) dosyanın uygulanmasını engellemez.
 */
data class LoadedExperimentConfig(
    val config: ExperimentConfig,
    val errors: List<String>,
    val warnings: List<String>,
    val applied: Boolean,
) {
    companion object {
        val DEFAULTS = LoadedExperimentConfig(ExperimentConfig(), emptyList(), emptyList(), applied = false)
    }
}

/**
 * OSP-108 (S6-9, AC-S6-9.4, T-9.7): experiment_config.json ayrıştırıcısı. Hiçbir girdi için istisna atmaz.
 * Geçersiz JSON, yanlış tür ya da aralık dışı değer → bütün dosya yok sayılır, varsayılanlar + hata satırı
 * ("ya hep ya hiç": yarım uygulanmış bir deney yapılandırması ölçümü yanıltır). Bilinmeyen anahtar → uyarı, gerisi
 * uygulanır.
 */
object ExperimentConfigParser {
    const val FILE_NAME = "experiment_config.json"
    const val SCHEMA_VERSION = 1

    private val TOP_KEYS = setOf("v", "relayAcceptHop", "rescuerAcceptHop", "relayConfig", "synthetic")
    private val RELAY_KEYS = setOf("hopLimit", "retransmissions", "txWindowMs", "jitterMinMs", "jitterMaxMs", "scanMode")
    private val SYNTHETIC_KEYS = setOf("ratePerMin", "durationMin", "sessions", "ttl", "hop", "bodies")
    private val BODY_KEYS = setOf("headcount", "healthAll", "battery")

    fun load(file: File): LoadedExperimentConfig {
        if (!file.isFile) return failed("$FILE_NAME not found: defaults used")
        val text = try {
            file.readText()
        } catch (e: Exception) {
            return failed("$FILE_NAME could not be read (${e.javaClass.simpleName}): defaults used")
        }
        return parse(text)
    }

    fun parse(text: String): LoadedExperimentConfig {
        if (text.isBlank()) return failed("$FILE_NAME is empty: defaults used")
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            return failed("$FILE_NAME is not valid JSON: defaults used")
        }
        val reader = Reader()
        val config = try {
            reader.config(root)
        } catch (e: Exception) {
            // Reader hataları listeye yazar; buraya yalnızca beklenmeyen durumda düşülür.
            reader.errors += "unexpected parse failure (${e.javaClass.simpleName})"
            null
        }
        return if (reader.errors.isEmpty() && config != null) {
            LoadedExperimentConfig(config, emptyList(), reader.warnings.toList(), applied = true)
        } else {
            LoadedExperimentConfig(
                ExperimentConfig(),
                reader.errors.map { "$it: defaults used" },
                reader.warnings.toList(),
                applied = false,
            )
        }
    }

    private fun failed(message: String) =
        LoadedExperimentConfig(ExperimentConfig(), listOf(message), emptyList(), applied = false)

    /** Tek okuma; hatalar ve uyarılar toplanır, ilk hatada durulmaz (debug ekranı hepsini gösterir). */
    private class Reader {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        fun config(root: JsonElement): ExperimentConfig? {
            val obj = root as? JsonObject ?: return null.also { errors += "top level must be a JSON object" }
            unknownKeys(obj, TOP_KEYS, "")
            val v = obj["v"]
            if (v == null) {
                errors += "missing \"v\" (expected $SCHEMA_VERSION)"
            } else if ((v as? JsonPrimitive)?.intOrNull != SCHEMA_VERSION) {
                errors += "\"v\" must be $SCHEMA_VERSION"
            }
            val relayHops = hopSet(obj, "relayAcceptHop")
            val rescuerHops = hopSet(obj, "rescuerAcceptHop")
            val relayOverride = relayConfig(obj["relayConfig"])
            val synthetic = synthetic(obj["synthetic"])
            return ExperimentConfig(relayHops, rescuerHops, relayOverride, synthetic)
        }

        private fun unknownKeys(obj: JsonObject, known: Set<String>, path: String) {
            for (key in obj.keys - known) warnings += "unknown key \"$path$key\" ignored"
        }

        /** null / yok → süzgeç yok; dizi → yalnızca 0..MAX_HOPS tam sayıları. */
        private fun hopSet(obj: JsonObject, key: String): Set<Int>? {
            val el = obj[key]
            if (el == null || el is JsonNull) return null
            val arr = el as? JsonArray ?: return null.also { errors += "\"$key\" must be an array of hops or null" }
            val hops = LinkedHashSet<Int>()
            for (item in arr) {
                val hop = (item as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                if (hop == null || hop !in 0..SosProtocol.MAX_HOPS) {
                    errors += "\"$key\" entries must be integers 0..${SosProtocol.MAX_HOPS}"
                    return null
                }
                hops += hop
            }
            return hops
        }

        private fun relayConfig(el: JsonElement?): RelayConfigOverride? {
            if (el == null || el is JsonNull) return null
            val obj = el as? JsonObject ?: return null.also { errors += "\"relayConfig\" must be an object" }
            unknownKeys(obj, RELAY_KEYS, "relayConfig.")
            val scanMode = obj["scanMode"]?.let { raw ->
                val name = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
                RelayScanMode.entries.firstOrNull { it.name == name }
                    ?: null.also { errors += "relayConfig.scanMode must be one of ${RelayScanMode.entries.joinToString()}" }
            }
            val override = RelayConfigOverride(
                hopLimit = int(obj, "hopLimit", "relayConfig."),
                retransmissions = int(obj, "retransmissions", "relayConfig."),
                txWindowMs = long(obj, "txWindowMs", "relayConfig."),
                jitterMinMs = long(obj, "jitterMinMs", "relayConfig."),
                jitterMaxMs = long(obj, "jitterMaxMs", "relayConfig."),
                scanMode = scanMode,
            )
            // Aralıklar RelayConfig'in kendisinden (AC-S6-9.4): kopyalama başarısızsa dosya uygulanmaz.
            try {
                override.applyTo(RelayConfig.DEFAULT)
            } catch (e: IllegalArgumentException) {
                errors += "relayConfig out of range (${e.message})"
            }
            return override
        }

        private fun synthetic(el: JsonElement?): SyntheticConfig {
            val defaults = SyntheticConfig()
            if (el == null || el is JsonNull) return defaults
            val obj = el as? JsonObject ?: return defaults.also { errors += "\"synthetic\" must be an object" }
            unknownKeys(obj, SYNTHETIC_KEYS, "synthetic.")
            val p = "synthetic."
            val rate = int(obj, "ratePerMin", p) ?: defaults.ratePerMin
            val duration = int(obj, "durationMin", p) ?: defaults.durationMin
            val sessions = int(obj, "sessions", p) ?: defaults.sessions
            val ttl = int(obj, "ttl", p) ?: defaults.ttl
            val hop = int(obj, "hop", p) ?: defaults.hop
            range(rate, SyntheticConfig.RATE_RANGE, "${p}ratePerMin")
            range(duration, SyntheticConfig.DURATION_RANGE, "${p}durationMin")
            range(sessions, SyntheticConfig.SESSIONS_RANGE, "${p}sessions")
            range(ttl, 0..SosProtocol.NIBBLE_MAX, "${p}ttl")
            range(hop, 0..SosProtocol.MAX_HOPS, "${p}hop")
            if (ttl == 0 && hop == 0) errors += "${p}ttl and ${p}hop cannot both be 0"
            // Yuva 1 sn'lik dilimlerle paylaşılır: bir oturumun her seq'i yayına çıkabilsin diye aralık en az bir tur.
            if (rate in SyntheticConfig.RATE_RANGE && sessions in SyntheticConfig.SESSIONS_RANGE &&
                SyntheticConfig.MS_PER_MIN / rate < sessions * 1_000L
            ) {
                errors += "${p}ratePerMin $rate is too fast for $sessions sessions (each seq needs one 1 s slot per session)"
            }
            val bodies = bodies(obj["bodies"]) ?: defaults.bodies
            return SyntheticConfig(rate, duration, sessions, ttl, hop, bodies)
        }

        private fun bodies(el: JsonElement?): List<SyntheticBody>? {
            if (el == null || el is JsonNull) return null
            val arr = el as? JsonArray ?: return null.also { errors += "synthetic.bodies must be an array" }
            if (arr.size !in SyntheticConfig.BODIES_RANGE) {
                errors += "synthetic.bodies must have ${SyntheticConfig.BODIES_RANGE.first}..${SyntheticConfig.BODIES_RANGE.last} entries"
                return null
            }
            return arr.mapIndexed { i, item ->
                val p = "synthetic.bodies[$i]."
                val obj = item as? JsonObject ?: return null.also { errors += "synthetic.bodies[$i] must be an object" }
                unknownKeys(obj, BODY_KEYS, p)
                val headcount = int(obj, "headcount", p) ?: 1
                val battery = int(obj, "battery", p) ?: SyntheticBody.DEFAULT_BATTERY
                val healthAll = obj["healthAll"]?.let { raw ->
                    (raw as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                        ?: false.also { errors += "${p}healthAll must be true or false" }
                } ?: false
                range(headcount, 1..SosProtocol.HEADCOUNT_MAX, "${p}headcount")
                range(battery, 0..SosProtocol.BATTERY_MAX, "${p}battery")
                SyntheticBody(headcount, healthAll, battery)
            }
        }

        private fun int(obj: JsonObject, key: String, path: String): Int? {
            val raw = obj[key] ?: return null
            return (raw as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?: null.also { errors += "$path$key must be an integer" }
        }

        private fun long(obj: JsonObject, key: String, path: String): Long? {
            val raw = obj[key] ?: return null
            return (raw as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?: null.also { errors += "$path$key must be an integer" }
        }

        private fun range(value: Int, range: IntRange, name: String) {
            if (value !in range) errors += "$name must be ${range.first}..${range.last} (was $value)"
        }
    }
}
