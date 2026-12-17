// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pass 2: the edge cases and invariants of Refine. Expected values written by hand from the rules in the classes. */
class RefineEdgeTest {
    private class Words(vararg entries: Pair<String, Int>) : Lexicon {
        private val map = mapOf(*entries)
        var lookups = 0
        override fun isWord(word: String) = word in map
        override fun frequency(word: String): Int { lookups++; return map[word] ?: Lexicon.NOT_A_WORD }
    }

    private fun bg(vararg e: Pair<String, Int>) = SpellingRefiner(Words(*e), "bg")
    private fun en(vararg e: Pair<String, Int>) = SpellingRefiner(Words(*e), "en")

    // ---- the keep rule (measured on the 60 + 24 sentences) ---------------------------------------------------------------

    @Test fun aWordTypedWithACapitalIsAName() {
        assertEquals("Гошо", bg("лошо" to 250).refine("Гошо"))
        assertEquals("ЕТН", bg("ето" to 250).refine("ЕТН"))
        assertEquals("ето", bg("ето" to 250).refine("етн")) // positive control: the same letters in lower case are a typo
        assertEquals("лошо", bg("лошо" to 250).refine("гошо"))
    }

    @Test fun aLowerCaseWordNeverBecomesADifferentName() {
        assertEquals("линка", bg("Гинка" to 100).refine("линка"))
        assertEquals("Friday", en("Friday" to 200).refine("friday")) // positive control, no letter changes: only the capital is added
    }

    @Test fun twoEditsAreNotTriedForALongWord() {
        assertEquals("айфон", bg("фон" to 200).refine("айфон")) // two letters more
        assertEquals("фон", bg("фон" to 200).refine("фонн")) // positive control: one edit
        assertEquals("имейл", bg("името" to 200).refine("имейл")) // two letters changed
        assertEquals("името", bg("името" to 200).refine("имеот")) // positive control: two letters swapped is one edit
    }

    @Test fun aHyphenatedWordIsLeftAlone() {
        assertEquals("най-добър", bg("найдобър" to 200).refine("най-добър"))
        assertEquals("найдобър", bg("найдобър" to 200).refine("найдобъп")) // positive control
    }

    @Test fun addressesAndCodesAreLeftAlone() {
        val r = en("example" to 200, "user" to 200, "com" to 200, "mail" to 100)
        for (s in listOf("user@exampel.com", "https://exampl.com/a", "snake_cas", "#exampel", "mp3x", "exampel.com", "a\\exampel")) {
            assertEquals(s, r.refine(s), s)
        }
        assertEquals("example", r.refine("exampel")) // positive control
    }

    @Test fun aLatinLookAlikeLetterInABulgarianWordIsFixedWhenTheResultIsAWord() {
        val r = bg("сутринта" to 200, "Моля" to 200, "моля" to 220)
        assertEquals("сутринта", r.refine("cутринта")) // Latin c
        assertEquals("Моля", r.refine("Mоля")) // Latin M
        assertEquals("cxк", r.refine("cxк")) // no dictionary word: unchanged
        assertEquals("shell", bg("сутринта" to 200).refine("shell")) // a Latin word in a Bulgarian text is not touched
    }

    @Test fun aWordOfAnotherScriptIsNotTouched() {
        assertEquals("кде", en("къде" to 200, "ке" to 100).refine("кде"))
        assertEquals("cafè", en("cafe" to 200).refine("cafè"))
        assertEquals("wich", bg("which" to 200).refine("wich"))
        assertEquals("cafe", en("cafe" to 200).refine("cafe")) // positive control
    }

    @Test fun apostrophes() {
        assertEquals("can't", en("can't" to 200).refine("cant"))
        assertEquals("it’s", en("it's" to 200).refine("it’s")) // a known word with a typographic apostrophe stays as typed
    }

    @Test fun oneLetterWordsAreSkippedAndTiesTakeTheLaterSpelling() {
        assertEquals("ъ", bg("а" to 200).refine("ъ"))
        assertEquals("ще", bg("ще" to 200, "че" to 200).refine("ше")) // щ comes after ч
    }

    @Test fun otherLanguagesAreNotSpelled() {
        assertEquals("kde", SpellingRefiner(Words("gde" to 200), "de").refine("kde"))
    }

    // ---- bounds ---------------------------------------------------------------------------------------------------------

    @Test fun theTimeBudgetLeavesTheRestUnchanged() {
        val words = Words("къде" to 200, "защо" to 200)
        var t = 0L
        // each reading of the clock is one second later: the start, then one reading before each unknown word
        val limited = SpellingRefiner(words, "bg", budgetMs = 1500, clock = { t += 1_000_000_000L; t })
        assertEquals("къде зщо", limited.refine("кде зщо")) // the second word is reached after 2 s: unchanged
        t = 0L
        val roomy = SpellingRefiner(words, "bg", budgetMs = 5000, clock = { t += 1_000_000_000L; t })
        assertEquals("къде защо", roomy.refine("кде зщо")) // positive control
    }

    @Test fun atMostSixtyDifferentUnknownWordsAreLookedUp() {
        val letters = "абвгеж"
        val typos = letters.flatMap { a -> letters.flatMap { b -> letters.map { c -> "$a$b$c" } } }.take(70)
        assertEquals(70, typos.distinct().size)
        val seventy = Words("ддд" to 10)
        SpellingRefiner(seventy, "bg").refine(typos.joinToString(" "))
        val sixty = Words("ддд" to 10)
        SpellingRefiner(sixty, "bg").refine(typos.take(SpellingRefiner.MAX_WORDS).joinToString(" "))
        assertTrue(sixty.lookups > 0)
        assertEquals(sixty.lookups, seventy.lookups, "the words after the sixtieth cost nothing")
    }

    @Test fun aRepeatedWordIsLookedUpOnce() {
        val once = Words("къде" to 200)
        SpellingRefiner(once, "bg").refine("кде")
        val twice = Words("къде" to 200)
        assertEquals("къде къде", SpellingRefiner(twice, "bg").refine("кде кде"))
        assertEquals(once.lookups, twice.lookups)
    }

    // ---- punctuation ----------------------------------------------------------------------------------------------------

    @Test fun capitalsKeepOutOfEllipsesAndAbbreviations() {
        assertEquals("Wait... what", PunctuationRules.capitalise("wait... what", true))
        assertEquals("Hmm… okay", PunctuationRules.capitalise("hmm… okay", true))
        assertEquals("Use a tool, e.g. the hammer", PunctuationRules.capitalise("use a tool, e.g. the hammer", true))
        assertEquals("Това е, т.е. така", PunctuationRules.capitalise("това е, т.е. така", true))
        assertEquals("Done. Next", PunctuationRules.capitalise("done. next", true)) // positive control
        assertEquals("and then. Next", PunctuationRules.capitalise("and then. next", false)) // a text that continues a sentence
    }

    @Test fun noFinalMarkAfterAnythingButALetterOrADigit() {
        for (s in listOf("Look:", "one, two,", "(see below)", "He said \"yes\"", "ok :)", "Done 👍", "12 + 3 =", "see example.com", "https://x.org/a")) {
            assertEquals(s, PunctuationRules.finish(s, "en"), s)
        }
        assertEquals("Version 3.", PunctuationRules.finish("Version 3", "en")) // a digit ends a sentence
        assertEquals("123", PunctuationRules.finish("123", "en")) // no letter: not a sentence
        assertEquals("Ready?", PunctuationRules.finish("Ready?", "en"))
        assertEquals("Ready.", PunctuationRules.finish("Ready ", "en"))
    }

    @Test fun otherLanguagesGetNoGuessedMark() {
        assertEquals("Wie geht es dir", PunctuationRules.finish("Wie geht es dir", "de"))
        assertEquals(false, PunctuationRules.isQuestion("Wie geht es dir", "de"))
    }

    @Test fun theQuestionRules() {
        val bg = listOf("А къде си" to true, "Не знам дали ще дойда" to false, "Ще дойдеш, нали" to true, "Може ли" to true, "Дали ще вали" to true,
            "Какво е това" to true, "Утре е събота" to false, "Но защо" to true)
        for ((s, q) in bg) assertEquals(q, PunctuationRules.isQuestion(s, "bg"), s)
        val en = listOf("What a day" to false, "Who is it" to true, "When I was young" to false, "Which train should I take" to true,
            "How many people are coming" to true, "Do not go" to false, "Have a nice day" to false, "Do the dishes" to false, "Can you help" to true,
            "Is there a bus" to true, "Where can I park" to true, "Hello there" to false, "Why not" to false)
        for ((s, q) in en) assertEquals(q, PunctuationRules.isQuestion(s, "en"), s)
    }

    @Test fun tidySpaces() {
        assertEquals("hello, world! ok?", PunctuationRules.tidySpaces("hello , world ! ok ?"))
        assertEquals("a;b", PunctuationRules.tidySpaces("a ;b"))
    }

    // ---- the whole text -------------------------------------------------------------------------------------------------

    private val lex = Words("къде" to 200, "си" to 250, "утре" to 200, "ще" to 240, "се" to 250, "видим" to 200, "ли" to 250, "защото" to 180)

    @Test fun theWholePipeline() {
        assertEquals("Къде си?", Refine.refine("кде си", "bg", true, true, lex))
        assertEquals("Къде си", Refine.refine("кде си", "bg", true, false, lex)) // the text goes on after the cursor: no mark
        assertEquals("къде си", Refine.refine("кде си", "bg", false, false, lex)) // it continues a sentence: no capital either
        assertEquals("Wie geht es dir?", Refine.refine("wie geht es dir ?", "de", true, true, null))
        assertEquals("Утре ще се видим ли?", Refine.refine("утре ще се видим ли", "bg", true, true, lex))
    }

    @Test fun refiningRefinedTextChangesNothing() {
        val once = Refine.refine("кде си ? утре ще се видим ли", "bg", true, true, lex)
        assertEquals("Къде си? Утре ще се видим ли?", once)
        assertEquals(once, Refine.refine(once, "bg", true, true, lex))
    }

    // ---- what is read from the field ------------------------------------------------------------------------------------

    @Test fun thePlanOfAWholeFieldText() {
        assertEquals(Refine.Plan("кде си", "", true, true), Refine.plan("кде си", ""))
    }

    @Test fun onlyTheParagraphOfTheCursorIsRead() {
        assertEquals(Refine.Plan("second lin", "", true, true), Refine.plan("first line\nsecond lin", ""))
    }

    @Test fun theLengthIsCappedAtAWordAndTheTextIsNotACapitalStart() {
        val text = "ab ".repeat(600) // 1800 characters; the field gives the last MAX_CHARS + 1
        val p = assertNotNull(Refine.plan(text.takeLast(Refine.MAX_CHARS + 1), ""))
        assertTrue(p.body.length <= Refine.MAX_CHARS)
        assertEquals(false, p.startsSentence)
        assertTrue(p.body.startsWith("ab"))
        assertNull(Refine.plan("x".repeat(Refine.MAX_CHARS + 1), ""), "a single word of that length: nothing to refine")
        assertEquals(Refine.MAX_CHARS, assertNotNull(Refine.plan("x".repeat(Refine.MAX_CHARS), "")).body.length) // the boundary: still whole
    }

    @Test fun anEmptyOrBlankFieldHasNothingToRefine() {
        assertNull(Refine.plan("", ""))
        assertNull(Refine.plan("  \n  ", ""))
        assertNull(Refine.plan("first\n", "")) // the cursor is on a new empty line
    }

    @Test fun aCursorInTheMiddleOfAWordKeepsThePartOfTheWordAndAddsNoMark() {
        assertEquals(Refine.Plan("кде си мислиш за ", "хуби", true, false), Refine.plan("кде си мислиш за хуби", "ите неща"))
        assertNull(Refine.plan("хуби", "ите"), "the cursor is inside the first word")
    }

    @Test fun theMarkIsOnlyForACursorAtTheEndOfTheLine() {
        assertEquals(true, Refine.plan("ab", "")!!.atEnd)
        assertEquals(true, Refine.plan("ab", "   \nnext")!!.atEnd)
        assertEquals(false, Refine.plan("ab", " cd")!!.atEnd)
        assertEquals(false, Refine.plan("ab", " ".repeat(Refine.AFTER_CHARS))!!.atEnd) // the rest of the line is not seen: fail closed
        assertEquals(false, Refine.plan("ab ", "cd")!!.atEnd) // the cursor is in front of a word, not inside one
        assertNull(Refine.plan("ab", "cd")) // inside the first word: nothing to refine
    }
}
