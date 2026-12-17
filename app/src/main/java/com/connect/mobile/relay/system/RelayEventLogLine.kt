package com.connect.mobile.relay.system

import com.connect.mobile.relay.LocalDropReason
import com.connect.mobile.relay.RelayEngineEvent

/**
 * OSP-102 (S6-3): S6-4'ün relay_log.jsonl'i gelene kadar her motor olayının tek satırlık logcat karşılığı (T-3.14
 * "logcat before" kanıtı). Yalnızca başlık alanları, rssi, nedenler ve sayaçlar; yük baytı ASLA yazılmaz.
 */
internal fun RelayEngineEvent.logLine(): String = when (this) {
    is RelayEngineEvent.Forwarded ->
        "relay fwd sid=${key.sessionId} seq=${key.seq} seg=${key.segIdx} hop=$hop ttl=$ttl rssi=$rssi"
    is RelayEngineEvent.Duplicate ->
        "relay dup sid=${key.sessionId} seq=${key.seq} seg=${key.segIdx} hop=$hop ttl=$ttl rssi=$rssi"
    is RelayEngineEvent.Dropped -> buildString {
        append("relay drop why=")
        append(
            when {
                // DropReason.EXP_FILTER → "exp_filter" aşağıdaki genel kuraldan gelir (OSP-108).
                local == LocalDropReason.INTERNAL_ERROR -> "internal_error"
                reject != null -> "parse:$reject"
                else -> why?.name?.lowercase() ?: "unknown"
            },
        )
        key?.let { append(" sid=${it.sessionId} seq=${it.seq} seg=${it.segIdx}") }
        hop?.let { append(" hop=$it") }
        ttl?.let { append(" ttl=$it") }
        append(" rssi=$rssi")
    }
    is RelayEngineEvent.Replaced -> "relay replaced sid=$sessionId seg=$segIdx old=$oldSeq new=$newSeq"
    is RelayEngineEvent.CycleStarted ->
        "relay cycle sid=${key.sessionId} seq=${key.seq} seg=${key.segIdx} hop=$hop ttl=$ttl"
    is RelayEngineEvent.Transmitted ->
        "relay tx sid=${key.sessionId} seq=${key.seq} seg=${key.segIdx} n=$attempt gen=$generation air=$onAir"
    is RelayEngineEvent.AdvertiserFailed ->
        "relay adv_error failure=$failure fatal=$fatal sid=${key.sessionId} seq=${key.seq} n=$attempt"
    is RelayEngineEvent.ScannerFailed -> "relay scan_error code=$code fatal=$fatal"
}
