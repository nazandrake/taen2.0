// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.nextword.NextWordMerge
import helium314.keyboard.latin.nextword.engine.NextWordRanker

/**
 * The strip of the next-word model with the user's learned words (P23, 2.0.9). The model orders the dictionary's predictions and adds words of the
 * active dictionaries (NextWordMerge); then the predictions of the learned words (the user-history dictionary: the user's own continuations of the
 * text before the cursor, also words the dictionaries lack) come first, in that order, followed by the rest.
 *
 * Only where [userWords] holds (DictionaryFacilitator.allowsUserWords, the rule of every suggestion: PrivacyPolicy's personalized suggestions, never
 * while locked); otherwise the model's order stays as it was. This sits outside the nextword package, which has no learning class: nothing is learned,
 * stored or read here beyond the strip, and the model itself is never trained.
 */
object NextWordLearned {
    fun strip(words: SuggestedWords, ranked: List<NextWordRanker.Candidate>, userWords: Boolean): SuggestedWords {
        val merged = NextWordMerge.reorder(words, ranked)
        if (!userWords) return merged
        val infos = (0 until merged.size()).map { merged.getInfo(it) }
        val (learned, rest) = infos.partition { it.mSourceDict.mDictType == Dictionary.TYPE_USER_HISTORY }
        if (learned.isEmpty()) return merged
        return SuggestedWords(ArrayList(learned + rest), merged.mRawSuggestions, merged.mTypedWordInfo, merged.mTypedWordValid, false,
            merged.mIsObsoleteSuggestions, merged.mInputStyle, merged.mSequenceNumber)
    }
}
