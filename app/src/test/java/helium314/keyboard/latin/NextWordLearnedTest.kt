// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.nextword.NextWordGate
import helium314.keyboard.latin.nextword.engine.NextWordRanker.Candidate
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * P23 (2.0.9): on the next-word model's strip the user's learned continuations (predictions of the learned words, the user-history dictionary) come
 * before the model's order, where the field allows learned words; the model is never trained and nothing is stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class NextWordLearnedTest {
    private val main = Dictionary.PhonyDictionary(Dictionary.TYPE_MAIN)
    private val learned = Dictionary.PhonyDictionary(Dictionary.TYPE_USER_HISTORY)

    private fun info(word: String, score: Int, source: Dictionary) =
        SuggestedWordInfo(word, "", score, SuggestedWordInfo.KIND_PREDICTION, source, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    /** The dictionary's strip after "добре ": two news pairs of the main dictionary and the user's own "съм" (learned, a lower score). */
    private fun strip() = SuggestedWords(arrayListOf(info("дошли", 900, main), info("развита", 800, main), info("съм", 700, learned)),
        null, null, false, false, false, SuggestedWords.INPUT_STYLE_PREDICTION, 5)

    /** The model likes the news words better than the user's continuation. */
    private val ranked = listOf(Candidate("развита", false), Candidate("дошли", false), Candidate("съм", false))

    private fun words(s: SuggestedWords) = (0 until s.size()).map { s.getInfo(it).mWord }

    // ---- pass 1 ---------------------------------------------------------------------------------------------------------

    @Test fun theLearnedContinuationComesFirstWhereLearnedWordsAreAllowed() {
        assertEquals(listOf("съм", "развита", "дошли"), words(NextWordLearned.strip(strip(), ranked, userWords = true)))
    }

    // ---- pass 2: the rule itself, then the running keyboard in every kind of field -------------------------------------------

    @Test fun whereLearnedWordsAreNotAllowedTheModelsOrderStays() {
        assertEquals(listOf("развита", "дошли", "съм"), words(NextWordLearned.strip(strip(), ranked, userWords = false)))
    }

    @Test fun severalLearnedWordsKeepTheModelsOrderAmongThemAndTheModelsOwnWordsFollow() {
        val strip = SuggestedWords(arrayListOf(info("дошли", 900, main), info("съм", 800, learned), info("ще", 700, learned)),
            null, null, false, true, false, SuggestedWords.INPUT_STYLE_PREDICTION, 9)
        val ranked = listOf(Candidate("време", true), Candidate("ще", false), Candidate("дошли", false), Candidate("съм", false))
        val after = NextWordLearned.strip(strip, ranked, userWords = true)
        assertEquals(listOf("ще", "съм", "време", "дошли"), words(after))
        assertEquals(Dictionary.TYPE_USER_HISTORY, after.getInfo(0).mSourceDict.mDictType, "a learned entry keeps its own info")
        assertEquals(Dictionary.TYPE_NEXTWORD, after.getInfo(2).mSourceDict.mDictType, "the model's own word is still the model's (never learned when picked)")
        assertEquals(false, after.mWillAutoCorrect, "a prediction never auto-corrects")
        assertEquals(9, after.mSequenceNumber)
        assertEquals(true, after.isPrediction)
    }

    @Test fun withoutLearnedWordsOnTheStripTheResultIsTheModelsOrder() {
        val strip = SuggestedWords(arrayListOf(info("the", 900, main), info("a", 800, main)), null, null, false, false, false,
            SuggestedWords.INPUT_STYLE_PREDICTION, 2)
        val ranked = listOf(Candidate("a", false), Candidate("the", false))
        assertEquals(listOf("a", "the"), words(NextWordLearned.strip(strip, ranked, userWords = true)))
    }

    private fun withKeyboard(test: (LatinIME) -> Unit) {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        Settings.init(ime)
        try {
            ime.applicationContext.prefs().edit().clear().commit()
            test(ime)
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    private fun field(ime: LatinIME, inputType: Int = InputType.TYPE_CLASS_TEXT, imeOptions: Int = 0): SettingsValues {
        val editor = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions; packageName = "org.example.app" }
        Settings.getInstance().loadSettings(ime, Locale.ENGLISH, InputAttributes(editor, false, ime.packageName))
        return Settings.getValues()
    }

    /** What the running keyboard puts on the strip when the model's answer for [strip] arrives (NextWordTyping.onRanked, the production path). */
    private fun answer(ime: LatinIME, settings: SettingsValues): List<String> {
        val strip = strip()
        ime.mInputLogic.setSuggestedWords(strip)
        ime.mNextWord.onRanked(strip, ranked, settings)
        return words(ime.mInputLogic.mSuggestedWords)
    }

    /** Whether the model runs in the field at all (an installed, ready model with the switch on). */
    private fun modelRuns(settings: SettingsValues) = NextWordGate.runs(true, settings.mSuggestionsEnabled, settings.mBigramPredictionEnabled,
        settings.mSettingsValuesForSuggestion.mPersonalized, NextWordGate.Readiness.READY)

    private val learnedFirst = listOf("съм", "развита", "дошли")
    private val modelOrder = listOf("развита", "дошли", "съм")

    @Test fun inAPlainFieldTheRunningKeyboardPutsTheLearnedContinuationFirst() = withKeyboard { ime ->
        val plain = field(ime)
        assertEquals(true, modelRuns(plain))
        assertEquals(learnedFirst, answer(ime, plain))
    }

    @Test fun inAnIncognitoFieldNothingIsRankedUp() = withKeyboard { ime ->
        assertEquals(learnedFirst, answer(ime, field(ime)), "positive control: a plain field")
        ime.applicationContext.prefs().edit().putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true).commit()
        val incognito = field(ime)
        assertEquals(false, modelRuns(incognito), "the model does not run there")
        assertEquals(modelOrder, answer(ime, incognito), "and a late answer does not rank learned words up")
    }

    @Test fun inANoLearningFieldNothingIsRankedUp() = withKeyboard { ime ->
        assertEquals(learnedFirst, answer(ime, field(ime)), "positive control: a plain field")
        val noLearning = field(ime, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertEquals(false, modelRuns(noLearning))
        assertEquals(modelOrder, answer(ime, noLearning))
    }

    @Test fun inAPasswordFieldNothingIsRankedUp() = withKeyboard { ime ->
        assertEquals(learnedFirst, answer(ime, field(ime)), "positive control: a plain field")
        val password = field(ime, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertEquals(false, modelRuns(password))
        assertEquals(modelOrder, answer(ime, password))
    }

    @Test fun whileLockedNothingIsRankedUpWhateverTheFieldWasLoadedWith() = withKeyboard { ime ->
        val plain = field(ime)
        assertEquals(learnedFirst, answer(ime, plain), "positive control: unlocked")
        Privacy.lock(ime)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(modelOrder, answer(ime, plain), "the same field settings, loaded before the lock")
        Privacy.unlock(ime)
        assertEquals(learnedFirst, answer(ime, plain), "unlocked again")
    }

    @Test fun anAnswerForAStripThatIsNoLongerShownChangesNothing() = withKeyboard { ime ->
        val plain = field(ime)
        assertEquals(learnedFirst, answer(ime, plain), "positive control: the answer for the strip shown")
        val old = strip()
        val shown = strip()
        ime.mInputLogic.setSuggestedWords(shown)
        ime.mNextWord.onRanked(old, ranked, plain) // a late answer: the strip changed meanwhile
        assertSame(shown, ime.mInputLogic.mSuggestedWords, "today's strip stays")
    }

    @Test fun withTheModelOffTheStripStaysTheDictionarys() = withKeyboard { ime ->
        val plain = field(ime)
        val shown = strip()
        ime.mInputLogic.setSuggestedWords(shown)
        ime.mNextWord.offer(shown, plain, Locale.ENGLISH) // no model is installed: nothing is asked
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(shown, ime.mInputLogic.mSuggestedWords, "the dictionary's strip with its own order")
        assertEquals(listOf("дошли", "развита", "съм"), words(ime.mInputLogic.mSuggestedWords))
    }
}
