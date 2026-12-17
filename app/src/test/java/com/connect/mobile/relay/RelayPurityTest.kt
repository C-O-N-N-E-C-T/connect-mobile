package com.connect.mobile.relay

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-100 (S6-1, AC-S6-1.8, §6.6): `relay/` çekirdeği saf Kotlin kalmalı. relay/ altındaki hiçbir dosya
 * (relay/system/ HARİÇ; Android bağdaştırıcıları S6-3'te oraya gelir) android.*, androidx.* (Room dahil),
 * java.io.File ya da uygulamanın R sınıfını içe aktaramaz. Uygulama içinden yalnızca saf sözleşmeler izinli:
 * protocol paketi (alt paketleriyle) ve tam adıyla SosState, AppMode, AdvPhase. ProtocolPurityTest / BroadcastPurityTest deseni; ek olarak alt
 * klasörler de (system/ hariç) özyinelemeli taranır ki S6-2'nin ekleyeceği alt paketler de denetlensin.
 */
class RelayPurityTest {
    private val root = File("src/main/java/com/connect/mobile/relay")

    /** Tam nitelikli kullanım (import'suz): android.x.Y, androidx.x.Y, java.io.File, com.connect.mobile.R. */
    private val qualified = Regex("""\bandroidx?\.[a-z]+\.[A-Za-z]|\bjava\.io\.File\b|\bcom\.connect\.mobile\.R\b""")

    /**
     * Uygulama içinden TAM ADIYLA izinli tekil sözleşmeler. Önek değil tam eşleşme: "sos.SosState" izni
     * yanlışlıkla "sos.SosStateStore" gibi başka bir sınıfı da kapsamasın.
     */
    private val allowedAppClasses = setOf(
        "com.connect.mobile.sos.SosState",
        "com.connect.mobile.mode.AppMode",
        "com.connect.mobile.sos.broadcast.AdvPhase",
        "com.connect.mobile.sos.broadcast.AdvParams",
        "com.connect.mobile.sos.broadcast.BleAdvertiserPort",
        "com.connect.mobile.sos.broadcast.BleCallbacks",
        "com.connect.mobile.sos.broadcast.BleFailure",
        "com.connect.mobile.sos.broadcast.BleStatus",
        "com.connect.mobile.ble.scan.BleScannerPort",
        "com.connect.mobile.ble.scan.ScanStartThrottle",
        "com.connect.mobile.ble.scan.ScanRestartPolicy",
    )

    /** Altındaki her şey izinli paketler (saf paketler; relay.system. ayrıca yasaklanır). */
    private val allowedAppPackages = listOf(
        "com.connect.mobile.relay.",
        "com.connect.mobile.protocol.",
    )

    private fun relayFiles(): List<File> = root.walkTopDown()
        .onEnter { dir -> dir == root || dir.name != "system" || dir.parentFile != root }
        .filter { it.isFile && it.extension == "kt" }
        .toList()

    /** Bir import satırı yasaksa true. */
    private fun isForbiddenImport(line: String): Boolean {
        val t = line.trim()
        if (!t.startsWith("import ")) return false
        // İçe aktarılan tam ad: "import a.b.C as D" ve sondaki ";" ayıklanır.
        val fqn = t.removePrefix("import ").substringBefore(" as ").removeSuffix(";").trim()
        return fqn.startsWith("android.") || fqn.startsWith("androidx.") ||
            fqn.startsWith("java.io.File") ||
            fqn == "com.connect.mobile.R" || fqn.startsWith("com.connect.mobile.R.") ||
            fqn.startsWith("com.connect.mobile.relay.system.") ||
            (
                fqn.startsWith("com.connect.mobile.") &&
                    fqn !in allowedAppClasses &&
                    allowedAppPackages.none { fqn.startsWith(it) }
                )
    }

    @Test fun relayCoreHasNoAndroidImports() {
        val files = relayFiles()
        assertTrue("relay kaynakları bulunamadı: ${root.absolutePath}", files.size >= 5)
        val offenders = files.filter { f -> f.readLines().any(::isForbiddenImport) }.map { it.name }
        assertTrue("android/Room/File bağımlılığı olan relay dosyaları: $offenders", offenders.isEmpty())

        val inlineOffenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> "${f.name}:${i + 1}".takeIf { qualified.containsMatchIn(codeOnly(line)) } }
        }
        assertTrue("tam nitelikli android/File/R kullanımı: $inlineOffenders", inlineOffenders.isEmpty())
    }

    /** Denetimin kendisinin çalıştığını gösterir (yanlışlıkla her şeyi geçiren bir desen olmasın). */
    @Test fun checksCatchTypicalViolations() {
        assertTrue(isForbiddenImport("import android.util.Log"))
        assertTrue(isForbiddenImport("import androidx.room.Entity"))
        assertTrue(isForbiddenImport("import java.io.File"))
        assertTrue(isForbiddenImport("import com.connect.mobile.R"))
        assertTrue(isForbiddenImport("import com.connect.mobile.sos.standby.StandbySosController"))
        // Tam eşleşme: izinli SosState'in önekini taşıyan başka sınıf reddedilir.
        assertTrue(isForbiddenImport("import com.connect.mobile.sos.SosStateStore"))
        assertTrue(isForbiddenImport("import com.connect.mobile.mode.AppModeRepository"))
        assertTrue(isForbiddenImport("import com.connect.mobile.relay.system.RelayService"))
        assertTrue(!isForbiddenImport("import com.connect.mobile.sos.SosState"))
        assertTrue(!isForbiddenImport("import com.connect.mobile.sos.broadcast.AdvPhase"))
        assertTrue(!isForbiddenImport("import com.connect.mobile.relay.RelayConfig"))
        assertTrue(!isForbiddenImport("import com.connect.mobile.protocol.SosProtocol"))
        assertTrue(!isForbiddenImport("import kotlinx.coroutines.flow.StateFlow"))
        assertTrue(qualified.containsMatchIn(codeOnly("val f = java.io.File(\"x\")")))
        assertTrue(!qualified.containsMatchIn(codeOnly(" * `android.bluetooth.le.ScanSettings` yorumda serbest")))
    }

    @Test fun systemSubfolderIsExcludedButOtherSubfoldersAreScanned() {
        val names = relayFiles().map { it.relativeTo(root).path }
        assertTrue(names.none { it.startsWith("system${File.separator}") })
    }

    // --- OSP-102 (S6-3, T-3.6, AC-S6-3.4): aktarıcı gövdeyi hiç çözmez ---

    /** relay/ altındaki BÜTÜN Kotlin dosyaları; system/ DAHİL (Android bağdaştırıcıları da gövdeyi çözemez). */
    private fun allRelayFiles(): List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** SosCodec.decode / decodePayload çağrısı ya da SosCodec içe aktarımı (yalnızca kod; yorum ve string hariç). */
    private val bodyDecode = listOf(
        Regex("""\bSosCodec\s*\.\s*decode\b"""),
        Regex("""\bdecodePayload\b"""),
        Regex("""^import\s+com\.connect\.mobile\.protocol\.SosCodec\b"""),
    )

    private fun decodesBody(line: String): Boolean {
        val code = codeOnly(line)
        return bodyDecode.any { it.containsMatchIn(code) }
    }

    @Test fun relayNeverDecodesBody() {
        val files = allRelayFiles()
        assertTrue("relay/system/ taranmalı", files.any { it.parentFile?.name == "system" })
        val offenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> "${f.name}:${i + 1}".takeIf { decodesBody(line) } }
        }
        assertTrue("relay/ gövdeyi çözüyor (SosCodec.decode/decodePayload): $offenders", offenders.isEmpty())
    }

    /** T-3.6 denetiminin kendisi çalışıyor: çağrıyı yakalar, yorumdaki adı yakalamaz. */
    @Test fun bodyDecodeCheckCatchesTypicalViolations() {
        assertTrue(decodesBody("val r = SosCodec.decode(companyId, data)"))
        assertTrue(decodesBody("    val p = SosCodec . decode(c, d) // yorum"))
        assertTrue(decodesBody("val body = SosCodec.decodePayload(payload)"))
        assertTrue(decodesBody("import com.connect.mobile.protocol.SosCodec"))
        assertTrue(decodesBody("import com.connect.mobile.protocol.SosCodec.decode"))
        assertTrue(!decodesBody(" * Kontroller SosCodec.decode ile AYNI sırada yapılır"))
        assertTrue(!decodesBody("// SosCodec.decodePayload burada çağrılmaz"))
        assertTrue(!decodesBody("log(\"SosCodec.decode\")"))
        assertTrue(!decodesBody("val h = RelayHeaderParser.parse(companyId, data)"))
    }

    /** Yorum satırlarını ve string sabitlerini çıkarır. */
    private fun codeOnly(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        return t.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//")
    }
}
