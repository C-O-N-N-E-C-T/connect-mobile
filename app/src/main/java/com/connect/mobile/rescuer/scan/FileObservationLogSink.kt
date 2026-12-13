package com.connect.mobile.rescuer.scan

import com.connect.mobile.protocol.RejectReason
import java.io.File

/**
 * OSP-89 (FR-R-14): İlk yakalama, sıra güncellemesi, RSSI örneği ve reddedilen çerçeve
 * zaman damgalarını yerel deneysel CSV log dosyasına yazar.
 *
 * Kişisel veri veya sağlık alanı yazılmaz. Saf JVM `java.io.File` kullanır (`android.*` yok).
 */
class FileObservationLogSink(
    val logFile: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) : ObservationLogSink {

    init {
        require(maxBytes > 0L) { "maxBytes 0'dan büyük olmalı: $maxBytes" }
    }

    private val lock = Any()

    override fun recordCapture(
        eventKind: CaptureEventKind,
        sessionId: Long,
        seqNum: Int,
        segIdx: Int,
        rssi: Int,
        hopCount: Int,
        wallTimeMs: Long,
        elapsedTimeMs: Long,
    ) {
        val sessionHex = sessionId.toString(16).uppercase().padStart(8, '0')
        appendRow("$wallTimeMs,$elapsedTimeMs,${eventKind.name},$sessionHex,$seqNum,$segIdx,$rssi,$hopCount,,,")
    }

    override fun recordRejected(
        reason: RejectReason,
        companyId: Int,
        payloadSize: Int,
        wallTimeMs: Long,
        elapsedTimeMs: Long,
    ) {
        val companyHex = "0x" + companyId.toString(16).uppercase()
        appendRow("$wallTimeMs,$elapsedTimeMs,REJECTED,,,,,,${reason.name},$companyHex,$payloadSize")
    }

    private fun appendRow(line: String) {
        synchronized(lock) {
            logFile.parentFile?.mkdirs()
            val incomingBytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (logFile.exists() && logFile.length() + incomingBytes > maxBytes) {
                val backup = File(logFile.parentFile, "${logFile.name}.prev")
                if (backup.exists()) backup.delete()
                if (!logFile.renameTo(backup)) {
                    logFile.writeText("", Charsets.UTF_8)
                }
            }
            val needsHeader = !logFile.exists() || logFile.length() == 0L
            val content = buildString {
                if (needsHeader) append(HEADER).append('\n')
                append(line).append('\n')
            }
            logFile.appendText(content, Charsets.UTF_8)
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 2L * 1024L * 1024L
        const val HEADER =
            "wall_time_ms,elapsed_time_ms,event_kind,session_id_hex,seq_num,seg_idx,rssi,hop_count,reject_reason,company_id_hex,payload_size"
    }
}
