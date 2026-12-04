package com.connect.mobile.sos.standby

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-87 (#4): `sos/standby/` kök paketi saf Kotlin kalmalı (android/androidx/R yok); durum makinesi,
 * geri yükleme ve öz denetim kuralları JVM'de test edilir. Android bağdaştırıcıları `sos/standby/system/`
 * alt klasöründedir ve denetim dışıdır (listeleme özyinelemeli değil). ReadinessPurityTest deseni.
 *
 * Tek istisna [WIRING_FILE]: AppContainer'ın tek satırla çağırdığı bağlama dosyası (tasarım §6.2 onu
 * bu pakette ister) Context alır; içinde iş kuralı yoktur.
 */
class StandbyPurityTest {
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")

    private val allowedAppImports = listOf(
        "import com.connect.mobile.sos.",
        "import com.connect.mobile.protocol.",
        "import com.connect.mobile.readiness.",
        "import com.connect.mobile.auth.grant.MonotonicClock",
        "import com.connect.mobile.util.AppLogger",
    )

    @Test fun standbyRootSourcesHaveNoAndroidImports() {
        val dir = File("src/main/java/com/connect/mobile/sos/standby")
        val files = dir.listFiles { f -> f.isFile && f.extension == "kt" && f.name != WIRING_FILE }.orEmpty()
        assertTrue("sos/standby kaynakları bulunamadı: ${dir.absolutePath}", files.size >= 6)
        val offenders = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") || t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    (t.startsWith("import com.connect.mobile.") && allowedAppImports.none { t.startsWith(it) }) ||
                    t.startsWith("import com.connect.mobile.sos.standby.system.") ||
                    t.startsWith("import com.connect.mobile.sos.service.")
            }
        }
        assertTrue("android/uygulama bağımlılığı olan sos/standby dosyaları: $offenders", offenders.isEmpty())

        val inlineOffenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> "${f.name}:${i + 1}".takeIf { qualified.containsMatchIn(codeOnly(line)) } }
        }
        assertTrue("tam nitelikli android/R kullanımı: $inlineOffenders", inlineOffenders.isEmpty())
    }

    /** Yorum satırlarını ve string sabitlerini çıkarır. */
    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }

    @Test fun inlineCheckCatchesQualifiedNames() {
        assertTrue(qualified.containsMatchIn(codeOnly("val x = android.os.SystemClock.elapsedRealtime()")))
        assertTrue(!qualified.containsMatchIn(codeOnly(" * `android.os.PowerManager` yorumda serbest")))
    }

    private companion object {
        const val WIRING_FILE = "StandbyModule.kt"
    }
}
