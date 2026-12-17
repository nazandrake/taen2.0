// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

/**
 * What a word is, for every place where Refine finds words: letters and digits, plus an apostrophe (' or ’) or a hyphen between two letters
 * ("didn't", "wasn’t", "горе-долу"). A quote, a dash or a hyphen at the edge of a run of letters is not part of the word.
 */
internal object Words {
    private const val CONNECTORS = "'’-"

    /** One word (see above), as a regular expression. */
    const val PATTERN = "[\\p{L}\\p{Nd}]+(?:(?<=\\p{L})['’\\-](?=\\p{L})[\\p{L}\\p{Nd}]+)*"

    /** The apostrophe or hyphen at [i] of [text] sits between two letters, so it is inside a word. */
    private fun isConnector(text: CharSequence, i: Int): Boolean =
        text[i] in CONNECTORS && i > 0 && i < text.length - 1 && text[i - 1].isLetter() && text[i + 1].isLetter()

    /** The character at [i] of [text] belongs to a word. */
    fun isPartOfWord(text: CharSequence, i: Int): Boolean = text[i].isLetterOrDigit() || isConnector(text, i)

    /** [cursor] (between the characters [cursor] - 1 and [cursor] of [text]) is inside a word: one word runs on both sides of it. */
    fun cursorInside(text: CharSequence, cursor: Int): Boolean =
        cursor > 0 && cursor < text.length && isPartOfWord(text, cursor - 1) && isPartOfWord(text, cursor)

    /** The start of the word that ends at [end] of [text] (in the part of [text] before [end]). */
    fun startOfWordEndingAt(text: CharSequence, end: Int): Int {
        var start = end
        while (start > 0 && isPartOfWord(text, start - 1)) start--
        return start
    }
}
