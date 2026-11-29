package com.connect.mobile.protocol

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-84 (#1): protocol paketi saf Kotlin kalmalı (android/androidx bağımlılığı yok). Böylece codec
 * JVM'de test edilir ve sözleşme platformdan bağımsız kalır. Dosya yolu app/ dizinine görelidir
 * (NetworkSecurityConfigTest ile aynı desen).
 */
class ProtocolPurityTest {
    @Test fun protocolSourcesHaveNoAndroidImports() {
        val dir = File("src/main/java/com/connect/mobile/protocol")
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue("protocol kaynakları bulunamadı: ${dir.absolutePath}", files.size >= 5)
        val offenders = files.filter { f ->
            f.readLines().any { line ->
                val t = line.trim()
                t.startsWith("import android.") || t.startsWith("import androidx.") ||
                    (t.startsWith("import com.connect.mobile.") && !t.startsWith("import com.connect.mobile.protocol."))
            }
        }
        assertTrue("android/uygulama bağımlılığı olan protocol dosyaları: $offenders", offenders.isEmpty())
    }
}
