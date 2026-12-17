// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import kotlin.test.Test
import kotlin.test.assertEquals

/** Pass 1: the core of Refine (spelling by dictionary candidates, capitals, end mark). Expected values written by hand. */
class RefineCoreTest {
    private class Words(vararg entries: Pair<String, Int>) : Lexicon {
        private val map = mapOf(*entries)
        override fun isWord(word: String) = word in map
        override fun frequency(word: String) = map[word] ?: Lexicon.NOT_A_WORD
    }

    private val bg = Words("къде" to 200, "си" to 250, "защото" to 180, "ще" to 240, "че" to 245, "те" to 230)

    @Test fun anUnknownWordBecomesTheClearDictionaryWordOneEditAway() {
        // "ше" is one edit from "ще", "че" and "те" and is a short word: not clear, it stays
        assertEquals("ше", SpellingRefiner(bg, "bg").refine("ше"))
        assertEquals("ще", SpellingRefiner(Words("ще" to 240), "bg").refine("ше")) // positive control: the only candidate
        assertEquals("къде си", SpellingRefiner(bg, "bg").refine("кде си"))
    }

    @Test fun aKnownWordIsLeftAlone() {
        assertEquals("ще си", SpellingRefiner(bg, "bg").refine("ще си"))
    }

    @Test fun capitalAfterATerminatorAndAtTheStart() {
        assertEquals("Hello. How are you? Fine!", PunctuationRules.capitalise("hello. how are you? fine!", true))
    }

    @Test fun aQuestionGetsAQuestionMarkAndAStatementAFullStop() {
        assertEquals("Къде си?", PunctuationRules.finish("Къде си", "bg"))
        assertEquals("Утре ще се видим.", PunctuationRules.finish("Утре ще се видим", "bg"))
        assertEquals("Where can I park?", PunctuationRules.finish("Where can I park", "en"))
    }

    @Test fun noSpaceBeforeACommaOrAFinalMark() {
        assertEquals("кде си? чакам, те", PunctuationRules.tidySpaces("кде си ? чакам , те"))
    }
}
