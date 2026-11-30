package com.connect.mobile.readiness

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-86 (#3): `readiness/` kök paketi saf Kotlin kalmalı (android/androidx yok); evaluator ve kapı JVM'de
 * test edilir ve OSP-87 servisi UI'sız kullanır. Tek Android bağımlı okuma noktası `readiness/system/`
 * alt klasörüdür ve bu denetimin dışındadır (listeleme özyinelemeli değil). ProtocolPurityTest deseni.
 * İmportların yanında kod satırlarındaki tam nitelikli adlar da (ör. `android.os.Build.VERSION`,
 * `com.connect.mobile.R.string.x`) yakalanır; yorumlar ve string sabitleri (izin adları) hariç tutulur.
 */
class ReadinessPurityTest {
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")

    @Test fun readinessRootSourcesHaveNoAndroidImports() {
        val dir = File("src/main/java/com/connect/mobile/readiness")
        val files = dir.listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        assertTrue("readiness kaynakları bulunamadı: ${dir.absolutePath}", files.size >= 8)
        val offenders = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") || t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    (t.startsWith("import com.connect.mobile.") && !t.startsWith("import com.connect.mobile.readiness."))
            }
        }
        assertTrue("android/uygulama bağımlılığı olan readiness dosyaları: $offenders", offenders.isEmpty())

        val inlineOffenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> "${f.name}:${i + 1}".takeIf { qualified.containsMatchIn(codeOnly(line)) } }
        }
        assertTrue("tam nitelikli android/R kullanımı: $inlineOffenders", inlineOffenders.isEmpty())
    }

    /** Yorum satırlarını ve string sabitlerini çıkarır (izin adları "android.permission.X" serbesttir). */
    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }

    @Test fun inlineCheckCatchesQualifiedNamesButNotStrings() {
        assertTrue(qualified.containsMatchIn(codeOnly("val x = android.os.Build.VERSION.SDK_INT")))
        assertTrue(qualified.containsMatchIn(codeOnly("val s = com.connect.mobile.R.string.app_name")))
        assertTrue(!qualified.containsMatchIn(codeOnly("const val SCAN = \"android.permission.BLUETOOTH_SCAN\"")))
        assertTrue(!qualified.containsMatchIn(codeOnly(" * `android.os.Build` yorumda serbest")))
    }
}
