package com.connect.mobile.rescuer.scan

import com.connect.mobile.protocol.RejectReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * OSP-89 (FR-R-14): [FileObservationLogSink] deneysel CSV log dosyası testleri.
 */
class FileObservationLogSinkTest {

    @Rule
    @JvmField
    val tempDir = TemporaryFolder()

    @Test
    fun writesSingleHeaderCreatesParentDirAndFormatsEventsWithoutPii() {
        val logFile = File(tempDir.root, "rescuer_logs/observations.csv")
        val sink = FileObservationLogSink(logFile)

        sink.recordCapture(
            eventKind = CaptureEventKind.FIRST_RECEPTION,
            sessionId = 0x1A2B3CL,
            seqNum = 2,
            segIdx = 0,
            rssi = -65,
            hopCount = 1,
            wallTimeMs = 1_000_000L,
            elapsedTimeMs = 5_000L,
        )
        sink.recordCapture(
            eventKind = CaptureEventKind.RSSI_SAMPLE,
            sessionId = 0x1A2B3CL,
            seqNum = 2,
            segIdx = 0,
            rssi = -68,
            hopCount = 1,
            wallTimeMs = 1_030_000L,
            elapsedTimeMs = 35_000L,
        )
        sink.recordRejected(
            reason = RejectReason.MAGIC,
            companyId = 0xFFFF,
            payloadSize = 20,
            wallTimeMs = 1_040_000L,
            elapsedTimeMs = 45_000L,
        )

        val lines = logFile.readLines(Charsets.UTF_8)
        assertEquals(4, lines.size)
        assertEquals(FileObservationLogSink.HEADER, lines[0])
        assertFalse(lines[0].contains("blood", ignoreCase = true))
        assertFalse(lines[0].contains("allergy", ignoreCase = true))
        assertTrue(lines[1].contains("FIRST_RECEPTION,001A2B3C,2,0,-65,1"))
        assertTrue(lines[2].contains("RSSI_SAMPLE,001A2B3C,2,0,-68,1"))
        assertTrue(lines[3].contains("REJECTED,,,,,,MAGIC,0xFFFF,20"))
    }

    @Test
    fun rotatesLogFileWhenMaxBytesExceededAndStartsFreshHeader() {
        val logFile = File(tempDir.root, "rescuer_logs/observations.csv")
        val backupFile = File(tempDir.root, "rescuer_logs/observations.csv.prev")
        val sink = FileObservationLogSink(logFile, maxBytes = 220L)

        repeat(6) { idx ->
            sink.recordCapture(
                eventKind = CaptureEventKind.FIRST_RECEPTION,
                sessionId = 0x100L + idx,
                seqNum = idx,
                segIdx = 0,
                rssi = -70,
                hopCount = 0,
                wallTimeMs = 1_000L + idx,
                elapsedTimeMs = 100L + idx,
            )
        }

        assertTrue(backupFile.exists())
        assertTrue(logFile.exists())
        assertTrue(logFile.length() <= 220L)
        assertEquals(FileObservationLogSink.HEADER, logFile.readLines(Charsets.UTF_8).first())
    }
}
