// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import kotlin.test.Test
import kotlin.test.assertEquals

/** English: the pronoun "i" and its contractions get a capital wherever they stand. Expected values written by hand. */
class EnglishICapitalTest {
    private fun refine(text: String, lang: String = "en") = Refine.refine(text, lang, startsSentence = false, atEnd = false, lexicon = null)

    @Test fun theStandalonePronounGetsACapital() {
        assertEquals("then I think I can", refine("then i think i can"))
        assertEquals("so am I.", refine("so am i."))
        assertEquals("(I think) \"I do\"", refine("(i think) \"i do\""))
    }

    @Test fun theContractionsGetACapital() {
        assertEquals("I'm sure I've seen it, I'll go and I'd say yes", refine("i'm sure i've seen it, i'll go and i'd say yes"))
        assertEquals("I’m here", refine("i’m here")) // the typographic apostrophe stays
    }

    @Test fun otherWordsAndCodesAreLeftAlone() {
        assertEquals("hi pi mai ii i2 iphone", refine("hi pi mai ii i2 iphone"))
        assertEquals("i.e. this", refine("i.e. this"))
        assertEquals("exit i/o and i-95 and i@x", refine("exit i/o and i-95 and i@x"))
        assertEquals("i'mm i'ven", refine("i'mm i'ven"))
    }

    @Test fun aHyphenNextToItKeepsItLower() {
        assertEquals("x-i and i-x and i-95", refine("x-i and i-x and i-95"))
        assertEquals("so I - you", refine("so i - you")) // a spaced dash is prose
    }

    @Test fun codeLikeTextIsLeftAlone() {
        assertEquals("a[i] = 0", refine("a[i] = 0"))
        assertEquals("x(i) = 1", refine("x(i) = 1"))
        assertEquals("call f(i) now and (i)x", refine("call f(i) now and (i)x")) // no operator: the bracket after a letter, and a letter after the bracket
        assertEquals("for i in range", refine("for i in range"))
        assertEquals("i = 1 and i++ and i += 2 and i < n", refine("i = 1 and i++ and i += 2 and i < n"))
        assertEquals("n < i and x = i", refine("n < i and x = i"))
        assertEquals("a.i and i.e and 2i and i2", refine("a.i and i.e and 2i and i2"))
        assertEquals("{i} and [i]", refine("{i} and [i]"))
        // positive control: the same letter as a pronoun next to these words
        assertEquals("then I know, for I think; (I know)", refine("then i know, for i think; (i know)"))
        assertEquals("then I in turn", refine("then i in turn")) // "in" after it is no loop without "for" in front
    }

    @Test fun aSentenceMarkOrQuoteNextToItStillCounts() {
        assertEquals("yes, I. Then \"I\" and I? I!", refine("yes, i. Then \"i\" and i? i!"))
        assertEquals("so I, then I", refine("so i, then i"))
        assertEquals("then (I) and (I).", refine("then (i) and (i)."))
    }

    @Test fun onlyEnglishIsChanged() {
        assertEquals("i think", refine("i think", "bg"))
        assertEquals("i think", refine("i think", "fr"))
    }

    @Test fun theSentenceStartStillGetsItsCapitalFromTheOtherRule() {
        assertEquals("I think so.", Refine.refine("i think so", "en", startsSentence = true, atEnd = true, lexicon = null))
    }
}
