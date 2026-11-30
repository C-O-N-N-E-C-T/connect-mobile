package com.connect.mobile.readiness

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-86 (#3): `readiness/` kök paketi saf Kotlin kalmalı (android/androidx yok); evaluator ve kapı JVM'de
 * test edilir ve OSP-87 servisi UI'sız kullanır. Tek Android bağımlı okuma noktası `readiness/system/`
 * alt klasörüdür ve bu denetimin dışındadır (listeleme özyinelemeli değil). ProtocolPurityTest deseni.
 */
class ReadinessPurityTest {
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
    }
}
