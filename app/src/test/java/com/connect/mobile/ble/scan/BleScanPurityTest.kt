package com.connect.mobile.ble.scan

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-107 (T-8.5): `ble/scan/` çekirdek sınıfları (`ble/scan/system/` hariç) saf Kotlin kalmalıdır
 * (`android.*`, `androidx.*`, `R`, `ble.scan.system.*`, `rescuer.*` yok).
 */
class BleScanPurityTest {
    private val qualified = Regex("""\b(?:android|androidx)\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")

    private val allowedAppImports = listOf(
        "import com.connect.mobile.ble.scan.",
    )

    @Test
    fun sharedScanCoreFilesHaveNoAndroidOrFeatureDependencies() {
        val dir = File("src/main/java/com/connect/mobile/ble/scan")
        val files = dir.listFiles { f ->
            f.isFile && f.extension == "kt"
        }.orEmpty()
        assertTrue("ble/scan çekirdek dosyaları bulunamadı: ${dir.absolutePath}", files.size >= 4)

        val badImports = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") ||
                    t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    t.startsWith("import com.connect.mobile.ble.scan.system.") ||
                    (t.startsWith("import com.connect.mobile.") && allowedAppImports.none { t.startsWith(it) })
            }
        }
        assertTrue("android/sistem/özellik bağımlılığı içeren dosyalar: $badImports", badImports.isEmpty())

        val inlineOffenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                "${f.name}:${i + 1}".takeIf { qualified.containsMatchIn(codeOnly(line)) }
            }
        }
        assertTrue("tam nitelikli android/R kullanımı: $inlineOffenders", inlineOffenders.isEmpty())
    }

    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }
}
