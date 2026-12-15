package com.connect.mobile.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-93 (#11): `strings_victims.xml` EN/TR eşliği ve AC-13 kuralı. Anahtar kümeleri eşit, boş metin yok,
 * biçim argümanları aynı, kaçışsız tırnak yok ve hiçbir metin ölüme işaret etmiyor ("deceased" yasak).
 * Ham XML okunur; dosya yolu app/ dizinine görelidir.
 */
class VictimsStringsParityTest {
    private val stringElement = Regex("""<string\s+name="([^"]+)"\s*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val formatArg = Regex("""%\d+\$[a-z]""")
    private val unescapedQuote = Regex("""(?<!\\)['"]""")
    private val deathWording = Regex("""deceas|\bdead\b|\bdied\b|\bdeath\b|\bölü|\bvefat|\bölüm""", RegexOption.IGNORE_CASE)

    private fun load(dir: String): Map<String, String> {
        val file = File("src/main/res/$dir/strings_victims.xml")
        assertTrue("bulunamadı: ${file.absolutePath}", file.isFile)
        val entries = stringElement.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val keys = entries.map { it.first }
        assertEquals("$dir: tekrarlanan anahtar", keys.toSet().size, keys.size)
        return entries.toMap()
    }

    private val en = load("values")
    private val tr = load("values-tr")

    @Test fun keySetsMatchAndUseVictimsPrefix() {
        assertEquals("yalnızca EN: ${en.keys - tr.keys}, yalnızca TR: ${tr.keys - en.keys}", en.keys, tr.keys)
        assertTrue(en.keys.all { it.startsWith("victims_") })
    }

    @Test fun noEmptyText() {
        val empty = en.filterValues { it.isBlank() }.keys + tr.filterValues { it.isBlank() }.keys
        assertTrue("boş metinler: $empty", empty.isEmpty())
    }

    @Test fun formatArgumentsMatch() {
        for ((key, text) in en) {
            val enArgs = formatArg.findAll(text).map { it.value }.sorted().toList()
            val trArgs = formatArg.findAll(tr.getValue(key)).map { it.value }.sorted().toList()
            assertEquals("biçim argümanları farklı: $key", enArgs, trArgs)
        }
    }

    @Test fun quotesAreEscaped() {
        val offenders = en.filterValues { unescapedQuote.containsMatchIn(it) }.keys +
            tr.filterValues { unescapedQuote.containsMatchIn(it) }.keys
        assertTrue("kaçışsız tırnak: $offenders", offenders.isEmpty())
    }

    @Test fun noTextImpliesDeath() {
        // AC-13: kurtarıcı arayüzünde ölüm ya da ölümü ima eden hiçbir ifade olmamalı.
        val offenders = (en.entries + tr.entries).filter { deathWording.containsMatchIn(it.value) }.map { it.key }
        assertTrue("ölümü ima eden metinler: $offenders", offenders.isEmpty())
    }

    /** OSP-106 (S6-7, AC-S6-7.6): "Aktarıldı – N atlama" çoğulu iki dilde de var, "other" dahil ve sayıyı kullanır. */
    @Test fun relayedHopsPluralExistsInBothLanguages() {
        val plural = Regex("""<plurals\s+name="victims_relayed_hops"\s*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
        val item = Regex("""<item\s+quantity="([a-z]+)"\s*>(.*?)</item>""")
        for (dir in listOf("values", "values-tr")) {
            val body = plural.find(File("src/main/res/$dir/strings_victims.xml").readText())?.groupValues?.get(1)
            assertTrue("$dir: victims_relayed_hops yok", body != null)
            val items = item.findAll(body!!).associate { it.groupValues[1] to it.groupValues[2] }
            assertTrue("$dir: other yok", "other" in items)
            assertTrue("$dir: her öğe %d içermeli: $items", items.values.all { "%d" in it })
        }
    }
}
