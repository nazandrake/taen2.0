// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import java.util.Locale

/** The words the spelling step may use. */
interface Lexicon {
    /** [word], spelled exactly so, is a word of the language. */
    fun isWord(word: String): Boolean

    /** The dictionary frequency (0..255) of [word], spelled exactly so; [NOT_A_WORD] when it is none. */
    fun frequency(word: String): Int

    companion object { const val NOT_A_WORD = -1 }
}

/**
 * Spelling: a word that is not in the dictionary becomes the dictionary word one edit away (one letter changed, added, left out,
 * or two next to each other swapped) with the highest frequency, the one with the later spelling when two are equally frequent.
 * The word stays when:
 *  - it has no such candidate (a candidate two edits away is never looked for), or the candidate is a name (a capital-only entry)
 *    for a word typed in lower case, or
 *  - it was typed with a capital (a name; all capitals: an abbreviation), has a hyphen, has a letter outside the script of the language,
 *    or is part of an address or a code (Chunks), or
 *  - it is the 61st different unknown word, or the time budget is spent (the rest of the text is left as it is).
 * Bulgarian: a Latin letter that looks like a Cyrillic one inside a word is replaced when that makes a dictionary word.
 * The rules are measured on the 60 + 24 sentences of the evaluation (see RefineEvalTest): no good word of those is changed.
 */
class SpellingRefiner(
    private val lexicon: Lexicon,
    private val lang: String,
    private val budgetMs: Long = 1500,
    private val clock: () -> Long = System::nanoTime,
) {
    private val alphabet = ALPHABET[lang] ?: ""

    fun refine(text: String): String {
        if (alphabet.isEmpty()) return text
        val start = clock()
        val decided = HashMap<String, String>() // word -> its replacement ("" when it stays)
        var looked = 0 // different unknown words looked up
        return WORD.replace(text) { m ->
            val word = m.value.replace('’', '\'')
            if (Chunks.isProtected(Chunks.around(text, m.range.first, m.range.last + 1), digits = true)) return@replace m.value
            val fixed = if (lang == "bg") lookAlike(word) else word
            if (fixed != word) return@replace fixed
            decided.getOrPut(word) {
                when {
                    !eligible(word) || known(word) -> ""
                    looked >= MAX_WORDS || clock() - start > budgetMs * 1_000_000L -> ""
                    else -> { looked++; best(word) ?: "" }
                }
            }.ifEmpty { m.value }
        }
    }

    private fun known(word: String): Boolean = lexicon.isWord(word) || lexicon.isWord(word.lowercase(Locale.ROOT))

    /** A word of at least two letters, typed in lower case, without a hyphen, all in the script of the language. */
    private fun eligible(word: String): Boolean {
        if (word.length < 2 || word[0].isUpperCase() || '-' in word) return false
        return SCRIPT.getValue(lang).matches(word)
    }

    /** [word] with its Latin look-alike letters made Cyrillic when it mixes both and the result is a dictionary word, else [word]. */
    private fun lookAlike(word: String): String {
        if (!(word.any { it in 'A'..'Z' || it in 'a'..'z' } && word.any { it in 'Ѐ'..'ӿ' })) return word
        val mapped = word.map { LOOK_ALIKE[it] ?: it }.joinToString("")
        return if (mapped != word && known(mapped)) mapped else word
    }

    private class Candidate(val surface: String, val distance: Int, val frequency: Int)

    private fun best(word: String): String? {
        val lower = word.lowercase(Locale.ROOT)
        val found = ArrayList<Candidate>()
        candidate(lower, 0)?.let { found.add(it) }
        for (c in edits(lower)) candidate(c, 1)?.let { found.add(it) }
        val top = found.sortedWith(compareBy<Candidate> { it.distance }.thenByDescending { it.frequency }.thenByDescending { it.surface })
            .firstOrNull() ?: return null
        // a name for a word typed in lower case, other than its own capital, is not a correction
        if (top.surface[0].isUpperCase() && top.distance > 0) return null
        return top.surface
    }

    /** [lower] as a dictionary word in the spelling of the dictionary (lower case, or capitalised for a name), or null. */
    private fun candidate(lower: String, distance: Int): Candidate? {
        val capital = lower.replaceFirstChar { it.titlecase(Locale.ROOT) }
        val low = lexicon.frequency(lower)
        val cap = if (capital != lower) lexicon.frequency(capital) else Lexicon.NOT_A_WORD
        if (low == Lexicon.NOT_A_WORD && cap == Lexicon.NOT_A_WORD) return null
        return Candidate(if (low != Lexicon.NOT_A_WORD) lower else capital, distance, maxOf(low, cap))
    }

    private fun edits(w: String): Set<String> {
        val out = HashSet<String>()
        for (i in 0..w.length) {
            val a = w.substring(0, i)
            val b = w.substring(i)
            if (b.isNotEmpty()) out.add(a + b.substring(1))
            if (b.length > 1) out.add(a + b[1] + b[0] + b.substring(2))
            for (c in alphabet) {
                if (b.isNotEmpty()) out.add(a + c + b.substring(1))
                out.add(a + c + b)
            }
        }
        out.remove(w)
        return out
    }

    companion object {
        /** The most different unknown words that are looked up in one text. */
        const val MAX_WORDS = 60

        private val WORD = Regex("\\p{L}+(?:['’\\-]\\p{L}+)*")
        private val ALPHABET = mapOf("bg" to "абвгдежзийклмнопрстуфхцчшщъьюя", "en" to "abcdefghijklmnopqrstuvwxyz'")
        private val SCRIPT = mapOf("bg" to Regex("[а-яѝ]+"), "en" to Regex("[a-z]+(?:'[a-z]+)*"))

        // Latin letters that look like a Cyrillic one (A a B E e K M H O o P p C c T X x y)
        private val LOOK_ALIKE = "AaBEeKMHOoPpCcTXxy".zip("АаВЕеКМНОоРрСсТХху").toMap()
    }
}
