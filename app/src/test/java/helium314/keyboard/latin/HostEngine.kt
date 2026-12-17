// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.ScriptUtils.script
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import org.junit.Assume
import org.junit.runners.model.FrameworkMethod
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.internal.bytecode.InstrumentationConfiguration
import java.io.File
import java.util.Random

/**
 * Runs a test against the keyboard's real dictionary engine (app/src/main/jni) instead of the stubs Robolectric puts in place of
 * native methods: the four classes with native methods are left as they are, and [HostEngine.load] loads the engine built for the
 * host JVM by tools/typing-test.sh (the sources of the APK's libjni_latinime.so, compiled with g++).
 */
class HostEngineTestRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method)).apply {
            NATIVE_CLASSES.forEach { doNotInstrumentClass(it) }
        }.build()

    companion object {
        val NATIVE_CLASSES = listOf(
            "com.android.inputmethod.latin.BinaryDictionary",
            "com.android.inputmethod.latin.DicTraverseSession",
            "com.android.inputmethod.keyboard.ProximityInfo",
            "com.android.inputmethod.latin.utils.BinaryDictionaryUtils",
        )
    }
}

object HostEngine {
    /** The directory with the host build of the engine (libjni_latinime.so), set by tools/typing-test.sh; absent in the ordinary unit test run. */
    val dir: String? get() = System.getProperty("taen.hostJni")

    private var loaded = false

    /**
     * Loads the engine into the class loader of the test (its JNI_OnLoad registers the native methods of
     * [HostEngineTestRunner.NATIVE_CLASSES]). Without the host build (the ordinary unit test run, which has no compiler step) the
     * test is skipped: tools/typing-test.sh runs it and fails when it is skipped there.
     */
    @Synchronized fun load() {
        Assume.assumeTrue("the host build of the engine is not given (tools/typing-test.sh runs this test)", dir != null)
        if (loaded) return
        System.load(File(dir!!, "libjni_latinime.so").absolutePath)
        loaded = true
    }
}

/**
 * The keyboard switcher of the device without a view: [getKeyboard] is the real keyboard of the current subtype, built by the
 * app's own KeyboardLayoutSet at the app's own keyboard size for the display of the test (the qualifiers of the test class).
 */
@Implements(KeyboardSwitcher::class)
class ShadowRealKeyboardSwitcher {
    @Implementation
    fun getMainKeyboardView(): MainKeyboardView = Mockito.mock(MainKeyboardView::class.java)
    @Implementation
    fun setKeyboard(keyboardId: Int, toggleState: KeyboardSwitcher.KeyboardSwitchState) = Unit
    @Implementation
    fun setOneHandedModeEnabled(enabled: Boolean, force: Boolean) = Unit
    @Implementation
    fun getCurrentKeyboardScript(): String = RichInputMethodManager.getInstance().currentSubtype.locale.script()
    @Implementation
    fun getKeyboard(): Keyboard = keyboard()
    @Implementation
    fun showToast(text: String, briefToast: Boolean) { toasts.add(text) } // no view to show it on: recorded

    companion object {
        val toasts = ArrayList<String>()
        lateinit var ime: LatinIME
        private var cached: Pair<String, Keyboard>? = null

        fun keyboard(): Keyboard {
            val subtype = RichInputMethodManager.getInstance().currentSubtype
            val id = subtype.rawSubtype.extraValue + subtype.locale
            cached?.let { if (it.first == id) return it.second }
            val sv = Settings.getValues()
            val ei = EditorInfo().apply { inputType = ShadowInputMethodService.currentInputType }
            val kb = KeyboardLayoutSet.Builder(ime, ei, sv)
                .setKeyboardGeometry(ResourceUtils.getKeyboardWidth(ime, sv), ResourceUtils.getKeyboardHeight(ime.resources, sv))
                .setSubtype(subtype)
                .build().getKeyboard(KeyboardElement.ALPHABET)
            cached = id to kb
            return kb
        }

        fun reset() { cached = null }
    }
}

/**
 * Typing on the device path: key taps (code and keyboard coordinates, as KeyboardActionListenerImpl hands them to LatinIME.onEvent)
 * into a fresh text field of the fake input connection, with the real keyboard, InputLogic, Suggest and the bundled dictionaries.
 * The field has auto-correction (TYPE_TEXT_FLAG_AUTO_CORRECT, no auto-capitalisation) and IME_FLAG_NO_PERSONALIZED_LEARNING, so
 * nothing typed is learned and every word meets the same dictionaries.
 */
class TypingKit(val ime: LatinIME) {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * Switches to the subtype of [localeTag] with the main layout [layout] (null: the first one, bg: Bulgarian phonetic, en_US: QWERTY)
     * and waits for its main dictionary.
     */
    fun start(localeTag: String, layout: String? = null) {
        ShadowRealKeyboardSwitcher.ime = ime
        ShadowRealKeyboardSwitcher.reset()
        ShadowInputMethodService.reset()
        ime.prefs().edit { clear() }
        ShadowInputMethodService.currentInputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        field()
        val locale = localeTag.constructLocale()
        val subtypes = SubtypeSettings.getResourceSubtypesForLocale(locale)
        val subtype = if (layout == null) subtypes.first() else subtypes.first { it.extraValue.contains("MAIN:$layout,") }
        if (layout != null) SubtypeSettings.addEnabledSubtype(ime.prefs(), subtype) // the user adds the layout in the language settings
        ime.switchToSubtype(subtype)
        val end = System.currentTimeMillis() + 60_000
        while (!(facilitator.hasAtLeastOneInitializedMainDictionary() && facilitator.mainLocale.language == locale.language)) {
            check(System.currentTimeMillis() < end) { "the main dictionary of $localeTag did not load" }
            idle()
            Thread.sleep(20)
        }
    }

    /** The dictionaries of the keyboard service. */
    val facilitator: DictionaryFacilitator get() =
        LatinIME::class.java.getDeclaredField("mDictionaryFacilitator").apply { isAccessible = true }.get(ime) as DictionaryFacilitator

    /** A new, empty field (onStartInput as for a field the user taps into). */
    fun field() {
        ShadowInputMethodService.text = ""
        ShadowInputMethodService.selectionStart = 0
        ShadowInputMethodService.selectionEnd = 0
        ShadowInputMethodService.composingStart = -1
        ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo().apply {
            inputType = ShadowInputMethodService.currentInputType
            imeOptions = ShadowInputMethodService.currentImeOptions
        }
        ime.mHandler.onStartInput(ei, false)
        ime.mHandler.onStartInputView(ei, false)
        idle()
    }

    val keyboard: Keyboard get() = ShadowRealKeyboardSwitcher.keyboard()

    fun key(ch: Char): Key = keyboard.getKey(ch.code) ?: error("no key for '$ch' on ${keyboard.mId}")

    /**
     * Taps [text] key by key (a space: the space key) and returns the text of the field. Each tap lands at the centre of its key, or,
     * with [rnd], at a Gaussian offset of [noise] key widths and heights from it, kept inside the key (so the tap types that key). An
     * upper-case letter is the code the shifted keyboard sends from the same key.
     */
    fun tap(text: String, rnd: Random? = null, noise: Double = 0.0): String {
        for (ch in text) {
            val k = key(ch.lowercaseChar())
            var x = k.x + k.width / 2
            var y = k.y + k.height / 2
            if (rnd != null && noise > 0) {
                x = (x + rnd.nextGaussian() * noise * k.width).toInt().coerceIn(k.x + 1, k.x + k.width - 2)
                y = (y + rnd.nextGaussian() * noise * k.height).toInt().coerceIn(k.y + 1, k.y + k.height - 2)
            }
            ime.onEvent(Event.createSoftwareKeypressEvent(ch.code, 0, x, y, false))
            idle()
        }
        return ShadowInputMethodService.text
    }

    /** What [typed] followed by a space becomes in a fresh field. */
    fun commit(typed: String, rnd: Random? = null, noise: Double = 0.0): String {
        field()
        return tap("$typed ", rnd, noise)
    }

    /** The suggestions shown after [typed] (no space): word, score and whether the space would auto-correct to the first. */
    fun suggestions(typed: String): Pair<Boolean, List<Pair<String, Int>>> {
        field()
        tap(typed)
        ime.mInputLogic.performUpdateSuggestionStripSync(Settings.getValues(), SuggestedWords.INPUT_STYLE_TYPING)
        val sw = ime.mInputLogic.mSuggestedWords
        return sw.mWillAutoCorrect to (0 until sw.size()).map { sw.getInfo(it).mWord to sw.getInfo(it).mScore }
    }

    /** The words the strip offers after [previous] and a space in a fresh field (dictionary predictions; no next-word model in tests). */
    fun predictions(previous: String): List<String> {
        field()
        tap("$previous ")
        ime.mInputLogic.performUpdateSuggestionStripSync(Settings.getValues(), SuggestedWords.INPUT_STYLE_PREDICTION)
        val sw = ime.mInputLogic.mSuggestedWords
        return (0 until sw.size()).map { sw.getInfo(it).mWord }
    }

    /**
     * The letter keys next to the key of [ch] on the keyboard: the keys left and right of it in its row and the keys of the rows
     * above and below whose horizontal span overlaps its own (a finger that misses the key lands on one of them).
     */
    fun neighbours(ch: Char): List<Char> {
        val k = key(ch)
        return keyboard.sortedKeys.filter { o ->
            o !== k && o.code > 0 && Character.isLetter(o.code) && run {
                val sameRow = o.y == k.y
                val adjacentRow = kotlin.math.abs(o.y - k.y) in 1..(k.height + k.verticalGap) * 3 / 2
                val overlap = minOf(o.x + o.width, k.x + k.width) - maxOf(o.x, k.x)
                val touching = o.x - (k.x + k.width) in 0..k.width / 2 || k.x - (o.x + o.width) in 0..k.width / 2
                (sameRow && touching) || (adjacentRow && overlap > 0)
            }
        }.map { it.code.toChar() }
    }
}
