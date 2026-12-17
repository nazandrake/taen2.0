// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import helium314.keyboard.latin.DictionaryFacilitator
import java.util.Locale

/**
 * The words of the keyboard's own dictionaries for [SpellingRefiner]: a word is known when it is in a main dictionary of the active
 * languages or is one of [userWords] (the personal and learned words, given only where the field allows them as suggestions: they only
 * ever keep a word as it is); candidates and their frequencies come from the main dictionaries alone. Nothing is loaded or kept here.
 */
class FacilitatorLexicon(private val facilitator: DictionaryFacilitator, userWords: Collection<String>?) : Lexicon {
    private val user: Set<String> = userWords?.mapTo(HashSet()) { it.lowercase(Locale.ROOT) } ?: emptySet()

    // also true when a main dictionary is not loaded: nothing is changed then
    override fun isWord(word: String) = facilitator.isMainDictionaryWord(word) || word.lowercase(Locale.ROOT) in user

    override fun frequency(word: String) = facilitator.getMainFrequency(word)
}
