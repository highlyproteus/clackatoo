// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.clackatoo

import android.content.Context
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.utils.ScriptUtils
import helium314.keyboard.latin.utils.ScriptUtils.script
import java.text.Normalizer
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The words the emoji search looks in, for one language: Unicode CLDR's name and keywords of every emoji of the emoji
 * keyboard, in the keyboard's order. [lines] are those of a list in assets/emoji_search, written by
 * tools/emoji-search/generate.py (`<emoji> TAB <name> TAB <keyword>|<keyword>`; never edit them by hand).
 *
 * A term finds an emoji when a word of its name or one of its keywords starts with the term. Letters match whatever
 * their case and accents. The better the match, the higher the score: a whole word of the name (highest for a short
 * name), a part of a hyphenated name word, a whole keyword, the start of a name word, the start of a keyword.
 */
class EmojiSearchIndex(lines: Sequence<String>, private val locale: Locale) {
    private class Entry(
        val emoji: String, val nameWords: List<String>, val nameParts: List<String>, val keywords: List<String>
    ) {
        /** Finding the only word of "pizza" says more than finding one of the five of "face with tears of joy". */
        val nameWordScore = NAME_WORD + NAME_LENGTH_BONUS / nameWords.size
    }

    private val entries: List<Entry> = lines.mapNotNull { line ->
        val fields = line.split('\t')
        if (fields.size != 3) return@mapNotNull null
        val nameWords = words(fields[1])
        if (nameWords.isEmpty()) return@mapNotNull null
        val keywords = fields[2].split('|').flatMapTo(LinkedHashSet()) { keyword -> words(keyword).flatMap { parts(it) + it } }
        countryCode(fields[0])?.let { keywords.add(it) }
        Entry(fields[0], nameWords, nameWords.flatMap { parts(it) }, keywords.toList())
    }.toList()

    /** The terms of what the user typed. Every index gives as many, so their positions can be compared. */
    fun terms(query: String): List<String> = words(query)

    /** Whether [term] finds any emoji without a typing mistake. */
    fun finds(term: String): Boolean = entries.any { it.score(term) > 0f }

    /**
     * The emoji that every one of [terms] finds, in the keyboard's order, with the sum of the terms' scores. The terms
     * at the positions in [lenient] may have one typing mistake.
     */
    fun scores(terms: List<String>, lenient: Set<Int> = emptySet()): Map<String, Float> {
        val result = LinkedHashMap<String, Float>()
        if (terms.isEmpty()) return result
        for (entry in entries) {
            var sum = 0f
            for ((position, term) in terms.withIndex()) {
                val score = if (position in lenient) entry.lenientScore(term) else entry.score(term)
                if (score == 0f) {
                    sum = 0f
                    break
                }
                sum += score
            }
            if (sum > 0f) result[entry.emoji] = sum
        }
        return result
    }

    private fun Entry.score(term: String): Float = when {
        term in nameWords -> nameWordScore
        term in nameParts -> NAME_PART
        term in keywords -> KEYWORD
        nameWords.any { it.startsWith(term) } || nameParts.any { it.startsWith(term) } -> NAME_START
        keywords.any { it.startsWith(term) } -> KEYWORD_START
        else -> 0f
    }

    private fun Entry.lenientScore(term: String): Float = when {
        nameWords.any { oneMistake(it, term) } -> NAME_MISTAKE
        keywords.any { oneMistake(it, term) } -> KEYWORD_MISTAKE
        else -> 0f
    }

    /** [text] without case and accents, cut at spaces, each word without the punctuation around it. */
    private fun words(text: String): List<String> =
        fold(text, locale).split(SPACES).mapNotNull { word -> word.trim { it in EDGES }.ifEmpty { word }.ifEmpty { null } }

    companion object {
        private const val NAME_WORD = 8f
        private const val NAME_LENGTH_BONUS = 2f
        private const val NAME_PART = 7f
        private const val KEYWORD = 6f
        private const val NAME_START = 4f
        private const val KEYWORD_START = 3f
        private const val NAME_MISTAKE = 2f
        private const val KEYWORD_MISTAKE = 1f

        /** Shorter terms are too close to too many words to guess a typing mistake. */
        const val MIN_LENIENT_LENGTH = 4
        private val SPACES = Regex("\\s+")
        private const val EDGES = ",:;.!?()\"“”„«»¿¡'’"

        /** Lower case, and without the accents of Latin, Greek and Cyrillic letters ("corazon" finds "corazón"). */
        internal fun fold(text: String, locale: Locale): String {
            val lower = text.lowercase(locale)
            if (lower.all { it.code < 0x80 }) return lower
            return Normalizer.normalize(lower, Normalizer.Form.NFD).filterNot { it in '\u0300'..'\u036f' }
        }

        /** "heart" and "eyes" of "heart-eyes"; nothing for a word without a hyphen. */
        private fun parts(word: String): List<String> =
            if ('-' in word) word.split('-').filter { it.isNotEmpty() } else emptyList()

        /** "mx" for the flag of Mexico: a country flag is the two letters of its country code. */
        private fun countryCode(emoji: String): String? {
            if (emoji.codePointCount(0, emoji.length) != 2) return null
            val letters = intArrayOf(emoji.codePointAt(0), emoji.codePointBefore(emoji.length))
            if (letters.any { it !in 0x1F1E6..0x1F1FF }) return null
            return String(CharArray(2) { 'a' + (letters[it] - 0x1F1E6) })
        }

        /**
         * Whether [typed] is [word] with one letter wrong, missing, added or swapped with the next one. The first
         * letter has to be right: it rarely is the wrong one, and it keeps unrelated short words apart.
         */
        internal fun oneMistake(word: String, typed: String): Boolean {
            if (word.isEmpty() || typed.isEmpty() || word[0] != typed[0]) return false
            val shorter = minOf(word.length, typed.length)
            var same = 0
            while (same < shorter && word[same] == typed[same]) same++
            fun restEqual(inWord: Int, inTyped: Int) =
                word.length - inWord == typed.length - inTyped && word.regionMatches(inWord, typed, inTyped, word.length - inWord)
            return when (word.length - typed.length) {
                0 -> same == shorter || restEqual(same + 1, same + 1) ||
                    (same + 1 < shorter && word[same] == typed[same + 1] && word[same + 1] == typed[same] && restEqual(same + 2, same + 2))
                1 -> restEqual(same + 1, same)
                -1 -> restEqual(same, same + 1)
                else -> false
            }
        }
    }
}

/**
 * The emoji search without an emoji dictionary: which lists of assets/emoji_search a keyboard language searches, and
 * the search over them. Nothing typed here is stored or logged.
 */
object EmojiSearch {
    private const val FOLDER = "emoji_search"
    private const val ENGLISH = "en"

    /** More than the two rows of the search panel can hold in any orientation. */
    private const val LIMIT = 64

    /** An emoji picked lately moves up as far as a whole keyword is above the start of a keyword. */
    private const val RECENT = 3f

    private var bundled: Set<String>? = null
    private val loaded = HashMap<String, EmojiSearchIndex>()

    /**
     * The lists a keyboard in [locale] searches, of the [bundled] ones: its own language and English, because many
     * people know the English names; English alone for a language without a list that is written in Latin letters;
     * nothing for other languages, whose keyboard could not type the English names.
     */
    fun languagesFor(locale: Locale, bundled: Set<String>): List<String> = when {
        locale.language in bundled -> listOfNotNull(locale.language, ENGLISH.takeIf { it in bundled }).distinct()
        ENGLISH in bundled && locale.script() == ScriptUtils.SCRIPT_LATIN -> listOf(ENGLISH)
        else -> emptyList()
    }

    /**
     * The emoji that [query] finds in [indexes], best first, at most [limit]. An emoji found in several lists keeps
     * its best score, those in [recents] (latest first) move up, and equal ones stay in the keyboard's order. A term
     * of at least [EmojiSearchIndex.MIN_LENIENT_LENGTH] letters that finds nothing in any list may have one typing
     * mistake. A query without a term gives the [recents].
     */
    fun search(indexes: List<EmojiSearchIndex>, query: String, recents: List<String>, limit: Int = LIMIT): List<String> {
        val terms = indexes.map { it.terms(query) }
        val termCount = terms.firstOrNull()?.size ?: 0
        if (termCount == 0) return recents.take(limit)
        val lenient = (0 until termCount).filterTo(HashSet()) { position ->
            terms.all { it[position].length >= EmojiSearchIndex.MIN_LENIENT_LENGTH } &&
                indexes.indices.none { indexes[it].finds(terms[it][position]) }
        }
        val scores = LinkedHashMap<String, Float>()
        for ((i, index) in indexes.withIndex())
            for ((emoji, score) in index.scores(terms[i], lenient))
                scores[emoji] = maxOf(score, scores[emoji] ?: 0f)
        val recency = recents.withIndex().associate { (position, emoji) -> emoji to position }
        return scores.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Float>> { it.value + if (it.key in recency) RECENT else 0f }
                    .thenBy { recency[it.key] ?: Int.MAX_VALUE } // sortedWith is stable: the rest stays in keyboard order
            )
            .take(limit).map { it.key }
    }

    /** Whether a keyboard in [locale] can search emoji with the lists that come with the app. */
    fun isAvailable(context: Context, locale: Locale): Boolean = languagesFor(locale, bundled(context)).isNotEmpty()

    /**
     * Reads the lists a keyboard in [locale] searches, off the main thread: reading one takes about a tenth of a
     * second, and this way the first letter typed finds them ready.
     */
    fun preload(context: Context, locale: Locale) {
        val appContext = context.applicationContext
        thread(name = "emoji-search") { indexes(appContext, locale) }
    }

    /**
     * What [query] finds for a keyboard in [locale], without the emoji this phone cannot show. [recents] are emoji
     * without skin tone, latest first.
     */
    fun find(context: Context, locale: Locale, query: String, recents: List<String>): List<String> {
        val shown = recents.filterNot { SupportedEmojis.isUnsupported(it) }
        if (query.isBlank()) return shown.take(LIMIT) // no list needed, so none is waited for
        return search(indexes(context, locale), query, shown, Int.MAX_VALUE)
            .filterNot { SupportedEmojis.isUnsupported(it) }.take(LIMIT)
    }

    /** Frees the lists; the next search reads them again. */
    @Synchronized
    fun close() = loaded.clear()

    @Synchronized
    private fun indexes(context: Context, locale: Locale): List<EmojiSearchIndex> =
        languagesFor(locale, bundled(context)).map { language ->
            loaded.getOrPut(language) {
                context.assets.open("$FOLDER/$language.txt").bufferedReader().useLines {
                    EmojiSearchIndex(it, Locale.forLanguageTag(language))
                }
            }
        }

    @Synchronized
    private fun bundled(context: Context): Set<String> = bundled
        ?: context.assets.list(FOLDER).orEmpty().mapTo(HashSet()) { it.substringBefore('.') }.also { bundled = it }
}
