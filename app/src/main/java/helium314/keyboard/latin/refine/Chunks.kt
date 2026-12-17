// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

/** The run of text between two spaces around a position, and whether it is an address or a code (not prose to be corrected). */
internal object Chunks {
    private val CODE = Regex("[@/\\\\#_]|\\p{L}\\.\\p{L}")
    private val DIGIT = Regex("\\d")

    /** The chunk of [text] that holds [start] until [end] (exclusive). */
    fun around(text: String, start: Int, end: Int): String {
        var from = start
        while (from > 0 && !text[from - 1].isWhitespace()) from--
        var to = end
        while (to < text.length && !text[to].isWhitespace()) to++
        return text.substring(from, to)
    }

    /** An address (@, a slash, a dot between letters), a tag or a name with # or _; with [digits] also anything with a digit in it. */
    fun isProtected(chunk: String, digits: Boolean = false): Boolean = CODE.containsMatchIn(chunk) || (digits && DIGIT.containsMatchIn(chunk))
}
