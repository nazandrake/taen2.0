// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.settings

import android.content.SharedPreferences
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.profiles.ProfileKeys
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No setting, stored value or combination of settings may make keys overlap or collapse.
 * The rectangles are the ones the layout code produces (Key.x/y/width/height); the expectations come from the contract,
 * not from what the code returned: keys are inside the keyboard, never intersect, and a key is at least 1.5 times as wide
 * and as high as the gap next to it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w448dp-h997dp-port-360dpi", shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class,
    ShadowInputMethodService::class, ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class KeySizeLimitsTest {
    private val elements = listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED, KeyboardElement.NUMPAD, KeyboardElement.PHONE)

    private fun key2(prefix: String) = createPrefKeyForBooleanSettings(prefix, findIndexOfDefaultSetting(false, false), 2)
    private fun key3(prefix: String, split: Boolean = false) = createPrefKeyForBooleanSettings(prefix, findIndexOfDefaultSetting(false, split, false), 3)

    private class Built(val width: Int, val height: Int, val keyboards: Map<KeyboardElement, Keyboard>)

    private fun <T> withIme(block: (LatinIME) -> T): T {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        try {
            Settings.init(ime)
            return block(ime)
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    private fun build(ime: LatinIME, locale: Locale, store: (SharedPreferences.Editor) -> Unit): Built {
        val prefs = ime.applicationContext.prefs()
        prefs.edit().clear().commit()
        prefs.edit().also(store).commit()
        val editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "org.example.app" }
        Settings.getInstance().loadSettings(ime, locale, InputAttributes(editor, false, ime.packageName))
        val sv = Settings.getValues()
        val themed = ContextThemeWrapper(ime, KeyboardTheme.getKeyboardTheme(ime).mStyleId)
        KeyboardLayoutSet.onKeyboardThemeChanged()
        val width = ResourceUtils.getKeyboardWidth(themed, sv)
        val height = ResourceUtils.getKeyboardHeight(themed.resources, sv)
        val set = KeyboardLayoutSet.Builder(themed, editor, sv).setKeyboardGeometry(width, height)
            .setSubtype(RichInputMethodSubtype.get(SubtypeUtilsAdditional.createDefaultSubtype(locale))).build()
        return Built(width, height, elements.associateWith { set.getKeyboard(it) })
    }

    /** Everything that is wrong with the key rectangles of [kb]; empty when the keys are fine. */
    private fun rectangleProblems(kb: Keyboard, strictSize: Boolean): List<String> {
        val keys = kb.sortedKeys.filter { !it.isSpacer }
        val problems = ArrayList<String>()
        for (k in keys) {
            val r = "${k.label}[${k.x},${k.y} ${k.width}x${k.height}]"
            if (k.width <= 0 || k.height <= 0) problems.add("empty $r")
            if (k.x < 0 || k.y < 0 || k.x + k.width > kb.mOccupiedWidth || k.y + k.height > kb.mOccupiedHeight)
                problems.add("outside ${kb.mOccupiedWidth}x${kb.mOccupiedHeight}: $r")
            // sizes are whole pixels, so one pixel of rounding is allowed
            if (strictSize && ((k.width + 1) * 2 < k.horizontalGap * 3 || (k.height + 1) * 2 < k.verticalGap * 3))
                problems.add("smaller than 1.5 gaps (${k.horizontalGap}x${k.verticalGap}): $r")
        }
        for (i in keys.indices) for (j in i + 1 until keys.size) {
            val a = keys[i]
            val b = keys[j]
            if (a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height)
                problems.add("overlap ${a.label}[${a.x},${a.y} ${a.width}x${a.height}] ${b.label}[${b.x},${b.y} ${b.width}x${b.height}]")
        }
        return problems
    }

    private fun assertFine(label: String, built: Built, strictSize: Boolean) {
        for ((element, kb) in built.keyboards) {
            // positive control: the keyboard has keys, so "no problems" is not just an empty keyboard
            assertTrue(kb.sortedKeys.count { !it.isSpacer } >= 10, "$label $element: keys were laid out")
            assertEquals(emptyList(), rectangleProblems(kb, strictSize), "$label $element in ${built.width}x${built.height}")
        }
    }

    // values that are not reachable with the sliders (stored, imported or from 2.0.9) are bounded

    @Test fun bottomRowScaleFiveIsBoundedAndTheKeyboardIsBuilt() = withIme { ime ->
        val built = build(ime, Locale.ENGLISH) { it.putFloat(key2(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX), 5f) }
        assertEquals(2f, Settings.getValues().mBottomRowScale)
        assertFine("bottom row 5", built, strictSize = false)
        assertEquals(35, built.keyboards.getValue(KeyboardElement.ALPHABET).sortedKeys.count { !it.isSpacer })
    }

    // every slider end and the worst combinations

    private fun slider(prefix: String, value: Float, n: Int = 2, split: Boolean = false): (SharedPreferences.Editor) -> Unit = {
        it.putFloat(if (n == 2) key2(prefix) else key3(prefix, split), value)
    }

    private val scenarios: List<Pair<String, (SharedPreferences.Editor) -> Unit>> = listOf(
        "default" to { _ -> },
        "number row" to { e -> e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) },
        "height min" to slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, KeyboardScaleLimits.HEIGHT.start),
        "height max" to slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, KeyboardScaleLimits.HEIGHT.endInclusive),
        "bottom row min" to slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, KeyboardScaleLimits.BOTTOM_ROW.start),
        "bottom row max" to slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, KeyboardScaleLimits.BOTTOM_ROW.endInclusive),
        "bottom padding min" to slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, KeyboardScaleLimits.BOTTOM_PADDING.start),
        "bottom padding max" to slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, KeyboardScaleLimits.BOTTOM_PADDING.endInclusive),
        "side padding max" to slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, KeyboardScaleLimits.SIDE_PADDING.endInclusive, 3),
        "key gap min" to slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, KeyboardScaleLimits.KEY_GAP.start),
        "key gap max" to slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, KeyboardScaleLimits.KEY_GAP.endInclusive),
        "side 3 + gap 2.5" to { e ->
            slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, 3f, 3)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "split, spacer 2, side 3, gap 2.5" to { e ->
            e.putBoolean(Settings.PREF_ENABLE_SPLIT_KEYBOARD, true)
            slider(Settings.PREF_SPLIT_SPACER_SCALE_PREFIX, 2f)(e)
            slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, 3f, 3, split = true)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "one-handed 2.5, side 3, gap 2.5" to { e ->
            e.putBoolean(ProfileKeys.oneHandedPortraitKey(), true)
            slider(Settings.PREF_ONE_HANDED_SCALE_PREFIX, 2.5f, 3)(e)
            slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, 3f, 3)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "number row, height min, bottom row 2, bottom padding 5, side 3, gap 2.5" to { e ->
            e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.3f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 2f)(e)
            slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 5f)(e)
            slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, 3f, 3)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "number row, height max, bottom row 2, bottom padding 5, gap 2.5" to { e ->
            e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 1.5f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 2f)(e)
            slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 5f)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "height min, bottom row 0.5, gap 2.5" to { e ->
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.3f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 0.5f)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
    )

    @Test fun noSliderEndAndNoWorstCombinationMakesKeysOverlapOrCollapse() = withIme { ime ->
        for (locale in listOf(Locale.ENGLISH, Locale("bg"))) for ((name, store) in scenarios)
            assertFine("${locale.language} $name", build(ime, locale, store), strictSize = true)
    }

    @Test fun valuesBeyondTheSlidersStayFineToo() = withIme { ime ->
        val beyond = listOf(
            "gap 5, side 5" to { e: SharedPreferences.Editor -> slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 5f)(e); slider(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, 5f, 3)(e) },
            "height 0.1, gap 5" to { e: SharedPreferences.Editor -> slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.1f)(e); slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 5f)(e) },
            "bottom padding 9, bottom row 5" to { e: SharedPreferences.Editor -> slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 9f)(e); slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 5f)(e) },
        )
        for ((name, store) in beyond) assertFine("beyond: $name", build(ime, Locale.ENGLISH, store), strictSize = true)
    }

    @Test fun limitsHaveExactEdgesAndFailClosedOnNaN() {
        assertEquals(0.5f, KeyboardScaleLimits.limitBottomRow(0.1f, 1f))
        assertEquals(2f, KeyboardScaleLimits.limitBottomRow(5f, 1f))
        assertEquals(1.25f, KeyboardScaleLimits.limitBottomRow(1.25f, 1f))
        assertEquals(1f, KeyboardScaleLimits.limitBottomRow(Float.NaN, 1f))
        assertEquals(2f, KeyboardScaleLimits.limitBottomRow(Float.POSITIVE_INFINITY, 1f))
        assertEquals(0f, KeyboardScaleLimits.limitBottomPadding(-3f, 1.5f))
        assertEquals(5f, KeyboardScaleLimits.limitBottomPadding(5.01f, 1.5f))
        assertEquals(3f, KeyboardScaleLimits.limitSidePadding(3.01f, 1f))
        assertEquals(2.5f, KeyboardScaleLimits.limitKeyGap(2.51f, 1f))
        assertEquals(0.5f, KeyboardScaleLimits.limitKeyGap(0.49f, 1f))
        assertEquals(0.3f, KeyboardScaleLimits.limitHeight(0.29f, 1f))
        assertEquals(1.5f, KeyboardScaleLimits.limitHeight(1.51f, 1f))
        assertEquals(2f, KeyboardScaleLimits.limitSplitSpacer(2.01f, 1f))
        assertEquals(1.5f, KeyboardScaleLimits.limitFont(1.51f, 1f))
        assertEquals(0.5f, KeyboardScaleLimits.limitHintFont(0.49f, 1f))
        assertEquals(1.5f, KeyboardScaleLimits.limitHintFont(1.51f, 1f))
        assertEquals(0.5f, KeyboardScaleLimits.limitFont(0.49f, 1f))
        assertEquals(0.5f, KeyboardScaleLimits.limitEmojiFont(0.49f, 1f))
        assertEquals(1.5f, KeyboardScaleLimits.limitEmojiFont(1.51f, 1f))
    }

    @Test fun gapLimitsFollowTheKeySize() {
        // hand calculation: 40 % of a 100 px pitch
        assertEquals(40f, KeyboardScaleLimits.maxGap(100f), 0.001f)
        assertEquals(0f, KeyboardScaleLimits.maxGap(0f), 0.001f)
        // vertical, bottom row scale 1 (all rows alike): 0.4 * 560 / (5 - 0.4) = 48.7
        assertEquals(48, KeyboardScaleLimits.maxVerticalGap(560, 1f))
        // bottom row 0.5 is the thinnest row: 0.2 * 560 / (5 - 0.2) = 23.3
        assertEquals(23, KeyboardScaleLimits.maxVerticalGap(560, 0.5f))
        // bottom row 2 takes from four rows, the others get (4 - 2) / 3 = 2/3: (0.4 * 2/3) * 560 / (5 - 0.4 * 2/3) = 31.5
        assertEquals(31, KeyboardScaleLimits.maxVerticalGap(560, 2f))
        assertEquals(0, KeyboardScaleLimits.maxVerticalGap(0, 1f))
        assertEquals(0, KeyboardScaleLimits.maxVerticalGap(-50, 1f))
        // a gap at the limit still leaves the key 1.5 times as high as the gap: 40 px gap in a 100 px pitch leaves 60 px
        assertTrue(100 - 40 >= 1.5 * 40)
    }

    @Test fun textSizesAreFittedToTheKey() {
        assertEquals(60f, KeyboardScaleLimits.fitLabelSize(100f, 100, 100, true), 0.001f)   // 0.6 of the height
        assertEquals(40f, KeyboardScaleLimits.fitLabelSize(100f, 40, 100, true), 0.001f)    // 1.0 of the width
        assertEquals(60f, KeyboardScaleLimits.fitLabelSize(100f, 40, 100, false), 0.001f)   // a longer label is shrunk by its width elsewhere
        assertEquals(50f, KeyboardScaleLimits.fitLabelSize(50f, 100, 100, true), 0.001f)    // small text is not touched
        assertEquals(30f, KeyboardScaleLimits.fitHintSize(100f, 100), 0.001f)
        assertEquals(20f, KeyboardScaleLimits.fitHintSize(20f, 100), 0.001f)
        // the 2.0.10 default on Android 16 (key 143 px high, letter 73 px, hint 33 px) is not touched
        assertEquals(73f, KeyboardScaleLimits.fitLabelSize(73f, 90, 143, true), 0.001f)
        assertEquals(33f, KeyboardScaleLimits.fitHintSize(33f, 143), 0.001f)
    }

    @Test fun aFittedLetterAndHintNeverShareARowOrLeaveTheKey() {
        // text size from the keyboard: 0.55 * min(2 * width, height) * sqrt(1 / heightScale) * fontScale (config_key_letter_ratio_lxx),
        // hint 0.25 * the same * hint font scale (config_key_hint_letter_ratio_lxx); capital letters are 0.72 of the text size high, 0.95 wide
        val capHeight = 0.72f
        for (height in listOf(8, 20, 37, 60, 143, 187, 300)) for (width in listOf(9, 25, 42, 60, 90, 150)) for (heightScale in listOf(0.3f, 0.5f, 1f, 1.15f, 1.5f))
            for (font in listOf(0.5f, 1f, 1.5f)) for (hintFont in listOf(0.5f, 1f, 1.5f)) {
                val base = minOf(2 * width, height) * Math.sqrt(1.0 / heightScale).toFloat()
                val letter = KeyboardScaleLimits.fitLabelSize(0.55f * base * font, width, height, true)
                val hint = KeyboardScaleLimits.fitHintSize(0.25f * base * hintFont, height)
                val where = "key ${width}x$height heightScale $heightScale font $font hint $hintFont"
                assertTrue(letter * 0.95f <= width + 0.001f, "letter width $where")
                assertTrue(letter * capHeight <= 0.6f * 0.72f * height + 0.001f, "letter height $where")
                // the letter is centered, the hint sits in the top corner: the hint's bottom edge is above the letter's top edge
                assertTrue(hint * capHeight <= height / 2f - letter * capHeight / 2f, "hint over letter $where")
            }
    }

    @Test fun storedValuesBeyondTheSliderRangesAreBounded() = withIme { ime ->
        build(ime, Locale.ENGLISH) {
            it.putFloat(key2(Settings.PREF_KEY_GAP_SCALE_PREFIX), 5f)
            it.putFloat(key3(Settings.PREF_SIDE_PADDING_SCALE_PREFIX), 5f)
            it.putFloat(key2(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX), 9f)
            it.putFloat(key2(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX), 0.01f)
            it.putFloat(key2(Settings.PREF_SPLIT_SPACER_SCALE_PREFIX), 7f)
            it.putFloat(Settings.PREF_FONT_SCALE, 2.5f)
            it.putFloat(Settings.PREF_HINT_FONT_SCALE, 0.1f)
        }
        val sv = Settings.getValues()
        assertEquals(2.5f, sv.mKeyGapScale)
        assertEquals(3f, sv.mSidePaddingScale)
        assertEquals(5f, sv.mBottomPaddingScale)
        assertEquals(ProfileKeys.HEIGHT_MIN, sv.mKeyboardHeightScale)
        assertEquals(1.5f, sv.mFontSizeMultiplier)
        assertEquals(0.5f, sv.mHintFontSizeMultiplier)
    }
}
