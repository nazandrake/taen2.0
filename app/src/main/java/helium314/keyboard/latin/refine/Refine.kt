// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

/**
 * Refine: spelling, capitals and the final mark of the text before the cursor, with no model and no rewrite of words that are in the
 * dictionary. [plan] decides what is read from the field, [refine] is the text step (pure).
 */
object Refine {
    /** The most text before the cursor that is refined in one go. */
    const val MAX_CHARS = 600

    /** The text after the cursor that is looked at to tell whether the cursor is at the end of its line. */
    const val AFTER_CHARS = 64

    private val SUPPORTED = setOf("bg", "en")

    /**
     * What to refine and how: [body] is replaced, [fragment] (the part of a word that the cursor is inside of) is kept as it is after it,
     * [startsSentence] says whether [body] starts a sentence (a capital), [atEnd] whether the cursor is at the end of its line (a final mark).
     */
    data class Plan(val body: String, val fragment: String, val startsSentence: Boolean, val atEnd: Boolean) {
        val length: Int get() = body.length + fragment.length
    }

    /**
     * @param before the text before the cursor as the field gives it: the last [MAX_CHARS] + 1 characters at most (a longer answer than that
     * means the text is longer than the limit)
     * @param after the text after the cursor: the first [AFTER_CHARS] characters at most
     * @return null when there is nothing to refine: no text in the paragraph of the cursor, or a single word longer than the limit
     */
    fun plan(before: CharSequence, after: CharSequence): Plan? {
        val newline = before.lastIndexOf('\n')
        val region: String
        val startsSentence: Boolean
        if (newline >= 0) {
            region = before.substring(newline + 1)
            startsSentence = true
        } else if (before.length <= MAX_CHARS) {
            region = before.toString()
            startsSentence = true
        } else {
            // longer than the limit: the last MAX_CHARS characters without their first, probably cut, word
            val tail = before.takeLast(MAX_CHARS).toString()
            val cut = tail.indexOfFirst { it.isWhitespace() }
            if (cut < 0) return null
            region = tail.substring(cut + 1)
            startsSentence = false
        }
        var split = region.length
        if (after.isNotEmpty() && after[0].isLetterOrDigit()) { // the cursor is inside a word: that word is not refined
            while (split > 0 && region[split - 1].isLetterOrDigit()) split--
        }
        val body = region.substring(0, split)
        if (body.isBlank()) return null
        val line = after.toString().substringBefore('\n')
        val atEnd = line.isBlank() && (after.contains('\n') || after.length < AFTER_CHARS)
        return Plan(body, region.substring(split), startsSentence, atEnd)
    }

    /**
     * Spaces in front of , . ? ! gone, words that are not in the dictionary spelled (only with a [lexicon]; Bulgarian and English), a capital at
     * each sentence start, and the final mark when [atEnd] (Bulgarian and English only: other languages get no guessed mark).
     */
    fun refine(body: String, lang: String, startsSentence: Boolean, atEnd: Boolean, lexicon: Lexicon?): String {
        var text = PunctuationRules.tidySpaces(body)
        if (lexicon != null && lang in SUPPORTED) text = SpellingRefiner(lexicon, lang).refine(text)
        text = PunctuationRules.capitalise(text, startsSentence)
        if (atEnd) text = PunctuationRules.finish(text, lang)
        return text
    }
}
