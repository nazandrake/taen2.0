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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The portrait keyboard on the reference phone: a Pixel 8 Pro in its default display mode (1008 x 2244 px, 2.25 px per dp), Android 16. The system
 * draws its keyboard bar (hide keyboard, switch keyboard; 48 dp = 108 px, measured on an emulator with the same display) under the keys, as for the
 * phone's own keyboard. Reference: the phone's own keyboard on that phone (screenshot; toolbar, number row, three letter rows, bottom row): window top
 * at y 1331 (913 px from its top to the bottom of the screen), rows 130.9 px apart, the centre of the bottom row at y 2022 and its keys' bottom edge at
 * y 2062, 731 px under the top. The same keyboard on the emulator (emu-gboard-default.xml, no number row): rows 132.75 px apart.
 * Computed here: keyboard height max(min(205.6 dp, 46 % of the height), 61.8 % of the width) = 622 px, x the height scale; strip 40 dp = 90 px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w448dp-h997dp-port-360dpi", shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class,
    ShadowInputMethodService::class, ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class DefaultKeyboardSizeTest {
    private val screen = 2244
    private val bar = 108

    private class Measured(val strip: Int, val keyboard: Keyboard, val screen: Int, val bar: Int) {
        /** The top of the keyboard view: the keyboard stands on the system's bar at the bottom of the screen. */
        val keyboardTop get() = screen - bar - keyboard.mOccupiedHeight
        /** The top of the window (the top of the strip). */
        val windowTop get() = keyboardTop - strip
        /** The y of each key row (keys of the alphabet, top first). */
        val rows: List<Int> get() = keyboard.sortedKeys.filter { it.width > 0 }.map { it.y }.distinct().sorted()
        /** The centre of the bottom row's keys on the screen. */
        val bottomRowCentre: Double get() = keyboard.sortedKeys.filter { it.y == rows.last() }.let { keys -> keyboardTop + keys.first().y + keys.first().height / 2.0 }
    }

    private fun measure(store: (android.content.SharedPreferences.Editor) -> Unit = {}): Measured {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        try {
            Settings.init(ime)
            val prefs = ime.applicationContext.prefs()
            prefs.edit().clear().commit()
            prefs.edit().also(store).commit()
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
                screen, bar)
        } finally {
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    private fun within(actual: Double, expected: Double, base: Double, what: String) =
        assertTrue(abs(actual - expected) <= 0.02 * base, "$what: $actual, the phone's own keyboard $expected +- 2 % of $base")

    // ---- 2.0.10 pass 1: the system's bar under the keys, the window as high as the phone's own keyboard --------------------------

    @Test fun onAndroid16WithTheSystemsBarTheWindowIsAsHighAsThePhonesOwnKeyboard() {
        val m = measure()
        val window = m.strip + m.keyboard.mOccupiedHeight + bar
        assertTrue(abs(window - 913) <= 0.02 * 913, "window $window px from its top to the bottom of the screen: the phone's own keyboard 913 +- 2 %")
    }

    // ---- pass 2: the rows, the number row, the user's values, one-handed, landscape -------------------------------------------------

    @Test fun theDefaultKeyboardHasItsTopAndBottomRowWhereThePhonesOwnKeyboardHasThem() {
        val m = measure()
        assertEquals(4, m.rows.size, "three letter rows and the bottom row: ${m.rows}")
        within(m.windowTop.toDouble(), 1331.0, 913.0, "top of the window")
        within(m.bottomRowCentre, 2022.0, 731.0, "centre of the bottom row")
    }

    @Test fun withTheNumberRowTheRowsHaveThePitchOfThePhonesOwnKeyboard() {
        val m = measure { it.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        val r = m.rows
        assertEquals(5, r.size, "number row, three letter rows and the bottom row: $r")
        within(m.windowTop.toDouble(), 1331.0, 913.0, "top of the window")
        within(m.bottomRowCentre, 2022.0, 731.0, "centre of the bottom row")
        for (i in 1 until r.size) within((r[i] - r[i - 1]).toDouble(), 132.75, 132.75, "row pitch $i (the same keyboard on the emulator display)")
    }

    @Test fun aHeightAndASpaceUnderTheKeysThatTheUserSetWin() {
        val default = measure()
        assertEquals(715, default.keyboard.mOccupiedHeight, "positive control: the default, 622 px x 115 %")
        val height = measure { it.putFloat(ProfileKeys.heightKey(landscape = false, folded = false), 1.0f) }
        assertEquals(622, height.keyboard.mOccupiedHeight, "the user's 100 %")
        val space = measure { it.putFloat(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX + "_false_false", 1.0f) }
        assertEquals(715, space.keyboard.mOccupiedHeight, "the same keyboard height")
        assertTrue(space.bottomRowCentre > default.bottomRowCentre + 10,
            "the user's 100 % space under the keys (default 150 %): the bottom row is lower, ${space.bottomRowCentre} against ${default.bottomRowCentre}")
    }

    @Test fun oneHandedModeHasTheHeightOfTheFullKeyboard() {
        val full = measure()
        val oneHanded = measure { it.putBoolean(ProfileKeys.oneHandedPortraitKey(), true) }
        assertTrue(oneHanded.keyboard.mOccupiedWidth < full.keyboard.mOccupiedWidth, "positive control: one-handed is narrower")
        assertEquals(full.keyboard.mOccupiedHeight, oneHanded.keyboard.mOccupiedHeight)
        assertEquals(full.rows, oneHanded.rows)
    }

    @Test fun landscapeKeepsItsDefaultsAndAFoldedPortraitGetsThePortraitOnes() {
        val prefs = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().prefs()
        assertEquals(1.0f, Settings.readHeightScale(prefs, true, false), "landscape height")
        assertEquals(0f, Settings.readBottomPaddingScale(prefs, true, false), "landscape space under the keys")
        assertEquals(1.0f, Settings.readHeightScale(prefs, true, true))
        assertEquals(0f, Settings.readBottomPaddingScale(prefs, true, true))
        assertEquals(1.15f, Settings.readHeightScale(prefs, false, false), "positive control: portrait")
        assertEquals(1.15f, Settings.readHeightScale(prefs, false, true), "folded portrait")
        assertEquals(1.5f, Settings.readBottomPaddingScale(prefs, false, true))
    }

    // Android 15 on the same display: the keyboard of 2.0.9 (110 %, 100 %); the system's bar is under the keys there too
    @Config(sdk = [34])
    @Test fun beforeAndroid16ThePixelDisplayKeepsTheKeyboardOf209() {
        val m = measure()
        assertEquals(684, m.keyboard.mOccupiedHeight, "622 px x 110 %")
        assertEquals(882, m.strip + m.keyboard.mOccupiedHeight + bar, "the window of 2.0.9 where the system's bar is shown")
    }

    // ---- Android 15 and earlier: the keyboard of 2.0.9 ----------------------------------------------------------------------------

    // the reference phone of the project (1080 x 1920 px, 3 px per dp, Android 12): the keyboard is the one of 2.0.8 and 2.0.9 (rows 177 px apart in the
    // accessibility tree of release 2.0.8 on that phone)
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-port-xxhdpi")
    @Test fun beforeAndroid16TheKeyboardOfThePhoneIsTheOneOf209() {
        val m = measure()
        val r = m.rows
        assertEquals(4, r.size, "$r")
        for (i in 1 until r.size) {
            val pitch = (r[i] - r[i - 1]).toDouble()
            assertTrue(abs(pitch - 177.0) <= 0.02 * 177.0, "row pitch $i: $pitch")
        }
        assertEquals(733, m.keyboard.mOccupiedHeight, "keyboard view of release 2.0.8 on that phone: 733 px")
    }
}
