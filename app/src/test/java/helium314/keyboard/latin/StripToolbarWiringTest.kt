// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestionStripView
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.ToolbarMode
import helium314.keyboard.latin.utils.addPinnedKey
import helium314.keyboard.latin.utils.getEnabledToolbarKeys
import helium314.keyboard.latin.utils.prefs
import android.widget.TextView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.time.Duration

/**
 * The toolbar keys fill the suggestion strip while it has nothing to show, as on the phone's own keyboard: an empty field, nothing typed, a field
 * whose strip would be blank. Suggestions take their place as soon as there are any. Through the running keyboard: remove the wiring and a test fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class, ShadowFacilitator2::class])
class StripToolbarWiringTest {
    private val text = InputType.TYPE_CLASS_TEXT

    private fun withKeyboard(test: (LatinIME) -> Unit) {
        Privacy.forgetCachedState()
        ClipboardDao.forgetInstance()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        Settings.init(ime)
        KeyboardSwitcher.getInstance().onCreateInputView(ime, true)
        val keyguard = shadowOf(ime.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        keyguard.setIsDeviceLocked(false)
        try {
            test(ime)
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ClipboardDao.forgetInstance()
            ShadowInputMethodService.reset()
        }
    }

    private var fieldCount = 0

    private fun startField(ime: LatinIME, inputType: Int = text, content: String = "") {
        val id = ++fieldCount
        ShadowInputMethodService.currentFieldId = id
        ShadowInputMethodService.currentInputType = inputType
        ShadowInputMethodService.text = content
        ShadowInputMethodService.selectionStart = content.length
        ShadowInputMethodService.selectionEnd = content.length
        ShadowInputMethodService.composingStart = -1
        ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo().apply {
            this.inputType = inputType
            fieldId = id
            packageName = "org.example.app"
            initialSelStart = content.length
            initialSelEnd = content.length
        }
        ime.mHandler.onStartInput(ei, false)
        ime.mHandler.onStartInputView(ei, false)
    }

    private fun strip(ime: LatinIME) = assertNotNull(
        LatinIME::class.java.getDeclaredField("mSuggestionStripView").apply { isAccessible = true }.get(ime) as SuggestionStripView?
    )

    private fun toolbarShown(ime: LatinIME) = strip(ime).findViewById<View>(R.id.toolbar_container).visibility == View.VISIBLE
    private fun toolbarKeys(ime: LatinIME) = strip(ime).findViewById<ViewGroup>(R.id.toolbar).let { g -> (0 until g.childCount).map { g.getChildAt(it).tag } }

    // ---- pass 1: the core ---------------------------------------------------------------------------------------------------

    @Test fun anEmptyPlainFieldShowsTheToolbarKeysOfTheNewDefault() = withKeyboard { ime ->
        startField(ime)
        assertEquals(true, toolbarShown(ime), "an empty field: the toolbar keys fill the strip")
        assertEquals(listOf(ToolbarKey.CLIPBOARD, ToolbarKey.EMOJI, ToolbarKey.VOICE, ToolbarKey.UNDO, ToolbarKey.SELECT_ALL, ToolbarKey.ONE_HANDED,
            ToolbarKey.SETTINGS), toolbarKeys(ime))
    }

    // ---- pass 2: the whole behaviour ------------------------------------------------------------------------------------------

    private val password = text or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val number = InputType.TYPE_CLASS_NUMBER
    private val numberPassword = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    /** A web text field that asks for no suggestions: the default "Except web text" keeps the request, so its strip has no words. */
    private val webNoSuggestions = text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    private fun words(vararg w: String) = SuggestedWords(ArrayList(w.map { SuggestedWordInfo(it, "", 100, 0, null, 0, 0) }), null, null, false, false, false, 0, 0)

    private fun pinnedVisible(ime: LatinIME) = strip(ime).findViewById<View>(R.id.pinned_keys).visibility == View.VISIBLE
    private fun stripWords(ime: LatinIME) = strip(ime).findViewById<ViewGroup>(R.id.suggestions_strip).let { g -> (0 until g.childCount).map { g.getChildAt(it) } }
        .filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun chips(ime: LatinIME) = strip(ime).findViewById<ViewGroup>(R.id.pinned_keys).let { row -> (0 until row.childCount).map { row.getChildAt(it) } }
        .filter { it is TextView && it.tag == null }

    @Test fun suggestionsTakeThePlaceOfTheToolbar() = withKeyboard { ime ->
        startField(ime)
        assertEquals(true, toolbarShown(ime), "positive control: the empty field")
        ime.setSuggestions(words("hello", "help", "held")) // a letter typed
        assertEquals(false, toolbarShown(ime), "the words replace the toolbar")
        assertEquals(true, pinnedVisible(ime), "with the pinned keys")
        assertTrue(listOf("hello", "help", "held").all { it in stripWords(ime) }, "${stripWords(ime)}")
    }

    // the text before the cursor is the field's when it starts (the connection reads it then)
    @Test fun afterASpaceTheNextWordsComeWithoutTheToolbarFlashingInBetween() = withKeyboard { ime ->
        startField(ime, content = "hello ")
        ime.setSuggestions(words("there", "world", "again"))
        assertEquals(false, toolbarShown(ime), "positive control: words on the strip")
        ime.setNeutralSuggestionStrip() // the space: the strip is cleared at once, the next words follow a moment later
        assertEquals(false, toolbarShown(ime), "no toolbar between the space and the next words (it would flash at every word)")
        ime.setSuggestions(words("there", "world", "again"))
        assertEquals(false, toolbarShown(ime), "next words after the space: shown, no toolbar")
        assertTrue("world" in stripWords(ime), "${stripWords(ime)}")
    }

    @Test fun afterASpaceWithoutNextWordsTheToolbarFillsTheStrip() = withKeyboard { ime ->
        startField(ime, content = "zqx ")
        ime.setSuggestions(words("zqx", "zax"))
        assertEquals(false, toolbarShown(ime), "positive control: words on the strip")
        ime.setNeutralSuggestionStrip() // the space
        assertEquals(false, toolbarShown(ime), "the space alone: not yet")
        ime.setSuggestions(SuggestedWords.getEmptyInstance()) // the lookup found no next word
        assertEquals(true, toolbarShown(ime), "no next word: the toolbar keys fill the strip")
    }

    @Test fun withoutNextWordPredictionTheStripAfterASpaceGetsTheToolbar() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_BIGRAM_PREDICTIONS, false).commit()
        startField(ime, content = "hello ")
        strip(ime).setToolbarVisibility(false)
        assertEquals(false, toolbarShown(ime), "positive control: closed")
        ime.mInputLogic.performUpdateSuggestionStripSync(Settings.getValues(), SuggestedWords.INPUT_STYLE_TYPING)
        assertEquals(true, toolbarShown(ime), "no prediction after a space: the strip would be blank, the toolbar fills it")
    }

    @Test fun aFieldWithoutSuggestionsKeepsTheToolbarWhileTyping() = withKeyboard { ime ->
        startField(ime, webNoSuggestions)
        assertEquals(false, Settings.getValues().mSuggestionsEnabled, "positive control: this field has no word suggestions")
        assertEquals(true, toolbarShown(ime), "the field starts with the toolbar")
        strip(ime).setToolbarVisibility(false) // as after the chevron
        ShadowInputMethodService.text = "ab"; ShadowInputMethodService.selectionStart = 2; ShadowInputMethodService.selectionEnd = 2
        ime.mInputLogic.performUpdateSuggestionStripSync(Settings.getValues(), SuggestedWords.INPUT_STYLE_TYPING)
        assertEquals(true, toolbarShown(ime), "typing in it: the strip has no words, the toolbar fills it")
    }

    // the cursor after a space touches no word (a cursor on a word gets that word's suggestions)
    @Test fun aFieldWithTextStartsWithTheToolbarToo() = withKeyboard { ime ->
        startField(ime, content = "some text ")
        assertEquals(true, toolbarShown(ime))
        assertEquals(false, pinnedVisible(ime), "the toolbar has the strip to itself")
    }

    @Test fun aPasswordFieldKeepsItsStripWithoutTheToolbar() = withKeyboard { ime ->
        startField(ime)
        assertEquals(true, toolbarShown(ime), "positive control: a plain field")
        startField(ime, password)
        assertEquals(false, toolbarShown(ime), "a password field: no toolbar opens by itself (nothing new near the clipboard)")
        ime.setSuggestions(SuggestedWords.getEmptyInstance())
        assertEquals(false, toolbarShown(ime), "nor when its strip stays empty while typing")
        startField(ime, numberPassword)
        assertEquals(false, toolbarShown(ime), "a number password field")
    }

    private fun expandKey(ime: LatinIME) = strip(ime).findViewById<View>(R.id.suggestions_strip_toolbar_key)

    // the clipboard key of the toolbar must not reach a password field through the setting
    @Test fun withClipboardKeysInPasswordFieldsThePasswordFieldStillGetsNoToolbar() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_CLIPBOARD_IN_SECURE_FIELDS, true).commit()
        startField(ime, password)
        assertEquals(true, Settings.getValues().mPrivacy.suggestionStrip, "positive control: the setting gives the password field its strip keys")
        assertEquals(false, toolbarShown(ime), "the toolbar (with the clipboard key) does not fill the strip of a password field")
        expandKey(ime).performClick()
        assertEquals(false, toolbarShown(ime), "the expand key does not open it either")
    }

    // ---- a password field never gets the toolbar, whatever the clipboard setting says ------------------------------------------

    private val visiblePassword = text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    private val webPassword = text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    private val passwordFields = listOf("text password" to password, "visible password" to visiblePassword, "web password" to webPassword,
        "number password" to numberPassword)

    private fun secureClipboard(ime: LatinIME, on: Boolean) = ime.prefs().edit().putBoolean(Settings.PREF_CLIPBOARD_IN_SECURE_FIELDS, on).commit()
    private fun toolbarMode(ime: LatinIME, mode: ToolbarMode) {
        ime.prefs().edit().putString(Settings.PREF_TOOLBAR_MODE, mode.name).commit()
        ime.setInputView(ime.onCreateInputView()) // the strip is built for the mode
    }
    /** The pinned keys the strip shows (tags of the visible keys of the pinned row). */
    private fun visiblePinned(ime: LatinIME) = strip(ime).findViewById<ViewGroup>(R.id.pinned_keys).let { row ->
        (0 until row.childCount).map { row.getChildAt(it) }.filter { it.visibility == View.VISIBLE }.map { it.tag }
    }

    @Test fun noPasswordVariationGetsTheToolbarOrAnExpandKeyThatOpensItWhateverTheSetting() = withKeyboard { ime ->
        for (on in listOf(true, false)) {
            secureClipboard(ime, on)
            for ((name, type) in passwordFields) {
                startField(ime)
                assertEquals(true, toolbarShown(ime), "positive control before $name (setting $on): a plain field has the toolbar")
                startField(ime, type)
                assertEquals(true, Settings.getValues().mPrivacy.passwordField, "$name is a password field")
                assertEquals(on, Settings.getValues().mPrivacy.suggestionStrip, "$name: the setting decides the strip keys")
                assertEquals(false, toolbarShown(ime), "$name (setting $on): no toolbar at the field start")
                ime.setSuggestions(SuggestedWords.getEmptyInstance())
                assertEquals(false, toolbarShown(ime), "$name (setting $on): no toolbar when the strip stays empty")
                assertEquals(false, strip(ime).autoShowToolbar(), "$name (setting $on): the strip is asked directly")
                expandKey(ime).performClick()
                assertEquals(false, toolbarShown(ime), "$name (setting $on): the expand key opens nothing")
            }
        }
    }

    @Test fun aPasswordFieldKeepsExactlyTheStripOf209() = withKeyboard { ime ->
        addPinnedKey(ime.prefs(), ToolbarKey.UNDO) // a key the user pinned (the voice key is pinned by default and has its own rule)
        ime.setInputView(ime.onCreateInputView())
        startField(ime)
        assertEquals(listOf(ToolbarKey.VOICE, ToolbarKey.UNDO), visiblePinned(ime), "positive control: the pinned keys of a plain field")
        secureClipboard(ime, false)
        startField(ime, password)
        assertEquals(emptyList(), visiblePinned(ime), "setting off: no key on the strip")
        secureClipboard(ime, true)
        startField(ime, password)
        assertEquals(listOf(ToolbarKey.UNDO), visiblePinned(ime), "setting on: the key the user pinned, as in 2.0.9 (no voice key in a password field)")
        assertEquals(true, pinnedVisible(ime), "setting on: the pinned row is the strip")
        startField(ime, numberPassword)
        val tags = visiblePinned(ime)
        assertTrue(listOf(ToolbarKey.PASTE, ToolbarKey.SELECT_ALL, ToolbarKey.CLEAR_ALL).all { it in tags }, "number password: paste, select all, clear all: $tags")
        assertEquals(false, toolbarShown(ime))
    }

    @Test fun anOpenToolbarDoesNotCarryIntoAPasswordField() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_AUTO_SHOW_TOOLBAR, false).commit()
        secureClipboard(ime, true)
        startField(ime)
        expandKey(ime).performClick()
        assertEquals(true, toolbarShown(ime), "positive control: opened with the expand key in a plain field")
        startField(ime, password)
        assertEquals(false, toolbarShown(ime), "the toolbar of the field before is closed in a password field")
        expandKey(ime).performClick()
        assertEquals(false, toolbarShown(ime), "and the expand key does not open it")
    }

    @Test fun theExpandKeyAndTheAutoToolbarWorkAgainInAPlainFieldAfterAPasswordField() = withKeyboard { ime ->
        secureClipboard(ime, true)
        startField(ime, password)
        assertEquals(false, toolbarShown(ime), "positive control: the password field")
        startField(ime)
        assertEquals(true, toolbarShown(ime), "a plain field: the toolbar is back")
        expandKey(ime).performClick()
        assertEquals(false, toolbarShown(ime), "the expand key closes it")
        expandKey(ime).performClick()
        assertEquals(true, toolbarShown(ime), "and opens it")
    }

    @Test fun theExpandKeyStillOpensTheToolbarOfAnEmptyPlainFieldWhenAutoShowIsOff() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_AUTO_SHOW_TOOLBAR, false).commit()
        startField(ime)
        assertEquals(false, toolbarShown(ime), "positive control: auto show off")
        expandKey(ime).performClick()
        assertEquals(true, toolbarShown(ime), "the expand key opens it")
    }

    @Test fun otherToolbarModesInAPasswordField() = withKeyboard { ime ->
        secureClipboard(ime, true)
        toolbarMode(ime, ToolbarMode.SUGGESTION_STRIP)
        startField(ime)
        assertEquals(false, toolbarShown(ime), "suggestion strip mode, plain field: no toolbar")
        expandKey(ime).performClick()
        assertEquals(false, toolbarShown(ime), "suggestion strip mode: the expand key is not offered, it opens nothing")
        startField(ime, password)
        assertEquals(false, toolbarShown(ime), "suggestion strip mode, password field: no toolbar")
        toolbarMode(ime, ToolbarMode.TOOLBAR_KEYS)
        startField(ime)
        assertEquals(true, toolbarShown(ime), "toolbar keys mode, plain field: the toolbar is the mode")
        startField(ime, password)
        assertEquals(false, toolbarShown(ime), "toolbar keys mode, password field: no toolbar with the Clipboard key")
    }

    @Test fun aNumberFieldKeepsItsPasteSelectAllAndClearAllKeys()= withKeyboard { ime ->
        startField(ime, number)
        assertEquals(false, toolbarShown(ime))
        assertEquals(true, pinnedVisible(ime), "the field's own keys stay on the strip")
        val tags = strip(ime).findViewById<ViewGroup>(R.id.pinned_keys).let { row -> (0 until row.childCount).map { row.getChildAt(it).tag } }
        assertTrue(listOf(ToolbarKey.PASTE, ToolbarKey.SELECT_ALL, ToolbarKey.CLEAR_ALL).all { it in tags }, "$tags")
        ime.setSuggestions(SuggestedWords.getEmptyInstance())
        assertEquals(false, toolbarShown(ime), "also after typing")
    }

    @Test fun punctuationSuggestionsKeepTheirStrip() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_SUGGEST_PUNCTUATION, true).commit()
        startField(ime)
        assertTrue(Settings.getValues().mSuggestPunctuation, "positive control: the setting is on")
        assertEquals(false, toolbarShown(ime), "the strip shows punctuation: it is not empty")
    }

    @Test fun theSettingOffOrAnotherToolbarModeKeepsTheStripAsTheUserSetIt() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_AUTO_SHOW_TOOLBAR, false).commit()
        startField(ime)
        assertEquals(false, toolbarShown(ime), "Auto show toolbar off")
        ime.setSuggestions(SuggestedWords.getEmptyInstance())
        assertEquals(false, toolbarShown(ime), "off: also not after typing")
        ime.prefs().edit().putBoolean(Settings.PREF_AUTO_SHOW_TOOLBAR, true).commit()
        startField(ime)
        assertEquals(true, toolbarShown(ime), "positive control: on again")
        ime.prefs().edit().putString(Settings.PREF_TOOLBAR_MODE, ToolbarMode.SUGGESTION_STRIP.name).commit()
        startField(ime)
        assertEquals(false, Settings.getValues().mAutoShowToolbar, "the setting applies to the expandable toolbar only")
    }

    /** A copy made in another app: the Paste chip is the strip's content, the toolbar does not cover it; once it goes, the toolbar comes. */
    @Test fun thePasteChipIsShownInsteadOfTheToolbarAndTheToolbarComesWhenItGoes() = withKeyboard { ime ->
        startField(ime)
        ShadowInputMethodService.inputViewShown = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        (ime.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("t", "words"))
        ShadowInputMethodService.inputViewShown = true
        startField(ime)
        assertEquals(1, chips(ime).size, "positive control: the chip is there")
        assertEquals(false, toolbarShown(ime), "the chip is on the strip: no toolbar over it")
        assertEquals(true, pinnedVisible(ime))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60_000))
        assertEquals(0, chips(ime).size, "after 60 s the chip goes")
        assertEquals(true, toolbarShown(ime), "the empty strip gets the toolbar")
    }

    /** A copy made while the field is open and the toolbar fills the strip: the chip appears and the toolbar gives way. */
    @Test fun aCopyMadeWhileTheToolbarFillsTheStripShowsTheChip() = withKeyboard { ime ->
        startField(ime)
        assertEquals(true, toolbarShown(ime), "positive control: the empty field")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        (ime.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("t", "words"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, chips(ime).size, "the chip came")
        assertEquals(false, toolbarShown(ime), "and it is not hidden behind the toolbar")
        assertEquals(true, pinnedVisible(ime))
    }

    // the toolbar keys of a new install fit the strip without scrolling: the chevron (36 dp and 1 dp margin) and seven keys of 36 dp
    private fun keysFit(ime: LatinIME) {
        val res = ime.resources
        val key = res.getDimensionPixelSize(R.dimen.config_suggestions_strip_edge_key_width)
        val margin = Math.round(res.displayMetrics.density)
        val width = res.displayMetrics.widthPixels
        val keys = getEnabledToolbarKeys(ime.prefs()).size
        assertEquals(7, keys, "the keys of a new install")
        assertTrue(key + margin + keys * key <= width, "chevron $key + $margin and $keys x $key px within $width px")
    }

    @Config(qualifiers = "w448dp-h997dp-port-360dpi")
    @Test fun theSevenKeysFitThePixel8ProWithoutScrolling() = withKeyboard { ime ->
        assertEquals(1008, ime.resources.displayMetrics.widthPixels, "positive control: the display")
        keysFit(ime)
    }

    @Config(qualifiers = "w360dp-h640dp-port-xxhdpi")
    @Test fun theSevenKeysFitTheMiA1WithoutScrolling() = withKeyboard { ime ->
        assertEquals(1080, ime.resources.displayMetrics.widthPixels, "positive control: the display")
        keysFit(ime)
    }

    /** "Suggest clipboard content" on: a recent copy is the strip's content (a clipboard suggestion); the toolbar does not cover it. */
    @Test fun aClipboardSuggestionKeepsTheStripAndTheToolbarDoesNotCoverIt() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_SUGGEST_CLIPBOARD_CONTENT, true).putBoolean(Settings.PREF_SUGGEST_PASTE, false).commit()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(System.currentTimeMillis())) // clips are stamped with the wall clock
        ShadowInputMethodService.inputViewShown = false
        (ime.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("t", "ordinary words"))
        ShadowInputMethodService.inputViewShown = true
        startField(ime)
        fun suggestionShown(): Boolean { // the view and every parent up to the strip are visible (the strip is not in a window here)
            var v: View = strip(ime).findViewById(R.id.clipboard_suggestion_text) ?: return false
            while (v !== strip(ime)) { if (v.visibility != View.VISIBLE) return false; v = v.parent as? View ?: return false }
            return true
        }
        assertTrue(suggestionShown(), "positive control: the clipboard suggestion is on the strip")
        assertEquals(false, toolbarShown(ime), "no toolbar over it")
        ime.setSuggestions(SuggestedWords.getEmptyInstance()) // the strip is set again with no word
        assertTrue(suggestionShown(), "still the clipboard suggestion")
        assertEquals(false, toolbarShown(ime), "and still no toolbar")
    }
}
