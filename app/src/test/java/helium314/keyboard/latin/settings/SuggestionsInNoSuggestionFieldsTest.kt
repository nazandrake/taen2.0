// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.settings

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Many apps mark their text fields with TYPE_TEXT_FLAG_NO_SUGGESTIONS; the system keyboard of Android phones still shows word suggestions there
 * (measured: "hel" in such a field gives hell, he'll, hello), Taen showed an empty strip. "Always show suggestions" (on unless the user turns it off)
 * shows them in a text field that asks for none. Password fields, fields of other classes and web text fields (the setting's own exception) do not change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class SuggestionsInNoSuggestionFieldsTest {
    private val noSuggestions = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    private fun withKeyboard(test: (LatinIME, Context) -> Unit) {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        Settings.init(ime)
        try {
            ime.applicationContext.prefs().edit().clear().commit() // a new install: nothing stored
            test(ime, ime.applicationContext)
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    private fun load(ime: LatinIME, inputType: Int, imeOptions: Int = 0): SettingsValues {
        val editor = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions; this.packageName = "org.example.app" }
        Settings.getInstance().loadSettings(ime, Locale.ENGLISH, InputAttributes(editor, false, ime.packageName))
        return Settings.getValues()
    }

    // ---- pass 1: the default ------------------------------------------------------------------------------------------

    @Test fun aTextFieldThatAsksForNoSuggestionsShowsThemByDefault() = withKeyboard { ime, _ ->
        assertTrue(load(ime, noSuggestions).mSuggestionsEnabled)
    }

    // ---- pass 2: where it does not apply, the user's choice, the privacy decision --------------------------------------------

    @Test fun passwordFieldsStillHaveNoSuggestions() = withKeyboard { ime, _ ->
        assertTrue(load(ime, noSuggestions).mSuggestionsEnabled) // control
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertFalse(load(ime, InputType.TYPE_CLASS_TEXT or variation).mSuggestionsEnabled, "password variation $variation")
            assertFalse(load(ime, noSuggestions or variation).mSuggestionsEnabled, "password variation $variation, no suggestions")
        }
        assertFalse(load(ime, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD).mSuggestionsEnabled, "number password")
    }

    @Test fun webTextFieldsKeepTheirRequestUnlessTheUserSaysOtherwise() = withKeyboard { ime, ctx ->
        assertTrue(load(ime, noSuggestions).mSuggestionsEnabled) // control
        val webNoSuggestions = noSuggestions or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        assertFalse(load(ime, webNoSuggestions).mSuggestionsEnabled)
        ctx.prefs().edit().putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS_EXCEPT_WEB_TEXT, false).commit()
        assertTrue(load(ime, webNoSuggestions).mSuggestionsEnabled)
    }

    @Test fun theUserCanTurnItOffAndOtherFieldsAreUnchanged() = withKeyboard { ime, ctx ->
        assertTrue(load(ime, noSuggestions).mSuggestionsEnabled) // control
        ctx.prefs().edit().putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false).commit()
        assertFalse(load(ime, noSuggestions).mSuggestionsEnabled, "the user's choice")
        assertTrue(load(ime, InputType.TYPE_CLASS_TEXT).mSuggestionsEnabled, "a plain text field still has them")
        ctx.prefs().edit().putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, true).commit()
        assertTrue(load(ime, noSuggestions).mSuggestionsEnabled)
        assertFalse(load(ime, InputType.TYPE_CLASS_NUMBER).mSuggestionsEnabled, "a number field has no word suggestions")
        assertFalse(load(ime, InputType.TYPE_CLASS_PHONE).mSuggestionsEnabled, "a phone field has no word suggestions")
    }

    @Test fun whatMayBeLearnedIsStillDecidedByThePrivacyRules() = withKeyboard { ime, _ ->
        val shown = load(ime, noSuggestions)
        assertTrue(shown.mSuggestionsEnabled) // control: shown
        assertFalse(shown.mPrivacy.incognito, "an ordinary field that asks for no suggestions is not incognito")
        val noLearning = load(ime, noSuggestions, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(noLearning.mSuggestionsEnabled, "shown in a no-learning field too")
        assertTrue(noLearning.mPrivacy.incognito, "but nothing is learned there and no learned word is offered")
        assertFalse(noLearning.mSettingsValuesForSuggestion.mPersonalized, "no learned or personal word")
    }
}
