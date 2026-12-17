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

    @Test fun onlyEnglishIsChanged() {
        assertEquals("i think", refine("i think", "bg"))
        assertEquals("i think", refine("i think", "fr"))
    }

    @Test fun theSentenceStartStillGetsItsCapitalFromTheOtherRule() {
        assertEquals("I think so.", Refine.refine("i think so", "en", startsSentence = true, atEnd = true, lexicon = null))
    }
}
