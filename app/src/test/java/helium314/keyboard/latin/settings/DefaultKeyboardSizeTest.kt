// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.settings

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
import helium314.keyboard.latin.ImeSwitcher
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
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
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The portrait keyboard on the reference phone: a Pixel 8 Pro in its default display mode (1008 x 2244 px, 2.25 px per dp), Android 16.
 * Taen leaves out the system's keyboard bar there (back and switcher, 48 dp = 108 px, measured on an emulator with the same display) and shows its own
 * language key; the keyboard then reached down to the gesture area (54 px, 24 dp, which the keyboard view keeps free) and sat 85 px lower than the
 * phone's own keyboard. While the bar is left out, its height is left free under the keys (ImeSwitcher.spaceBelowKeys): the keys keep their size.
 * Reference (screenshot of the phone's own keyboard with toolbar, number row, three letter rows and the bottom row): window 913 px from its top to the
 * bottom of the screen, rows 130.9 px apart. Computed here: keyboard height max(min(205.6 dp, 46 % of the height), 61.8 % of the width) = 622 px,
 * x 110 % = 684 px, strip 40 dp = 90 px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w448dp-h997dp-port-360dpi", shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class,
    ShadowInputMethodService::class, ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class DefaultKeyboardSizeTest {
    private val gestureArea = 54
    private val bar = 108

    @AfterTest fun after() {
        ImeSwitcher.requested = false
        ImeSwitcher.hiddenBarHeight = 0
    }

    private class Measured(val strip: Int, val keyboard: Keyboard, val space: Int) {
        /** The window from its top to the bottom of the screen when the system's bar is left out. */
        val windowWithoutBar get() = strip + keyboard.mOccupiedHeight + space + 54
    }

    private fun measure(barLeftOut: Boolean, store: (android.content.SharedPreferences.Editor) -> Unit = {}): Measured {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        try {
            Settings.init(ime)
            val prefs = ime.applicationContext.prefs()
            prefs.edit().clear().commit()
            prefs.edit().also(store).commit()
            ImeSwitcher.hiddenBarHeight = bar // what the keyboard window of that phone reports
            ImeSwitcher.requested = barLeftOut
            val editor = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "org.example.app" }
            Settings.getInstance().loadSettings(ime, Locale.ENGLISH, InputAttributes(editor, false, ime.packageName))
            val sv = Settings.getValues()
            val themed = ContextThemeWrapper(ime, KeyboardTheme.getKeyboardTheme(ime).mStyleId)
            KeyboardLayoutSet.onKeyboardThemeChanged() // a keyboard built by an earlier measurement is not taken from the cache
            val width = ResourceUtils.getKeyboardWidth(themed, sv)
            val height = ResourceUtils.getKeyboardHeight(themed.resources, sv)
            val set = KeyboardLayoutSet.Builder(themed, editor, sv).setKeyboardGeometry(width, height)
                .setSubtype(RichInputMethodSubtype.get(SubtypeUtilsAdditional.createDefaultSubtype(Locale.ENGLISH))).build()
            return Measured(themed.resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height), set.getKeyboard(KeyboardElement.ALPHABET),
                ImeSwitcher.spaceBelowKeys(sv.mIsFloatingKeyboard))
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    /** The y of each key row (keys of the alphabet, top first). */
    private fun rows(k: Keyboard): List<Int> = k.sortedKeys.filter { it.width > 0 }.map { it.y }.distinct().sorted()
    private fun keysBottom(k: Keyboard): Int = k.sortedKeys.maxOf { it.y + it.height }

    // ---- pass 1: the default keyboard with the bar left out -------------------------------------------------------------------

    @Test fun withTheBarLeftOutTheKeyboardIsHigherByTheBarsHeight() {
        val m = measure(barLeftOut = true)
        assertEquals(684, m.keyboard.mOccupiedHeight, "the keyboard of 2.0.8: 622 px x 110 %")
        assertEquals(bar, m.space, "the bar's height is left free under the keys")
        assertEquals(90 + 684 + 108 + 54, m.windowWithoutBar, "window 936 px (2.0.8: 828 px; the phone's own keyboard 913 px)")
    }

    // ---- pass 2: the bar shown, the rows, the user's values, the floating keyboard, the project's reference phone -------------------

    private fun sameKeys(a: Keyboard, b: Keyboard, what: String) {
        assertEquals(a.mOccupiedHeight, b.mOccupiedHeight, "$what: keyboard height")
        assertEquals(rows(a), rows(b), "$what: rows")
        assertEquals(a.sortedKeys.map { it.height }, b.sortedKeys.map { it.height }, "$what: key heights")
    }

    @Test fun withTheBarShownNothingIsAddedAndTheKeysAreTheSame() {
        val shown = measure(barLeftOut = false)
        val leftOut = measure(barLeftOut = true)
        assertEquals(0, shown.space, "the system's bar takes its own place under the keyboard")
        assertEquals(bar, leftOut.space, "positive control: left out, the space is there")
        sameKeys(shown.keyboard, leftOut.keyboard, "bar shown and left out")
    }

    @Test fun withTheNumberRowTheRowsHaveTheSizeOfTheReference() {
        val m = measure(barLeftOut = true) { it.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        val r = rows(m.keyboard)
        assertEquals(5, r.size, "number row, three letter rows and the bottom row: $r")
        for (i in 1 until r.size) {
            val pitch = (r[i] - r[i - 1]).toDouble()
            assertTrue(abs(pitch - 130.9) <= 0.02 * 130.9, "row pitch $i: $pitch, the reference 130.9 +- 2 %")
        }
        assertEquals(bar, m.space)
    }

    @Test fun aHeightTheUserSetKeepsItsKeysAndGetsTheSameSpace() {
        val heightKey = ProfileKeys.heightKey(landscape = false, folded = false)
        val shown = measure(barLeftOut = false) { it.putFloat(heightKey, 1.0f) }
        val leftOut = measure(barLeftOut = true) { it.putFloat(heightKey, 1.0f) }
        assertEquals(622, leftOut.keyboard.mOccupiedHeight, "the user's 100 %")
        sameKeys(shown.keyboard, leftOut.keyboard, "the user's height")
        assertEquals(0, shown.space)
        assertEquals(bar, leftOut.space)
    }

    @Test fun aSpaceUnderTheKeysTheUserSetKeepsItsKeysAndGetsTheBarOnTop() {
        val paddingKey = Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX + "_false_false"
        val default = measure(barLeftOut = true)
        val shown = measure(barLeftOut = false) { it.putFloat(paddingKey, 3.0f) }
        val leftOut = measure(barLeftOut = true) { it.putFloat(paddingKey, 3.0f) }
        assertTrue(keysBottom(leftOut.keyboard) < keysBottom(default.keyboard),
            "positive control: the user's 300 % lifts the keys inside the keyboard: ${keysBottom(leftOut.keyboard)} against ${keysBottom(default.keyboard)} of ${default.keyboard.mOccupiedHeight}, rows ${rows(leftOut.keyboard)} against ${rows(default.keyboard)}")
        assertEquals(default.keyboard.mOccupiedHeight, leftOut.keyboard.mOccupiedHeight, "inside the same keyboard height")
        sameKeys(shown.keyboard, leftOut.keyboard, "the user's space")
        assertEquals(bar, leftOut.space, "the bar's space comes on top of the user's")
    }

    @Test fun aFloatingKeyboardGetsNoSpace() {
        ImeSwitcher.requested = true
        ImeSwitcher.hiddenBarHeight = bar
        assertEquals(bar, ImeSwitcher.spaceBelowKeys(floating = false), "positive control")
        assertEquals(0, ImeSwitcher.spaceBelowKeys(floating = true))
    }

    // the reference phone of the project (1080 x 1920 px, 3 px per dp, Android 12): the system's bar stays, the keyboard is the one of 2.0.8 (rows
    // 177 px apart in the accessibility tree of release 2.0.8 on that phone)
    @Config(qualifiers = "w360dp-h640dp-port-xxhdpi")
    @Test fun onThePhoneWithTheSystemsBarTheKeyboardIsTheOneOf208() {
        val m = measure(barLeftOut = false)
        val r = rows(m.keyboard)
        assertEquals(4, r.size, "$r")
        for (i in 1 until r.size) {
            val pitch = (r[i] - r[i - 1]).toDouble()
            assertTrue(abs(pitch - 177.0) <= 0.02 * 177.0, "row pitch $i: $pitch")
        }
        assertEquals(0, m.space)
        assertEquals(733, m.keyboard.mOccupiedHeight, "keyboard view of release 2.0.8 on that phone: 733 px")
    }
}
