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

    /** OSP-104 (S6-5, T-5.11, AC-S6-5.2): onay ve durum ekranının anahtarları iki dilde de var. */
    @Test fun s65ScreenKeysExist() {
        val required = setOf(
            "relay_title", "relay_intro",
            "relay_risk_unencrypted", "relay_risk_public", "relay_risk_battery",
            "relay_risk_no_guarantee", "relay_risk_own_sos",
            "relay_consent_checkbox", "relay_consent_accept", "relay_switch",
            "relay_status_off", "relay_status_starting", "relay_status_active",
            "relay_status_battery_low", "relay_status_battery_unknown", "relay_status_bt_off",
            "relay_status_permission", "relay_status_notification_permission",
            "relay_status_own_sos", "relay_status_error",
            "relay_entry_battery", "relay_grant_permission", "relay_open_settings",
            "relay_withdraw", "relay_withdraw_dialog_title", "relay_withdraw_dialog_text",
            "relay_view_disclosure", "relay_save_error", "relay_home_tile", "relay_home_tile_desc",
        )
        assertTrue("EN eksik: ${required - en.keys}", en.keys.containsAll(required))
        assertTrue("TR eksik: ${required - tr.keys}", tr.keys.containsAll(required))
    }

    /** OSP-104 (T-5.11): TR metni EN'in kopyası değil (çevrilmemiş metin kalmasın). Özel adlar hariç. */
    @Test fun trIsTranslated() {
        val properNouns = emptySet<String>()
        val untranslated = en.keys.filter { k -> k !in properNouns && tr[k] == en[k] }
        assertTrue("TR'de EN ile aynı kalan metinler: $untranslated", untranslated.isEmpty())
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
