package com.connect.mobile.rescuer.scan

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-89: `rescuer/scan/` çekirdek sınıfları (Android Service olan `RescuerScanService.kt`
 * hariç) saf Kotlin kalmalıdır (`android.*`, `androidx.*`, `R`, `rescuer.scan.system.*`,
 * `ble.scan.system.*` yok).
 */
class RescuerScanPurityTest {
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")

    private val allowedAppImports = listOf(
        "import com.connect.mobile.rescuer.scan.",
        "import com.connect.mobile.ble.scan.",
        "import com.connect.mobile.protocol.",
        "import com.connect.mobile.data.victims.",
        "import com.connect.mobile.readiness.",
        "import com.connect.mobile.util.AppLogger",
    )

    @Test
    fun scanCoreFilesHaveNoAndroidDependencies() {
        val dir = File("src/main/java/com/connect/mobile/rescuer/scan")
        val files = dir.listFiles { f ->
            f.isFile && f.extension == "kt" && f.name != ANDROID_SERVICE_FILE
        }.orEmpty()
        assertTrue("rescuer/scan çekirdek dosyaları bulunamadı: ${dir.absolutePath}", files.size >= 6)

        val badImports = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") ||
                    t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    t.startsWith("import com.connect.mobile.rescuer.scan.system.") ||
                    t.startsWith("import com.connect.mobile.ble.scan.system.") ||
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

    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }

    private companion object {
        const val ANDROID_SERVICE_FILE = "RescuerScanService.kt"
    }
}
