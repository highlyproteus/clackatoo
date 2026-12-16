// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.clackatoo

import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The emoji search over the lists that ship in assets/emoji_search. */
class EmojiSearchTest {
    private val folder = File("src/main/assets/emoji_search")
    private fun index(language: String) =
        File(folder, "$language.txt").useLines { EmojiSearchIndex(it, Locale.forLanguageTag(language)) }
    private val english = listOf(index("en"))
    private val spanish = listOf(index("es"), index("en"))
    private fun find(query: String, indexes: List<EmojiSearchIndex> = english, recents: List<String> = emptyList()) =
        EmojiSearch.search(indexes, query, recents)

    @Test fun `the emoji named by the query comes first`() {
        assertEquals("🍕", find("pizza").first())
        assertEquals("🔥", find("fire").first())
        assertEquals("🐈", find("cat").first())
        assertEquals("👋", find("hi").first())
    }

    @Test fun `the start of a word is enough, in any case`() {
        assertEquals("🍕", find("piz").first())
        assertEquals("🍕", find("PIZZA").first())
    }

    @Test fun `every term has to find the emoji`() {
        assertEquals(listOf("👍"), find("thumbs up"))
        assertEquals("❤️", find("red heart").first())
        assertEquals(listOf("🇲🇽"), find("flag mexico"))
        assertTrue(find("pizza moon").isEmpty())
    }

    @Test fun `keywords find emoji whose name does not hold the word`() {
        assertContains(find("lol").take(9), "😂")
        assertContains(find("love"), "❤️")
        assertEquals("👍", find("+1").first())
    }

    @Test fun `a part of a hyphenated name is found, below whole words`() {
        val no = find("no")
        assertEquals("⛔", no.first()) // "no entry"
        assertTrue(no.indexOf("🙈") > no.indexOf("⛔")) // "see-no-evil monkey"
        assertContains(find("heart"), "😍") // "smiling face with heart-eyes"
    }

    @Test fun `a country flag is found by its country code`() {
        assertEquals("🇺🇸", find("us").first())
        assertEquals(listOf("🧑‍🎄", "🇲🇽"), find("mx").take(2)) // "Mx Claus" is a name, the country code a keyword
    }

    @Test fun `one typing mistake is forgiven when nothing else is found`() {
        assertEquals(listOf("🍕"), find("piza").take(1), "a letter missing")
        assertEquals(listOf("🍕"), find("pizzza").take(1), "a letter too many")
        assertEquals(listOf("🍕"), find("pziza").take(1), "two letters swapped")
        assertEquals(listOf("🍕"), find("pezza").take(1), "a wrong letter")
        assertContains(find("hart"), "❤️")
        assertTrue(find("xqzv").isEmpty())
        assertTrue(find("pza").isEmpty(), "three letters are too few to guess")
    }

    @Test fun `a word that finds something is not taken for a mistake`() {
        // "car" is a word; with a mistake allowed it would also be "cat"
        assertFalse("🐈" in find("car"))
    }

    @Test fun `emoji picked lately move up, the latest first`() {
        assertTrue(find("heart").indexOf("❤️") > 0)
        assertEquals("❤️", find("heart", recents = listOf("😀", "❤️")).first())
        assertEquals(listOf("💙", "❤️"), find("heart", recents = listOf("💙", "❤️")).take(2))
    }

    @Test fun `an empty query gives the emoji picked lately`() {
        assertEquals(listOf("😀", "❤️"), find("  ", recents = listOf("😀", "❤️")))
        assertTrue(find("").isEmpty())
    }

    @Test fun `another language is searched with its own words, without accents, and with the English ones`() {
        assertContains(find("corazón", spanish).take(9), "❤️")
        assertEquals(find("corazón", spanish), find("corazon", spanish))
        assertEquals("🐕", find("perro", spanish).first())
        assertEquals("🔥", find("fire", spanish).first())
        assertFalse("🐕" in find("perro"), "English alone has no Spanish words")
    }

    @Test fun `a keyboard language searches its own list and English, or English if it is written in Latin letters`() {
        val bundled = folder.list()!!.map { it.removeSuffix(".txt") }.toSet()
        assertEquals(listOf("es", "en"), EmojiSearch.languagesFor(Locale.forLanguageTag("es-MX"), bundled))
        assertEquals(listOf("en"), EmojiSearch.languagesFor(Locale.forLanguageTag("en-GB"), bundled))
        assertEquals(listOf("ru", "en"), EmojiSearch.languagesFor(Locale.forLanguageTag("ru"), bundled))
        assertEquals(listOf("en"), EmojiSearch.languagesFor(Locale.forLanguageTag("cs"), bundled))
        assertEquals(emptyList(), EmojiSearch.languagesFor(Locale.forLanguageTag("uk"), bundled))
        assertEquals(emptyList(), EmojiSearch.languagesFor(Locale.forLanguageTag("ar"), bundled))
        assertEquals(emptyList(), EmojiSearch.languagesFor(Locale.forLanguageTag("es"), emptySet()))
    }

    @Test fun `every emoji of the emoji keyboard can be found in English`() {
        // a new emoji in assets/emoji without a new run of tools/emoji-search/generate.py could never be found
        val listed = File(folder, "en.txt").readLines().map { it.substringBefore('\t') }.toSet()
        val categories = File("src/main/assets/emoji").listFiles()!!
            .filter { it.name != "minApi.txt" && it.name != "EMOTICONS.txt" }
        assertEquals(9, categories.size)
        val missing = categories.flatMap { it.readLines() }.map { it.substringBefore(' ') }
            .filter { it.isNotEmpty() && it !in listed }
            .filterNot { it.codePointCount(0, it.length) == 1 && it.codePointAt(0) in 0x1F1E6..0x1F1FF } // halves of a flag
        assertEquals(emptyList(), missing)
    }

    @Test fun `every list has a name for each of its emoji`() {
        for (file in folder.listFiles()!!) {
            val lines = file.readLines()
            assertTrue(lines.size > 1900, file.name)
            for (line in lines) {
                val fields = line.split('\t')
                assertTrue(fields.size == 3 && fields[0].isNotEmpty() && fields[1].isNotBlank(), "${file.name}: $line")
            }
        }
    }
}
