package com.connect.mobile.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-86 (#3): `strings_readiness.xml` EN/TR eşliği. Ham XML okunur (aapt'tan önce): anahtar kümeleri eşit,
 * boş metin yok, biçim argümanları (`%1$s`, `%2$d`) aynı ve metinlerde kaçışsız `'` / `"` yok (aapt ya
 * hata verir ya da karakteri sessizce siler). Dosya yolu app/ dizinine görelidir.
 */
class ReadinessStringsParityTest {
    private val stringElement = Regex("""<string\s+name="([^"]+)"\s*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val formatArg = Regex("""%\d+\$[a-z]""")
    private val unescapedQuote = Regex("""(?<!\\)['"]""")

    private fun load(dir: String): Map<String, String> {
        val file = File("src/main/res/$dir/strings_readiness.xml")
        assertTrue("bulunamadı: ${file.absolutePath}", file.isFile)
        val entries = stringElement.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val keys = entries.map { it.first }
        assertEquals("$dir: tekrarlanan anahtar", keys.toSet().size, keys.size)
        return entries.toMap()
    }

    private val en = load("values")
    private val tr = load("values-tr")

    @Test fun keySetsMatch() {
        assertTrue("metin sayısı beklenenden az: ${en.size}", en.size >= 50)
        assertEquals("yalnızca EN: ${en.keys - tr.keys}, yalnızca TR: ${tr.keys - en.keys}", en.keys, tr.keys)
        assertTrue(en.keys.all { it.startsWith("readiness_") })
    }

    @Test fun noEmptyText() {
        val empty = (en.filterValues { it.isBlank() }.keys.map { "values/$it" }) +
            (tr.filterValues { it.isBlank() }.keys.map { "values-tr/$it" })
        assertTrue("boş metinler: $empty", empty.isEmpty())
    }

    @Test fun formatArgumentsMatch() {
        for ((key, text) in en) {
            val enArgs = formatArg.findAll(text).map { it.value }.sorted().toList()
            val trArgs = formatArg.findAll(tr.getValue(key)).map { it.value }.sorted().toList()
            assertEquals("biçim argümanları farklı: $key", enArgs, trArgs)
        }
        assertEquals(listOf("%1\$s", "%2\$d"), formatArg.findAll(en.getValue("readiness_device_android")).map { it.value }.toList())
    }

    @Test fun quotesAreEscaped() {
        val offenders = en.filterValues { unescapedQuote.containsMatchIn(it) }.keys.map { "values/$it" } +
            tr.filterValues { unescapedQuote.containsMatchIn(it) }.keys.map { "values-tr/$it" }
        assertTrue("kaçışsız ' veya \" olan metinler: $offenders", offenders.isEmpty())
    }
}
