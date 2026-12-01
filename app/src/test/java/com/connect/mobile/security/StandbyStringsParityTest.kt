package com.connect.mobile.security

import com.connect.mobile.sos.standby.SelfCheckReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-87 (#4): `strings_standby.xml` EN/TR eşliği (ReadinessStringsParityTest deseni). Ham XML okunur:
 * anahtar kümeleri eşit, boş metin yok, metinlerde kaçışsız `'` / `"` yok ve her öz denetim nedeninin
 * bir metni var. Dosya yolu app/ dizinine görelidir.
 */
class StandbyStringsParityTest {
    private val stringElement = Regex("""<string\s+name="([^"]+)"\s*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val unescapedQuote = Regex("""(?<!\\)['"]""")

    private fun load(dir: String): Map<String, String> {
        val file = File("src/main/res/$dir/strings_standby.xml")
        assertTrue("bulunamadı: ${file.absolutePath}", file.isFile)
        val entries = stringElement.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val keys = entries.map { it.first }
        assertEquals("$dir: tekrarlanan anahtar", keys.toSet().size, keys.size)
        return entries.toMap()
    }

    private val en = load("values")
    private val tr = load("values-tr")

    @Test fun keySetsMatch() {
        assertTrue("metin sayısı beklenenden az: ${en.size}", en.size >= 18)
        assertEquals("yalnızca EN: ${en.keys - tr.keys}, yalnızca TR: ${tr.keys - en.keys}", en.keys, tr.keys)
        assertTrue(en.keys.all { it.startsWith("standby_") })
    }

    @Test fun noEmptyText() {
        val empty = en.filterValues { it.isBlank() }.keys.map { "values/$it" } +
            tr.filterValues { it.isBlank() }.keys.map { "values-tr/$it" }
        assertTrue("boş metinler: $empty", empty.isEmpty())
    }

    @Test fun quotesAreEscaped() {
        val offenders = en.filterValues { unescapedQuote.containsMatchIn(it) }.keys.map { "values/$it" } +
            tr.filterValues { unescapedQuote.containsMatchIn(it) }.keys.map { "values-tr/$it" }
        assertTrue("kaçışsız ' veya \" olan metinler: $offenders", offenders.isEmpty())
    }

    @Test fun everySelfCheckReasonHasText() {
        val reasonKeys = en.keys.filter { it.startsWith("standby_health_reason_") }
        assertEquals(SelfCheckReason.entries.size, reasonKeys.size)
    }
}
