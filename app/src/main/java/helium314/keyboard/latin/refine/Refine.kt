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

    /** The languages the key works in; for any other language it reads nothing and changes nothing. */
    val LANGUAGES = setOf("bg", "en")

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
     * @param cursor the number of characters before the cursor in the field (the editor's own count, not the length of [before]): a [before]
     * that is shorter than this, with no paragraph break in it, was cut short by the editor and does not reach the start of the field
     * @return null when there is nothing to refine: no text in the paragraph of the cursor, or a single word longer than the limit
     */
    fun plan(before: CharSequence, after: CharSequence, cursor: Int): Plan? {
        val newline = before.lastIndexOf('\n')
        val region: String
        val startsSentence: Boolean
        if (newline >= 0) {
            region = before.substring(newline + 1)
            startsSentence = true
        } else if (before.length <= MAX_CHARS && before.length == cursor) {
            region = before.toString() // the read reaches the start of the field: the first word is whole and starts a sentence
            startsSentence = true
        } else {
            // longer than the limit, or a short read that stops before the start of the field: the last MAX_CHARS characters without
            // their first, probably cut, word, and no sentence start
            val tail = before.takeLast(MAX_CHARS).toString()
            val cut = tail.indexOfFirst { it.isWhitespace() }
            if (cut < 0) return null
            region = tail.substring(cut + 1)
            startsSentence = false
        }
        val text = region + after
        var split = region.length
        if (Words.cursorInside(text, split)) split = Words.startOfWordEndingAt(text, split) // the cursor is inside a word: it is not refined
        val body = region.substring(0, split)
        if (body.isBlank()) return null
        val line = after.toString().substringBefore('\n')
        val atEnd = line.isBlank() && (after.contains('\n') || after.length < AFTER_CHARS)
        return Plan(body, region.substring(split), startsSentence, atEnd)
    }

    /**
     * Spaces in front of , . ? ! gone, words that are not in the dictionary spelled (only with a [lexicon]; Bulgarian and English), a capital at
     * each sentence start (English: also on "i"), and the final mark when [atEnd]. Only [LANGUAGES] are refined: any other [lang] gives [body] back as it is (other
     * languages have their own spacing and capital rules, for example a space before ? and !). [clock] (nanoseconds) times the spelling step's budget.
     */
    fun refine(
        body: String, lang: String, startsSentence: Boolean, atEnd: Boolean, lexicon: Lexicon?,
        clock: () -> Long = System::nanoTime,
    ): String {
        if (lang !in LANGUAGES) return body
        var text = PunctuationRules.tidySpaces(body)
        if (lexicon != null) text = SpellingRefiner(lexicon, lang, clock = clock).refine(text)
        text = PunctuationRules.capitalise(text, startsSentence)
        if (lang == "en") text = PunctuationRules.capitaliseI(text)
        if (atEnd) text = PunctuationRules.finish(text, lang)
        return text
    }
}
