package com.connect.mobile.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-100 (S6-1, AC-S6-1.8): `strings_relay.xml` EN/TR eşliği (StandbyStringsParityTest'in kopyası). Ham XML
 * okunur: anahtar kümeleri eşit, hepsi `relay_` önekli, boş metin yok, kaçışsız `'` / `"` yok ve biçim
 * yer tutucuları (%1$s gibi) iki dilde aynı. S6-5 ekran metinlerini aynı dosyaya ekleyecek; test onları da kapsar.
 * Dosya yolu app/ dizinine görelidir.
 */
class RelayStringsParityTest {
    private val stringElement = Regex("""<string\s+name="([^"]+)"\s*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val unescapedQuote = Regex("""(?<!\\)['"]""")
    private val placeholder = Regex("""%\d+\$[sd]""")

    private fun load(dir: String): Map<String, String> {
        val file = File("src/main/res/$dir/strings_relay.xml")
        assertTrue("bulunamadı: ${file.absolutePath}", file.isFile)
        val entries = stringElement.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val keys = entries.map { it.first }
        assertEquals("$dir: tekrarlanan anahtar", keys.toSet().size, keys.size)
        return entries.toMap()
    }

    private val en = load("values")
    private val tr = load("values-tr")

    @Test fun keySetsMatch() {
        assertTrue("metin sayısı beklenenden az: ${en.size}", en.size >= 4)
        assertEquals("yalnızca EN: ${en.keys - tr.keys}, yalnızca TR: ${tr.keys - en.keys}", en.keys, tr.keys)
        assertTrue(en.keys.all { it.startsWith("relay_") })
    }

    @Test fun s63NotificationKeysExist() {
        // S6-3 servisinin kullanacağı bildirim metinleri (story S6-1).
        val required = setOf(
            "relay_channel_name",
            "relay_notification_title",
            "relay_notification_text",
            "relay_notification_suspended",
        )
        assertTrue("eksik: ${required - en.keys}", en.keys.containsAll(required))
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

    @Test fun placeholdersMatch() {
        val mismatched = en.keys.filter { k ->
            placeholder.findAll(en.getValue(k)).map { it.value }.sorted().toList() !=
                placeholder.findAll(tr[k].orEmpty()).map { it.value }.sorted().toList()
        }
        assertTrue("yer tutucuları farklı: $mismatched", mismatched.isEmpty())
    }
}
