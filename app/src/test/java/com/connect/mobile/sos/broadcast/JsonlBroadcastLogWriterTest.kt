package com.connect.mobile.sos.broadcast

import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** OSP-88 (K4): JSONL dosyası, 1 MiB sınırı ve `.1` döndürmesi (geçici klasörde). */
@OptIn(ExperimentalCoroutinesApi::class)
class JsonlBroadcastLogWriterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val logs = mutableListOf<String>()

    private fun TestScope.writer(dir: File, cap: Long = 1_024L) =
        JsonlBroadcastLogWriter(dir, backgroundScope, AppLogger { logs += it }, maxBytes = cap)

    private fun current(dir: File) = File(dir, JsonlBroadcastLogWriter.FILE_NAME)
    private fun rotated(dir: File) = File(dir, JsonlBroadcastLogWriter.FILE_NAME + ".1")
    private fun line(i: Int) = """{"v":1,"ev":"update","seq":$i,"pad":"${"x".repeat(80)}"}"""

    @Test fun appendsOneLinePerRecord() = runTest {
        val dir = tmp.newFolder()
        val w = writer(dir)
        w.append(line(1))
        w.append(line(2))
        runCurrent()
        assertEquals(listOf(line(1), line(2)), current(dir).readLines())
        assertTrue(current(dir).readText().endsWith("\n"))
    }

    @Test fun rotatesToDotOneWhenNextLineWouldExceedCap() = runTest {
        val dir = tmp.newFolder()
        val w = writer(dir)
        val size = line(0).length + 1
        val fit = (1_024 / size)
        repeat(fit) { w.append(line(it)) }
        runCurrent()
        assertFalse(rotated(dir).exists())
        assertEquals(fit, current(dir).readLines().size)
        w.append(line(99))
        runCurrent()
        assertTrue(rotated(dir).exists())
        assertEquals(fit, rotated(dir).readLines().size)
        assertEquals(listOf(line(99)), current(dir).readLines())
    }

    @Test fun secondRotationDeletesOldDotOne() = runTest {
        val dir = tmp.newFolder()
        val w = writer(dir)
        repeat(60) { w.append(line(it)) }
        runCurrent()
        assertEquals(setOf(current(dir).name, rotated(dir).name), dir.list()!!.toSet())
        assertTrue(current(dir).length() <= 1_024)
        assertTrue(rotated(dir).length() <= 1_024)
        // En yeni satır güncel dosyada, en eski satırlar düştü.
        assertEquals(line(59), current(dir).readLines().last())
        assertFalse(rotated(dir).readLines().contains(line(0)))
    }

    @Test fun lineNeverSplitAcrossFiles() = runTest {
        val dir = tmp.newFolder()
        val w = writer(dir, cap = 700L)
        repeat(37) { w.append(line(it)) }
        runCurrent()
        val all = rotated(dir).readLines() + current(dir).readLines()
        all.forEach { Json.parseToJsonElement(it) }
        val seqs = all.map { Regex(""""seq":(\d+)""").find(it)!!.groupValues[1].toInt() }
        assertEquals((seqs.first()..36).toList(), seqs)
    }

    @Test fun tornTailGetsNewlineBeforeNextRecord() = runTest {
        val dir = tmp.newFolder()
        current(dir).writeText("""{"v":1,"ev":"upd""")
        val w = writer(dir)
        w.append(line(1))
        w.append(line(2))
        runCurrent()
        val lines = current(dir).readLines()
        assertEquals(listOf("""{"v":1,"ev":"upd""", line(1), line(2)), lines)
    }

    @Test fun ioErrorIsSwallowedAndNextRecordRetries() = runTest {
        val dir = tmp.newFolder()
        // Günlük yolu bir klasörse her açma IOException verir.
        assertTrue(current(dir).mkdir())
        // Sınır büyük tutulur: klasörün length()'i dosya sistemine bağlı (tmpfs 40, ext4 4096 bayt); küçük
        // sınırda ext4'te döndürme klasörü `.1` yapıp yazmayı başarılı kılardı ve hata oluşmazdı.
        val w = writer(dir, cap = JsonlBroadcastLogWriter.MAX_BYTES)
        w.append(line(1))
        runCurrent()
        assertTrue(logs.any { it.startsWith("broadcast log write failed") })
        assertTrue(current(dir).delete())
        w.append(line(2))
        runCurrent()
        assertEquals(listOf(line(2)), current(dir).readLines())
    }

    @Test fun defaultCapIs1MiB() {
        assertEquals(1_048_576L, JsonlBroadcastLogWriter.MAX_BYTES)
        assertEquals("broadcast_log.jsonl", JsonlBroadcastLogWriter.FILE_NAME)
    }

    /** Review R15: `.1` silinemezse güncel dosya boşaltılır; günlük durmaz, sınır aşılmaz. */
    @Test fun failedRotationTruncatesCurrentFileAndLoggingContinues() = runTest {
        val dir = tmp.newFolder()
        // `.1` boş olmayan bir klasör: File.delete() başarısız olur.
        File(rotated(dir), "blocker").apply { parentFile!!.mkdirs(); writeText("x") }
        val w = writer(dir)
        val size = line(0).length + 1
        val fit = (1_024 / size)
        repeat(fit) { w.append(line(it)) }
        runCurrent()
        w.append(line(99))
        w.append(line(100))
        runCurrent()
        assertEquals(listOf(line(99), line(100)), current(dir).readLines())
        assertTrue(current(dir).length() <= 1_024L)
        assertTrue(logs.any { it.contains("rotation failed; current file truncated") })
        assertTrue(rotated(dir).isDirectory)
    }
}
