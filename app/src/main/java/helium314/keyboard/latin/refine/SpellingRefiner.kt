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
 * or two next to each other swapped) when the choice is clear, and stays as typed when it is not. A wrong word changes the meaning, a typo
 * does not, so the doubt goes to the typo. The rule is one for all words and both languages ([choose]); it was tuned on a set of sentences
 * written for the purpose and read once on a second set (see HeldOutEvalTest).
 * The word stays when:
 *  - it has no such candidate (a candidate two edits away is never looked for), or the candidate is a name (a capital-only entry)
 *    for a word typed in lower case, or the candidate is not clear (see [choose]), or
 *  - it is next to a word that is in no dictionary (two such words in a row are rather another language, a name or a code than two typos), or
 *  - it was typed with a capital (a name; all capitals: an abbreviation), has a hyphen, has a letter outside the script of the language,
 *    or is part of an address or a code (Chunks), or
 *  - it is the 61st different unknown word, or the time budget is spent (the rest of the text is left as it is).
 * Bulgarian: a Latin letter that looks like a Cyrillic one inside a word is replaced when that makes a dictionary word.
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
        val matches = WORD.findAll(text).toList()
        val words = matches.map { it.value.replace('’', '\'') }
        val looked = HashMap<String, List<Candidate>>() // the different unknown words looked up, with their candidates
        val out = StringBuilder()
        var last = 0
        for ((i, m) in matches.withIndex()) {
            out.append(text, last, m.range.first)
            last = m.range.last + 1
            out.append(replacement(text, matches, words, i, looked, start) ?: m.value)
        }
        return out.append(text, last, text.length).toString()
    }

    /** What the word [i] becomes, or null when it stays. */
    private fun replacement(text: String, matches: List<MatchResult>, words: List<String>, i: Int, looked: HashMap<String, List<Candidate>>, start: Long): String? {
        val word = words[i]
        if (inCode(text, matches[i])) return null
        val fixed = if (lang == "bg") lookAlike(word) else word
        if (fixed != word) return fixed
        if (!eligible(word) || known(word)) return null
        val candidates = looked[word] ?: run {
            if (looked.size >= MAX_WORDS || clock() - start > budgetMs * 1_000_000L) return null
            candidates(word).also { looked[word] = it }
        }
        // two unknown words in a row: another language, a name or a code
        if ((i > 0 && isUnknown(text, matches[i - 1], words[i - 1])) || (i < matches.size - 1 && isUnknown(text, matches[i + 1], words[i + 1]))) return null
        return choose(candidates, word.length)
    }

    private fun inCode(text: String, m: MatchResult) = Chunks.isProtected(Chunks.around(text, m.range.first, m.range.last + 1), digits = true)

    /** The word [m] is in no dictionary and is no name, number or code. */
    private fun isUnknown(text: String, m: MatchResult, word: String) = !known(word) && !word[0].isUpperCase() && !inCode(text, m)

    internal fun known(word: String): Boolean = lexicon.isWord(word) || lexicon.isWord(word.lowercase(Locale.ROOT))

    /** A word of at least two letters, typed in lower case, without a hyphen, all in the script of the language. */
    internal fun eligible(word: String): Boolean {
        if (word.length < 2 || word[0].isUpperCase() || '-' in word) return false
        return SCRIPT.getValue(lang).matches(word)
    }

    /** [word] with its Latin look-alike letters made Cyrillic when it mixes both and the result is a dictionary word, else [word]. */
    internal fun lookAlike(word: String): String {
        if (!(word.any { it in 'A'..'Z' || it in 'a'..'z' } && word.any { it in 'Ѐ'..'ӿ' })) return word
        val mapped = word.map { LOOK_ALIKE[it] ?: it }.joinToString("")
        return if (mapped != word && known(mapped)) mapped else word
    }

    /** How a word differs from a candidate: nothing (the same word), a letter missing in it, an extra letter, a wrong letter or two swapped. */
    internal enum class Edit { SAME, MISSING, EXTRA, WRONG, SWAPPED }

    internal class Candidate(val surface: String, val distance: Int, val frequency: Int, val edit: Edit)

    /** The dictionary words [word] could be (itself and everything one edit away), the best first: nearest, then most frequent. */
    internal fun candidates(word: String): List<Candidate> {
        val lower = word.lowercase(Locale.ROOT)
        val found = LinkedHashMap<String, Candidate>()
        candidate(lower, 0, Edit.SAME)?.let { found[it.surface] = it }
        for ((c, edit) in edits(lower)) candidate(c, 1, edit)?.let { found.putIfAbsent(it.surface, it) }
        return found.values.sortedWith(compareBy<Candidate> { it.distance }.thenByDescending { it.frequency }.thenByDescending { it.surface })
    }

    /**
     * The one of [candidates] that [word] is respelled to, or null when none is clear. A word that the dictionary holds in another letter case ("paris", "Paris") never
     * becomes another word ("parish"): it takes that case when it is the only candidate, and stays as typed otherwise. A name (capital-only entry) one edit away is no candidate.
     * The candidates with a letter missing in the typed word or two letters swapped (the common typing errors) come before those that drop or
     * replace a letter, whatever their frequency. The best kind that has a candidate must have exactly one: two words of the same kind are a
     * guess, and the typed word stays. That candidate is taken only when
     *  - its frequency is at least [MIN_FREQUENCY] (a rare word is not what a typing error is aimed at), and
     *  - the typed word has more than [SHORT_WORD] letters, or the candidate is the only one of any kind (a short string is one edit from many words).
     */
    private fun choose(candidates: List<Candidate>, length: Int): String? {
        val usable = candidates.filter { !(it.surface[0].isUpperCase() && it.distance > 0) }
        // the dictionary holds the typed word in another letter case (a name typed in lower case): it never becomes another word; it takes its
        // capital when nothing else is one edit away, and stays as typed when there is a rival (a foreign phrase may be meant: "pad thai")
        usable.firstOrNull { it.edit == Edit.SAME }?.let { return if (usable.size == 1) it.surface else null }
        val common = usable.filter { it.edit == Edit.SWAPPED || it.edit == Edit.MISSING }
        val top = common.ifEmpty { usable }.singleOrNull() ?: return null
        if (top.frequency < MIN_FREQUENCY) return null
        if (length <= SHORT_WORD && usable.size > 1) return null
        return top.surface
    }

    /** [lower] as a dictionary word in the spelling of the dictionary (lower case, or capitalised for a name), or null. */
    private fun candidate(lower: String, distance: Int, edit: Edit): Candidate? {
        val capital = lower.replaceFirstChar { it.titlecase(Locale.ROOT) }
        val low = lexicon.frequency(lower)
        val cap = if (capital != lower) lexicon.frequency(capital) else Lexicon.NOT_A_WORD
        if (low == Lexicon.NOT_A_WORD && cap == Lexicon.NOT_A_WORD) return null
        return Candidate(if (low != Lexicon.NOT_A_WORD) lower else capital, distance, maxOf(low, cap), edit)
    }

    private fun edits(w: String): Map<String, Edit> {
        val out = LinkedHashMap<String, Edit>()
        for (i in 0..w.length) {
            val a = w.substring(0, i)
            val b = w.substring(i)
            if (b.isNotEmpty()) out.putIfAbsent(a + b.substring(1), Edit.EXTRA)
            if (b.length > 1) out.putIfAbsent(a + b[1] + b[0] + b.substring(2), Edit.SWAPPED)
            for (c in alphabet) {
                if (b.isNotEmpty()) out.putIfAbsent(a + c + b.substring(1), Edit.WRONG)
                out.putIfAbsent(a + c + b, Edit.MISSING)
            }
        }
        out.remove(w)
        return out
    }

    companion object {
        /** The most different unknown words that are looked up in one text. */
        const val MAX_WORDS = 60

        /** The lowest dictionary frequency (0..255) of a word that a typo is respelled to. */
        const val MIN_FREQUENCY = 20

        /** A word of at most this many letters is respelled only when it has one candidate. */
        const val SHORT_WORD = 4

        private val WORD = Regex(Words.PATTERN)
        private val ALPHABET = mapOf("bg" to "абвгдежзийклмнопрстуфхцчшщъьюя", "en" to "abcdefghijklmnopqrstuvwxyz'")
        private val SCRIPT = mapOf("bg" to Regex("[а-яѝ]+"), "en" to Regex("[a-z]+(?:'[a-z]+)*"))

        // Latin letters that look like a Cyrillic one (A a B E e K M H O o P p C c T X x y)
        private val LOOK_ALIKE = "AaBEeKMHOoPpCcTXxy".zip("АаВЕеКМНОоРрСсТХху").toMap()
    }
}
