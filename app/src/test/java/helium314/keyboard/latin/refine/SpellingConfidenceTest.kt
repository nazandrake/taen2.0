// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The confidence rule of the spelling step: a word is respelled only when the choice is clear. Expected values are written by hand from the
 * rule (see [SpellingRefiner]): a candidate with a letter missing in the typed word, or two swapped, comes before one that drops or replaces
 * a letter; it must be the only one of its kind and have the frequency [SpellingRefiner.MIN_FREQUENCY], a word of at most
 * [SpellingRefiner.SHORT_WORD] letters needs to have one candidate only, and a word next to an unknown word stays.
 * The words are made up so that every candidate has the kind the test needs.
 */
class SpellingConfidenceTest {
    private class Words(vararg entries: Pair<String, Int>) : Lexicon {
        private val map = mapOf(*entries)
        override fun isWord(word: String) = word in map
        override fun frequency(word: String) = map[word] ?: Lexicon.NOT_A_WORD
    }

    private fun en(vararg e: Pair<String, Int>) = SpellingRefiner(Words(*e), "en")

    // "abcdf" is the typed word: "abcdef" and "abcdfg" each need one more letter (a missing letter), "abcdx" has one letter replaced

    @Test fun aCandidateWithAMissingLetterBeatsAMoreFrequentOneWithAReplacedLetter() {
        assertEquals("abcdef", en("abcdef" to 100, "abcdx" to 250).refine("abcdf"))
        assertEquals("abcdx", en("abcdx" to 250).refine("abcdf")) // positive control: alone, the replaced-letter word is taken
        assertEquals("abcdf", en("abcdf" to 100, "abcd" to 200, "abcdx" to 200).refine("abcdf")) // known: stays
    }

    @Test fun aCandidateWithALetterTooManyIsOnlyTakenWhenNoOtherKindIsThere() {
        assertEquals("abcd", en("abcd" to 200).refine("abcdd")) // the extra letter dropped
        assertEquals("abcdde", en("abcdde" to 60, "abcd" to 200).refine("abcdd")) // a missing letter first
    }

    @Test fun twoCandidatesOfTheSameKindLeaveTheWordWhateverTheirFrequency() {
        assertEquals("abcdf", en("abcdef" to 100, "abcdfg" to 99).refine("abcdf"))
        assertEquals("abcdf", en("abcdef" to 250, "abcdfg" to 20).refine("abcdf")) // a wide gap does not make it clear
        assertEquals("abcdef", en("abcdef" to 100).refine("abcdf")) // positive control: alone
    }

    @Test fun aRivalOfAnotherKindDoesNotBlockTheCommonKind() {
        // two words with a replaced letter and a more frequent one with a letter too many do not count against the missing-letter word
        assertEquals("abcdef", en("abcdef" to 100, "abcdx" to 250, "abcdy" to 249, "abcd" to 255).refine("abcdf"))
        // a swapped-letter word and a missing-letter word are of the same kind: two candidates
        assertEquals("abcdf", en("abcdef" to 100, "abcfd" to 90).refine("abcdf"))
        // two swapped-letter words ("abcfd", "bacdf") are two candidates as well
        assertEquals("abcdf", en("abcfd" to 100, "bacdf" to 30).refine("abcdf"))
        assertEquals("abcfd", en("abcfd" to 100).refine("abcdf"))
    }

    @Test fun aRareCandidateIsNotTaken() {
        assertEquals("abcdf", en("abcdef" to 19).refine("abcdf"))
        assertEquals("abcdef", en("abcdef" to 20).refine("abcdf"))
    }

    @Test fun aShortWordNeedsOneCandidateOnly() {
        // 4 letters: two candidates 60 apart, still not taken; one candidate: taken
        assertEquals("abcd", en("abcde" to 100, "abcdz" to 40).refine("abcd"))
        assertEquals("abcde", en("abcde" to 100).refine("abcd"))
        // 5 letters with a rival of another kind: taken
        assertEquals("abcdef", en("abcdef" to 100, "abcdx" to 40).refine("abcde"))
        // a rival of another kind counts too
        assertEquals("abcd", en("abcde" to 100, "abcx" to 200).refine("abcd"))
    }

    @Test fun aWordNextToAnUnknownWordStays() {
        val r = en("abcdef" to 100, "the" to 250, "Anna" to 200)
        assertEquals("abcdf xyzzy", r.refine("abcdf xyzzy")) // the next word is unknown
        assertEquals("xyzzy abcdf", r.refine("xyzzy abcdf")) // the word before is unknown
        assertEquals("the abcdef", r.refine("the abcdf")) // positive control: known neighbour
        assertEquals("abcdef the", r.refine("abcdf the"))
        assertEquals("Anna abcdef", r.refine("Anna abcdf")) // a name next to it is no sign of another language
        assertEquals("Xyzzy abcdef", r.refine("Xyzzy abcdf")) // not even a capitalised word that is in no dictionary
        assertEquals("the 12 abcdef", r.refine("the 12 abcdf")) // nor is a number
        assertEquals("abcdef", r.refine("abcdf")) // no neighbour
    }

    @Test fun aWordNextToAnUnknownWordOfAnotherScriptStays() {
        val r = en("abcdef" to 100, "the" to 250)
        assertEquals("abcdf привет", r.refine("abcdf привет"))
        assertEquals("the abcdef", r.refine("the abcdf"))
    }

    @Test fun theSameTypoIsDecidedForEachPlace() {
        val r = en("abcdef" to 100, "the" to 250)
        // the first has a known neighbour, the second has an unknown one on the other side
        assertEquals("abcdef the abcdf xyzzy", r.refine("abcdf the abcdf xyzzy"))
    }

    @Test fun aNameIsNoRivalAndNoCorrection() {
        // a capital-only word one edit away is never taken for a lower-case word, and it does not block the clear one
        assertEquals("abcdef", en("abcdef" to 100, "Abcdfg" to 250).refine("abcdf"))
        assertEquals("abcdf", en("Abcdfg" to 250).refine("abcdf"))
        assertEquals("Friday", en("Friday" to 200).refine("friday")) // the capital of the same word is no edit
    }

    @Test fun aNameTypedInLowerCaseIsNeverRespelledToAnotherWord() {
        // the dictionary holds the typed word in capital: it never becomes the rival, however near or frequent; with a rival it stays as typed
        assertEquals("in paris", en("Paris" to 200, "parish" to 100, "in" to 250).refine("in paris"))
        assertEquals("brian", en("Brian" to 150, "brain" to 220).refine("brian"))
        assertEquals("alice", en("Alice" to 150, "malice" to 200).refine("alice"))
        assertEquals("a pad thai", en("Thai" to 150, "that" to 200, "a" to 250, "pad" to 100).refine("a pad thai")) // a foreign phrase
        // positive controls: alone, the capital is taken; without the name the same typo is respelled to the rival
        assertEquals("in Paris", en("Paris" to 200, "in" to 250).refine("in paris"))
        assertEquals("parish", en("parish" to 100).refine("paris"))
        // a word of the lexicon in the typed case stays as it is
        assertEquals("paris", en("paris" to 100, "Paris" to 200, "parish" to 150).refine("paris"))
    }

    @Test fun aBulgarianNameTypedInLowerCaseIsNeverRespelledToAnotherWord() {
        val bg = SpellingRefiner(Words("Мария" to 150, "мариям" to 200, "в" to 250), "bg")
        assertEquals("в мария", bg.refine("в мария"))
        assertEquals("мариям", bg.refine("мариям"))
        assertEquals("в Мария", SpellingRefiner(Words("Мария" to 150, "в" to 250), "bg").refine("в мария")) // positive control
        assertEquals("в мариям", SpellingRefiner(Words("мариям" to 200, "в" to 250), "bg").refine("в мария")) // positive control
    }

    @Test fun bulgarianFollowsTheSameRule() {
        val bg = SpellingRefiner(Words("добър" to 200, "добре" to 230, "къде" to 200, "ден" to 100, "днес" to 250), "bg")
        assertEquals("добър ден", bg.refine("добър ден"))
        // "кде": one candidate of the missing-letter kind but "где"-like rivals make a short word stay
        assertEquals("кде добър", SpellingRefiner(Words("къде" to 200, "кое" to 100, "добър" to 200), "bg").refine("кде добър"))
        assertEquals("къде добър", SpellingRefiner(Words("къде" to 200, "добър" to 200), "bg").refine("кде добър"))
    }

    // ---- the edges of the rule -------------------------------------------------------------------------------------------------

    @Test fun aCommaDoesNotSeparateTwoUnknownWords() {
        val r = en("abcdef" to 100, "the" to 250)
        assertEquals("abcdf, xyzzy", r.refine("abcdf, xyzzy"))
        assertEquals("abcdef, the", r.refine("abcdf, the"))
    }

    @Test fun aContractionWithALetterMissingIsOneEdit() {
        assertEquals("don't", en("don't" to 200).refine("dont")) // short, but the only candidate
        assertEquals("dont", en("don't" to 200, "done" to 150).refine("dont")) // short with a rival: stays
        assertEquals("didnt", en("didn't" to 200, "didnt" to 5).refine("didnt")) // a word of the lexicon stays as typed
    }

    @Test fun aLookAlikeFixIsNotBlockedByAnUnknownNeighbour() {
        assertEquals("сутринта xyzzy", SpellingRefiner(Words("сутринта" to 200), "bg").refine("cутринта xyzzy"))
    }

    @Test fun aNeighbourWithATypographicApostropheIsKnown() {
        val r = en("abcdef" to 100, "it's" to 250)
        assertEquals("it’s abcdef", r.refine("it’s abcdf"))
    }

    @Test fun aNameThatNeedsOnlyItsCapitalHasNoRival() {
        assertEquals("Friday", en("Friday" to 200).refine("friday"))
        assertEquals("friday", en("Friday" to 200, "fridax" to 190).refine("friday")) // a rival word: two candidates, the word stays
    }

    @Test fun theRefineStepGivesItsClockToTheTimeBudget() {
        val lexicon = Words("abcdef" to 100)
        assertEquals("abcdef", Refine.refine("abcdf", "en", false, false, lexicon, clock = { 0L })) // a fixed clock never runs out
        var t = 0L
        // each reading is two seconds later than the one before: the budget (1.5 s) is spent before the first word is looked up
        assertEquals("abcdf", Refine.refine("abcdf", "en", false, false, lexicon, clock = { t += 2_000_000_000L; t }))
    }

    @Test fun anEmptyLexiconChangesNothing() {
        assertEquals("abcdf the xyzzy", en().refine("abcdf the xyzzy"))
    }
}
