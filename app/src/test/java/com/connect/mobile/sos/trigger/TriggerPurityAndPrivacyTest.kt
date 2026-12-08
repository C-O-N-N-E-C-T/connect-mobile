package com.connect.mobile.sos.trigger

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-90 (`AC-22`): `sos/trigger/` saf Kotlin sınıflarında Android bağımlılığı olmadığını ve
 * bildirim dinleyicisinin asla mesaj metni/başlığı/özeti okumadığını veya ham bildirim nesnesini
 * loglamadığını doğrulayan yapısal testler.
 */
class TriggerPurityAndPrivacyTest {
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")
    private val forbiddenNotificationReads = Regex(
        """\b(extras|getExtras|NotificationCompat|RemoteInput|EXTRA_TITLE|EXTRA_TEXT|EXTRA_BIG_TEXT|EXTRA_SUB_TEXT|EXTRA_INFO_TEXT|EXTRA_SUMMARY_TEXT|tickerText|contentView|bigContentView|headsUpContentView)\b|(?:sbn|status|notification)\.toString\s*\(""",
    )

    private val allowedAppImports = listOf(
        "import com.connect.mobile.sos.trigger.",
        "import com.connect.mobile.sos.",
    )

    @Test
    fun pureTriggerCoreFilesHaveNoAndroidDependencies() {
        val dir = File("src/main/java/com/connect/mobile/sos/trigger")
        val files = dir.listFiles { f ->
            f.isFile && f.extension == "kt" && f.name != LISTENER_FILE
        }.orEmpty()
        assertTrue("sos/trigger çekirdek dosyaları bulunamadı: ${dir.absolutePath}", files.size >= 3)

        val badImports = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") ||
                    t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    t.startsWith("import com.connect.mobile.sos.trigger.system.") ||
                    (t.startsWith("import com.connect.mobile.") && allowedAppImports.none { t.startsWith(it) })
            }
        }
        assertTrue("android/uygulama bağımlılığı içeren dosyalar: $badImports", badImports.isEmpty())

        val inlineOffenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                "${f.name}:${i + 1}".takeIf { qualified.containsMatchIn(codeOnly(line)) }
            }
        }
        assertTrue("tam nitelikli android/R kullanımı: $inlineOffenders", inlineOffenders.isEmpty())
    }

    @Test
    fun notificationListenerNeverReadsMessageContentOrDumpsRawStatus() {
        val dir = File("src/main/java/com/connect/mobile/sos/trigger")
        val targets = listOf(
            File(dir, LISTENER_FILE),
            File(dir, "EarthquakeNotificationFilter.kt"),
        )
        assertTrue(targets.all { it.isFile })

        val violations = targets.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                "${f.name}:${i + 1}".takeIf { forbiddenNotificationReads.containsMatchIn(codeOnly(line)) }
            }
        }
        assertTrue("AC-22 ihlali (bildirim içeriği okunmamalı/ham loglanmamalı): $violations", violations.isEmpty())
    }

    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }

    private companion object {
        const val LISTENER_FILE = "EarthquakeNotificationListener.kt"
    }
}
