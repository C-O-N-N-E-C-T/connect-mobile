package com.connect.mobile.sos.broadcast

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-88: `sos/broadcast/` kök paketi saf Kotlin kalmalı (android/androidx/R yok); yayıncının tüm kuralları
 * JVM'de test edilir. Android bağdaştırıcıları `sos/broadcast/system/` alt klasöründedir ve denetim dışıdır
 * (listeleme özyinelemeli değil). StandbyPurityTest deseni.
 */
class BroadcastPurityTest {
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bcom\.connect\.mobile\.R\b""")

    private val allowedAppImports = listOf(
        "import com.connect.mobile.sos.",
        "import com.connect.mobile.protocol.",
        "import com.connect.mobile.readiness.RadioState",
        "import com.connect.mobile.auth.grant.MonotonicClock",
        "import com.connect.mobile.util.AppLogger",
    )

    @Test fun broadcastRootSourcesHaveNoAndroidImports() {
        val dir = File("src/main/java/com/connect/mobile/sos/broadcast")
        val files = dir.listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        assertTrue("sos/broadcast kaynakları bulunamadı: ${dir.absolutePath}", files.size >= 4)
        val offenders = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") || t.startsWith("import androidx.") ||
                    t.startsWith("import com.connect.mobile.R") ||
                    (t.startsWith("import com.connect.mobile.") && allowedAppImports.none { t.startsWith(it) }) ||
                    t.startsWith("import com.connect.mobile.sos.broadcast.system.") ||
                    t.startsWith("import com.connect.mobile.sos.standby.system.") ||
                    t.startsWith("import com.connect.mobile.sos.service.")
            }
        }
        assertTrue("android/uygulama bağımlılığı olan sos/broadcast dosyaları: $offenders", offenders.isEmpty())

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
        assertTrue(qualified.containsMatchIn(codeOnly("val x = android.bluetooth.BluetoothAdapter.STATE_ON")))
        assertTrue(!qualified.containsMatchIn(codeOnly(" * `android.bluetooth.le.AdvertisingSet` yorumda serbest")))
    }
}
