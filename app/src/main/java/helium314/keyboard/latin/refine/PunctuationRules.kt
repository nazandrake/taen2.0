// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

/**
 * The deterministic part of Refine: no space before , . ? ! ;, a capital at a sentence start, and the final mark of the text
 * ("?" for a question, else "."). Pure functions of the text and the language code ("bg", "en"; any other language gets no question
 * rule and no final mark).
 */
object PunctuationRules {
    // a ";" that starts a smiley (";)", ";-)", ";(") keeps its space
    private val SPACE_BEFORE_MARK = Regex("\\s+([,.?!]|;(?![)(\\-]))")
    private val FIRST_LETTER = Regex("^(\\s*)(\\p{L})")
    private val AFTER_TERMINATOR = Regex("([.?!]\\s+)(\\p{L})")
    private val WORD = Regex(Words.PATTERN)
    private val SENTENCE_BREAK = Regex("[.?!]+\\s+")
    private const val TERMINATORS = ".?!"

    // English: the pronoun and its contractions in lower case
    private val PRONOUN_I = Regex("i(?:['’](?:m|ve|ll|d))?")
    private const val QUOTES = "\"“”„«»'‘’"
    private const val SENTENCE_MARKS = ".,;:!?"
    private val OPERATOR_AFTER = Regex("\\s*[=<>+*/%&|^~]")
    private val OPERATOR_BEFORE = Regex("[=<>+*/%&|^~]\\s*$")
    private val LOOP_BEFORE = Regex("\\bfor\\s+$")
    private val LOOP_AFTER = Regex("\\s+in\\b")

    // Bulgarian: words that open a question ("дали" only at the start of a sentence: "Не знам дали ..." is not a question)
    private val QUESTION_WORDS_BG = setOf(
        "къде", "кога", "защо", "как", "какво", "кой", "коя", "кое", "кои", "колко", "какъв", "каква", "какви",
        "откъде", "докъде", "накъде", "чий", "чия", "чие", "чии", "нима", "дали", "нали", "значи", "откога", "докога",
    )
    private val LEAD_BG = setOf("а", "и", "но", "ами", "та") // may precede the question word: "А къде си?"

    // English
    private val WH_EN = setOf("what", "when", "where", "why", "who", "whom", "whose", "which", "how")
    private val AUX_EN = setOf(
        "do", "does", "did", "is", "are", "was", "were", "can", "could", "will", "would", "shall", "should", "may",
        "might", "must", "have", "has", "had", "am",
    )
    private val SUBJECT_EN = setOf(
        "i", "you", "we", "they", "he", "she", "it", "there", "this", "that", "these", "those", "anyone", "anybody",
        "everyone", "everybody", "someone", "somebody", "my", "your", "his", "her", "our", "their", "the",
    )
    private val SUBJECT_PRONOUN_EN = setOf("i", "you", "we", "they", "he", "she", "it")

    /** [text] without the spaces in front of , . ? ! ; */
    fun tidySpaces(text: String): String = SPACE_BEFORE_MARK.replace(text, "$1")

    /**
     * A capital on the first letter of a sentence: after . ? ! and a space, and at the start of [text] when [startsSentence].
     * Not after "..." or after an abbreviation (one lower-case letter and a dot: "e.g.", "т.е.", "г."), and not on an address or a code.
     */
    fun capitalise(text: String, startsSentence: Boolean): String {
        val first = if (startsSentence) FIRST_LETTER.replace(text) { m -> upper(text, m) } else text
        return AFTER_TERMINATOR.replace(first) { m ->
            val at = m.range.first
            val ellipsis = at > 0 && first[at - 1] == '.' && first[at] == '.'
            if (ellipsis || abbreviation(first, at)) m.value else upper(first, m)
        }
    }

    /**
     * English: the pronoun "i" and "i'm", "i've", "i'll", "i'd" (also with ’) in lower case get a capital, wherever they stand. Not when it is
     * part of an address or a code (Chunks), and only when it stands alone: after a space, a quote or the start of a bracket that itself follows a
     * space, and before a space, the end, a quote, a closing bracket or a sentence mark that is followed by one of these. So not in "i-95", "i.e.",
     * "a[i]", "x(i) = 1", "i++", "i = 1" (an operator next to it) or "for i in" (a loop variable).
     */
    fun capitaliseI(text: String): String = WORD.replace(text) { m ->
        if (PRONOUN_I.matches(m.value) && standsAlone(text, m.range.first, m.range.last + 1) &&
            !Chunks.isProtected(Chunks.around(text, m.range.first, m.range.last + 1))) "I" + m.value.substring(1)
        else m.value
    }

    /** The word at [start] until [end] (exclusive) has only spaces, quotes, prose brackets and sentence marks around it. */
    private fun standsAlone(text: String, start: Int, end: Int): Boolean {
        val before = text.getOrNull(start - 1)
        val beforeOk = before == null || before.isWhitespace() || before in QUOTES ||
            (before == '(' && text.getOrNull(start - 2).let { it == null || it.isWhitespace() })
        if (!beforeOk) return false
        var at = end
        while (at < text.length && text[at] in SENTENCE_MARKS) at++
        val after = text.getOrNull(at)
        val afterOk = after == null || after.isWhitespace() || after in QUOTES || (after == ')' && (at + 1 == text.length || !text[at + 1].isLetterOrDigit()))
        if (!afterOk) return false
        // an operator next to it, or the loop variable in "for i in"
        if (OPERATOR_AFTER.matchesAt(text, at) || OPERATOR_BEFORE.containsMatchIn(text.substring(0, start))) return false
        return !(LOOP_BEFORE.containsMatchIn(text.substring(0, start)) && LOOP_AFTER.matchesAt(text, end))
    }

    /** [m] (spaces, then a letter) with the letter in upper case, unless the word with it is an address or a code. */
    private fun upper(text: String, m: MatchResult): String {
        val letter = m.groups[2]!!.range.first
        if (Chunks.isProtected(Chunks.around(text, letter, letter + 1))) return m.value
        return m.groupValues[1] + m.groupValues[2].uppercase()
    }

    /** The terminator at [at] ends one lower-case letter ("e.g.", "т.е.", "г."): not the end of a sentence. */
    private fun abbreviation(text: String, at: Int): Boolean {
        if (text[at] != '.' || at == 0 || !text[at - 1].isLetter()) return false
        val before = text.getOrNull(at - 2)
        return text[at - 1].isLowerCase() && (before == null || !before.isLetter())
    }

    private fun tokens(s: String): List<String> = WORD.findAll(s).map { it.value.lowercase().replace('’', '\'') }.toList()

    /** The text after the last . ? ! and a space: the sentence that has no final mark yet. */
    private fun lastSentence(text: String): String = text.trim().split(SENTENCE_BREAK).last()

    /** Whether [sentence] is a question in [lang] (a conservative test: a statement is never marked as a question on a guess). */
    fun isQuestion(sentence: String, lang: String): Boolean {
        val t = tokens(sentence)
        if (t.isEmpty()) return false
        if (lang == "bg") {
            val i = if (t[0] in LEAD_BG && t.size > 1) 1 else 0
            if (t[i] in QUESTION_WORDS_BG) return true
            if ("ли" in t) return true // the enclitic: "ще се видим ли", "може ли"
            return t.last() == "нали" // a tag: "Ще дойдеш, нали"
        }
        if (lang != "en") return false
        val w0 = t[0]
        if (w0 in WH_EN) {
            if (w0 == "what" && t.size > 1 && (t[1] == "a" || t[1] == "an")) return false // an exclamation: "What a day"
            if (w0 == "who") return true
            if (t.size > 1 && t[1] in AUX_EN) return true // "Where can I", "How are you"
            // "Which train should I", "How many people are": wh + one word + auxiliary ("When I was young" has a pronoun: no)
            if (t.size > 2 && t[2] in AUX_EN && t[1] !in SUBJECT_PRONOUN_EN) return true
            if (w0 == "how" && t.size > 3 && (t[1] == "many" || t[1] == "much") && t[3] in AUX_EN) return true
            return false
        }
        if (w0 in AUX_EN) {
            // inversion needs a subject next: "Can you", "Is there"; "Do not" and "Have a nice day" are imperatives
            if (t.size > 1 && t[1] in SUBJECT_EN && !(w0 in setOf("have", "has", "had") && t[1] in setOf("a", "an", "the"))) {
                return !(w0 == "do" && t[1] == "the")
            }
            return false
        }
        return false
    }

    /**
     * [text] with its final mark: "?" for a question, else ".". Nothing is added (the text is returned as it is) when the language is not
     * Bulgarian or English, when the text already ends with . ? !, has no letter, ends with anything but a letter or a digit (a colon,
     * a comma, a bracket, a quote, a smiley, an emoji), or ends with an address or a code.
     */
    fun finish(text: String, lang: String): String {
        if (lang != "bg" && lang != "en") return text
        val s = text.trimEnd()
        if (s.isEmpty() || s.last() in TERMINATORS || !s.last().isLetterOrDigit() || s.none { it.isLetter() }) return text
        if (Chunks.isProtected(Chunks.around(s, s.length - 1, s.length))) return text
        return s + if (isQuestion(lastSentence(s), lang)) "?" else "."
    }
}
