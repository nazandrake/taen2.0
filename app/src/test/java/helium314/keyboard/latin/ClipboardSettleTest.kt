// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A copy and the field it was made in. The system reports a copy without its field, and an app can copy while its field takes the focus, so the report
 * can come before the keyboard has started its input there (measured on the reference phone: a copy made at once when a password field opened was
 * stored, one made 300 ms later was not). A copy is stored only when the field allows it when the copy arrives and still when
 * [ClipboardHistoryManager.SETTLE_MILLIS] have passed (or when the history is opened); a start of input in a private field in between drops it.
 * Remove the second check and the first tests here fail; remove the first and the control tests fail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class, ShadowFacilitator2::class])
class ClipboardSettleTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val password = text or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val settle = ClipboardHistoryManager.SETTLE_MILLIS

    private fun withKeyboard(test: (LatinIME) -> Unit) {
        Privacy.forgetCachedState()
        ClipboardDao.forgetInstance()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        SystemClock.setCurrentTimeMillis(System.currentTimeMillis()) // a clip is stamped when it is made: the clock is on the wall time, as on the phone (CanaryAtRestTest.clip)
        Settings.init(ime)
        KeyboardSwitcher.getInstance().onCreateInputView(ime, true)
        val keyguard = shadowOf(ime.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        keyguard.setIsDeviceLocked(false)
        ime.prefs().edit().putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, true).commit()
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

    private fun startField(ime: LatinIME, inputType: Int = text, packageName: String = "org.example.app", imeOptions: Int = 0) {
        val id = ++fieldCount
        ShadowInputMethodService.currentFieldId = id
        ShadowInputMethodService.currentInputType = inputType
        ShadowInputMethodService.currentImeOptions = imeOptions
        ShadowInputMethodService.currentPackage = packageName // the editor info the keyboard reads when it loads the settings of the field
        ShadowInputMethodService.text = ""
        ShadowInputMethodService.selectionStart = 0
        ShadowInputMethodService.selectionEnd = 0
        ShadowInputMethodService.composingStart = -1
        ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo().apply {
            this.inputType = inputType
            fieldId = id
            this.packageName = packageName
            this.imeOptions = imeOptions
        }
        ime.mHandler.onStartInput(ei, false)
        ime.mHandler.onStartInputView(ei, false)
    }

    /** A copy; the clipboard gives it its time stamp (the shadow takes the uptime), so a copy comes 1 ms after the one before. */
    private fun copyText(ime: LatinIME, content: String, sensitive: Boolean = false) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        val data = ClipData.newPlainText("t", content)
        if (sensitive) data.description.extras = PersistableBundle().apply { putBoolean(ClipboardManagerCompat.EXTRA_IS_SENSITIVE, true) }
        (ime.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(data)
    }

    private fun passTime(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun stored(ime: LatinIME): List<String?> = ime.clipboardHistoryManager.let { h -> (0 until h.getHistorySize()).map { h.getHistoryEntry(it)?.text } }

    // ---- pass 1: the core -------------------------------------------------------------------------------------------------------

    @Test fun aCopyThatArrivesBeforeTheKeyboardStartsInAPasswordFieldIsNotStored() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "hunter2 before the start")
        startField(ime, password) // the start of input in the field the copy was made in comes after the report of the copy
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
    }

    @Test fun theSameStepsInAPlainFieldStoreTheCopy() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "ordinary words")
        startField(ime, text)
        passTime(settle + 100)
        assertEquals(listOf<String?>("ordinary words"), stored(ime))
    }

    @Test fun aCopyIsNotStoredWhenAPasswordFieldOpenedDuringTheWaitAndAPlainFieldFollowed() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "hunter2")
        startField(ime, password) // the copy was made as this field opened
        startField(ime, text) // the user moves on before the time is up: the field at the end allows it, the one in between did not
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
    }

    // ---- pass 2: the whole behaviour ----------------------------------------------------------------------------------------------

    @Test fun everyFieldThatOpensDuringTheWaitMustAllowTheCopy() = withKeyboard { ime ->
        assertTrue(ime.protectedPrefs().edit().putString(Settings.PREF_INCOGNITO_APPS, "org.example.private").commit())
        val privateFields = listOf<Pair<String, () -> Unit>>(
            "password" to { startField(ime, password) },
            "visible password" to { startField(ime, text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) },
            "web password" to { startField(ime, text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) },
            "number password" to { startField(ime, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD) },
            "no-learning" to { startField(ime, text, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) },
            "listed app" to { startField(ime, text, packageName = "org.example.private") },
        )
        for ((name, openPrivate) in privateFields) {
            startField(ime)
            copyText(ime, "secret via $name")
            passTime(100)
            openPrivate()
            passTime(100)
            startField(ime, text)
            passTime(settle + 100)
            assertEquals(emptyList(), stored(ime), "a $name field opened during the wait: the copy is dropped")
        }
        startField(ime)
        copyText(ime, "positive control")
        passTime(100)
        startField(ime, text)
        startField(ime, text, packageName = "org.example.other")
        passTime(settle + 100)
        assertEquals(listOf<String?>("positive control"), stored(ime), "plain, plain and plain again: stored")
    }

    @Test fun aPrivateFieldThatOpensAndStaysStillDropsTheCopyAndAPrivateFieldBeforeTheCopyDoesNotTaintIt() = withKeyboard { ime ->
        startField(ime, password)
        startField(ime) // the user left the password field before the copy
        copyText(ime, "copied in the plain field")
        passTime(settle + 100)
        assertEquals(listOf<String?>("copied in the plain field"), stored(ime), "a private field that closed before the copy does not count")
    }

    @Test fun aStartWithNoFieldDuringTheWaitDropsTheCopy() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "waiting while detached")
        ime.mHandler.onStartInput(null, false) // no editor: what the keyboard is attached to is unknown
        startField(ime, text)
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime), "unknown is not allowed")
        copyText(ime, "after")
        passTime(settle + 100)
        assertEquals(listOf<String?>("after"), stored(ime), "positive control: a copy after it is stored")
    }

    @Test fun ofTwoOverlappingCopiesOnlyTheOneThatSawThePrivateFieldIsDropped() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "before the private field")
        passTime(300)
        startField(ime, password)
        passTime(100)
        startField(ime, text)
        copyText(ime, "after the private field") // made when the private field was already gone
        assertEquals(2, ime.clipboardHistoryManager.pendingCopyCount(), "positive control: both wait")
        passTime(settle + 100)
        assertEquals(listOf<String?>("after the private field"), stored(ime))
    }

    @Test fun openingTheHistoryAfterAPrivateFieldDuringTheWaitStoresNothing() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "opened too late")
        startField(ime, password)
        startField(ime, text)
        ime.clipboardHistoryManager.prepareClipboardHistory()
        assertEquals(emptyList(), stored(ime))
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount())
    }

    @Test fun aRestartOfTheSameFieldAsAPasswordFieldDropsTheCopy() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "restart")
        val ei = EditorInfo().apply { inputType = password; fieldId = fieldCount; packageName = "org.example.app" }
        ShadowInputMethodService.currentInputType = password
        ime.mHandler.onStartInput(ei, true)
        ime.mHandler.onStartInputView(ei, true)
        startField(ime, text)
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
    }

    @Test fun aCopyInAPlainFieldWaitsForTheFieldToSettleAndIsThenStored() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "ordinary words")
        passTime(settle - 100)
        assertEquals(emptyList(), stored(ime), "still waiting just before the time is up")
        passTime(200)
        assertEquals(listOf<String?>("ordinary words"), stored(ime))
    }

    @Test fun aCopyMadeInAPasswordFieldIsNotStoredWhateverFollows() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "positive control")
        passTime(settle + 100)
        assertEquals(listOf<String?>("positive control"), stored(ime), "positive control: the path stores")
        startField(ime, password)
        copyText(ime, "hunter2 in the field")
        startField(ime, text) // the user leaves the password field before the time is up
        passTime(settle + 100)
        assertEquals(listOf<String?>("positive control"), stored(ime), "a copy made in a password field is dropped, also when a plain field follows")
        startField(ime, password)
        copyText(ime, "hunter3 in the field")
        passTime(settle + 100)
        assertEquals(listOf<String?>("positive control"), stored(ime), "and when nothing follows")
    }

    @Test fun aCopyBeforeAStartInAnAppOnTheIncognitoListOrAFieldThatAsksForNoLearningIsNotStored() = withKeyboard { ime ->
        assertTrue(ime.protectedPrefs().edit().putString(Settings.PREF_INCOGNITO_APPS, "org.example.private").commit())
        startField(ime)
        copyText(ime, "from the listed app")
        startField(ime, text, packageName = "org.example.private")
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
        startField(ime)
        copyText(ime, "plain again")
        passTime(settle + 100)
        assertEquals(listOf<String?>("plain again"), stored(ime), "positive control: another app's field stores")
    }

    @Test fun aCopyFlaggedSensitiveIsNeverStoredAndTheNextOneIs() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "flagged", sensitive = true)
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
        copyText(ime, "not flagged")
        passTime(settle + 100)
        assertEquals(listOf<String?>("not flagged"), stored(ime))
    }

    @Test fun twoCopiesInQuickSuccessionAreBothStored() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "first of two")
        passTime(200)
        copyText(ime, "second of two")
        passTime(settle + 100)
        assertEquals(setOf<String?>("first of two", "second of two"), stored(ime).toSet())
        assertEquals(2, stored(ime).size)
    }

    @Test fun openingTheHistoryStoresTheCopyThatWasWaiting() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "just copied")
        assertEquals(emptyList(), stored(ime), "positive control: it waits")
        ime.clipboardHistoryManager.prepareClipboardHistory() // what the clipboard key runs before the list opens
        assertEquals(listOf<String?>("just copied"), stored(ime))
        startField(ime, password)
        passTime(settle + 100)
        assertEquals(listOf<String?>("just copied"), stored(ime), "stored once, not twice, and a later private field does not take it back")
    }

    @Test fun openingTheHistoryStillKeepsAPrivateFieldsCopyOut() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "from a plain field")
        startField(ime, password) // the start arrives before the history is opened
        ime.clipboardHistoryManager.prepareClipboardHistory()
        assertEquals(emptyList(), stored(ime))
    }

    @Test fun aWaitingCopyIsDroppedWhenTheServiceEnds() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "waiting at the end")
        assertEquals(1, ime.clipboardHistoryManager.pendingCopyCount(), "positive control: it waits")
        ime.clipboardHistoryManager.onDestroy()
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount())
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
    }

    @Test fun aWaitingCopyIsDroppedWhenTheScreenGoesOff() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "waiting at the lock")
        assertEquals(1, ime.clipboardHistoryManager.pendingCopyCount(), "positive control: it waits")
        ime.clipboardHistoryManager.onScreenOff()
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount())
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
    }

    @Test fun noCopyIsHeldAfterItsTimeIsUpOrAfterTheHistoryWasOpened() = withKeyboard { ime ->
        startField(ime)
        copyText(ime, "held for the time")
        assertEquals(1, ime.clipboardHistoryManager.pendingCopyCount())
        passTime(settle + 100)
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount(), "the text is not kept in memory once the time is up")
        copyText(ime, "held until the list opens")
        assertEquals(1, ime.clipboardHistoryManager.pendingCopyCount())
        ime.clipboardHistoryManager.prepareClipboardHistory()
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount())
        startField(ime, password)
        copyText(ime, "never held in a password field")
        assertEquals(0, ime.clipboardHistoryManager.pendingCopyCount(), "a copy that the field does not allow when it arrives is not held at all")
    }

    @Test fun theSettleTimeCoversTheMeasuredStartOfInputAndStaysShort() {
        // the keyboard started its input 0.3 to 0.6 s after a field opened on the reference phone (25 starts); a longer hold keeps text in memory longer
        assertTrue(ClipboardHistoryManager.SETTLE_MILLIS in 1000L..3000L, ClipboardHistoryManager.SETTLE_MILLIS.toString())
    }

    @Test fun withTheHistoryOffNothingIsHeldOrStored() = withKeyboard { ime ->
        ime.prefs().edit().putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, false).commit()
        startField(ime)
        copyText(ime, "history is off")
        passTime(settle + 100)
        assertEquals(emptyList(), stored(ime))
        ime.prefs().edit().putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, true).commit()
        copyText(ime, "history is on")
        passTime(settle + 100)
        assertEquals(listOf<String?>("history is on"), stored(ime), "positive control: on, the same steps store")
    }
}
