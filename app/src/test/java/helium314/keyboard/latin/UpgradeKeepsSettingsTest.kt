// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.SharedPreferences
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.common.Constants.Separators
import helium314.keyboard.latin.common.encodeBase36
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.defaultClipboardToolbarPref
import helium314.keyboard.latin.utils.defaultPinnedToolbarPref
import helium314.keyboard.latin.utils.defaultToolbarPref
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.screens.colorPrefsAndResIds
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An update of the app keeps the settings the user made. The migrations in AppUpgrade are for data that the keyboards
 * before Taen wrote (version codes 1000 to 4201, the last one is the version Taen was made from); data written by a Taen
 * version (version codes 5 to 8 for 1.x, 9 and up for 2.x, always one application id) is never changed by them.
 *
 * Every preference that one of the migrations reads or writes is set to a value that migration would change, and the
 * expected result of an update from a Taen version is the same value. The control: the same kind of values with a
 * version code of the earlier keyboards are changed, so the test does reach the migrations. Let the Taen codes into the
 * window of the migrations and the Taen tests fail; narrow the window and the control tests fail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class, ShadowFacilitator2::class])
class UpgradeKeepsSettingsTest {
    private val taenCodes = (5..8) + (9..22) // 1.0.0 to 1.1.0, then 2.0.0 to the version under test

    private fun withIme(block: (LatinIME) -> Unit) {
        Privacy.forgetCachedState()
        ShadowInputMethodService.reset()
        val ime = Robolectric.setupService(LatinIME::class.java)
        try {
            Settings.init(ime)
            block(ime)
        } finally {
            // the enabled and selected languages the test stored are static state shared with the other tests of the JVM
            ime.prefs().edit().clear().commit()
            SubtypeSettings.reloadEnabledSubtypes(ime)
            Privacy.unlock(ime)
            Privacy.forgetCachedState()
            ShadowInputMethodService.reset()
        }
    }

    private fun gapKey(index: Int) = createPrefKeyForBooleanSettings(Settings.PREF_KEY_GAP_SCALE_PREFIX, index, 2)
    private val gapValues = mapOf(gapKey(0) to 2.11f, gapKey(1) to 1.31f, gapKey(2) to 2.11f, gapKey(3) to 1.31f)

    /** The same entries with every state turned around: a value the user could have, with all keys present. */
    private fun flipped(pref: String) = pref.split(Separators.ENTRY).joinToString(Separators.ENTRY) {
        it.substringBefore(Separators.KV) + Separators.KV + (it.substringAfter(Separators.KV) != "true")
    }

    /** A value for every preference that a migration of AppUpgrade reads or writes, each one a value the migration would change. */
    private fun legacyPrefs(): Map<String, Any> {
        val m = LinkedHashMap<String, Any>()
        // 1000: old subtype names
        m["enabled_input_styles"] = "en_US:qwerty;bg:bds"
        m["selected_input_style"] = "bg:bds"
        // 2000
        m[Settings.PREF_LANGUAGE_SWITCH_KEY] = "internal"
        m[Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY] = false
        // 2100
        m["show_more_colors"] = 2
        m[Settings.PREF_THEME_DAY_NIGHT] = true
        // 2201, 2305, 2306, 2310: custom, enabled and selected subtypes
        m[Settings.PREF_ADDITIONAL_SUBTYPES] = "bg:custom.abc."
        m[Settings.PREF_ENABLED_SUBTYPES] = "bg§KeyboardLayoutSet=MAIN:bulgarian" // a value in the format of today: the keyboard drops any other when it is stored
        m[Settings.PREF_SELECTED_SUBTYPE] = "bn:bengali,x"
        // 2301: colors of the day and the night theme
        for (prefix in listOf("theme_color_", "theme_dark_color_")) {
            colorPrefsAndResIds.forEachIndexed { i, (name, _) ->
                m[prefix + name] = 0x10000 + i
                m[prefix + name + "_auto"] = false
            }
            m[prefix + "show_more_colors"] = 2
            m[prefix + "all_colors"] = "KEYS,123;BACKGROUND,5"
        }
        m[Settings.PREF_THEME_COLORS] = "user"
        m[Settings.PREF_THEME_COLORS_NIGHT] = "user_night"
        // 2302
        m["toolbar_custom_key_codes"] = "CLIPBOARD,65"
        m["toolbar_custom_longpress_codes"] = "UNDO,66"
        // 2305, 2307, 2308: order of the popup keys and their hints, secondary languages
        m[Settings.PREF_POPUP_KEYS_ORDER] = "popup_keys_layout,popup_keys_language"
        m[Settings.PREF_POPUP_KEYS_HINT_ORDER] = "popup_keys_language;popup_keys_layout"
        m[Settings.PREF_POPUP_KEYS_ORDER + "_en"] = "popup_keys_language,popup_keys_layout"
        m[Settings.PREF_POPUP_KEYS_HINT_ORDER + "_en"] = "popup_keys_layout;popup_keys_language"
        m["secondary_locales_en"] = "bg;fr"
        // 2309, 3901: auto correction
        m["auto_correction_confidence"] = "1"
        m["auto_correct_threshold"] = 0.05f
        // 3001: a retention time that the migration replaces (the app limits such a value to the shortest time where it uses it)
        m[Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME] = 0
        // 3002
        m[Settings.PREF_USER_ALL_COLORS_PREFIX + "mine"] = "KEY_PREVIEW,1;KEYS,2"
        // 3101: padding, spacer, one-handed and height settings of the first generation
        for (name in listOf("side_padding_scale", "side_padding_scale_landscape", "bottom_padding_scale", "bottom_padding_scale_landscape",
            "split_spacer_scale", "split_spacer_scale_landscape", "one_handed_mode_scale_p_true", "one_handed_mode_scale_p_false", "keyboard_height_scale"))
            m[name] = 0.37f
        m["one_handed_mode_enabled_p_true"] = true
        m["one_handed_mode_enabled_p_false"] = true
        m["one_handed_mode_gravity_p_true"] = 1
        m["one_handed_mode_gravity_p_false"] = 1
        // 3201
        m[Settings.PREF_BIGRAM_PREDICTIONS] = true
        m[Settings.PREF_SUGGEST_PUNCTUATION] = true
        // 3901: second generation of the size settings, swipe actions, key gap
        for (prefix in listOf(Settings.PREF_SPLIT_SPACER_SCALE_PREFIX, Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX,
            Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, Settings.PREF_BOTTOM_ROW_SCALE_PREFIX))
            for (i in 0..1) m[createPrefKeyForBooleanSettings(prefix, i, 1)] = 0.41f
        for (prefix in listOf(Settings.PREF_SIDE_PADDING_SCALE_PREFIX, Settings.PREF_ONE_HANDED_SCALE_PREFIX))
            for (i in 0..3) m[createPrefKeyForBooleanSettings(prefix, i, 2)] = 0.43f
        for (i in 0..3) {
            m[createPrefKeyForBooleanSettings(Settings.PREF_ONE_HANDED_MODE_PREFIX, i, 2)] = true
            m[createPrefKeyForBooleanSettings(Settings.PREF_ONE_HANDED_GRAVITY_PREFIX, i, 2)] = 1
        }
        m[Settings.PREF_SPACE_HORIZONTAL_SWIPE] = "move_cursor"
        m[Settings.PREF_SPACE_VERTICAL_SWIPE] = "move_cursor"
        m.putAll(gapValues)
        // 4005
        m["emoji_recent_keys"] = "[{\"String\":\"a\"},{\"Integer\":128512}]"
        m[Settings.PREF_RECENT_EMOJIS] = "[\"c\"]"
        return m
    }

    private fun write(prefs: SharedPreferences, values: Map<String, Any>, versionCode: Int) {
        val e = prefs.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is Int -> e.putInt(key, value)
                is Float -> e.putFloat(key, value)
                is Boolean -> e.putBoolean(key, value)
                is String -> e.putString(key, value)
                else -> error("type of $key")
            }
        }
        e.putInt(Settings.PREF_VERSION_CODE, versionCode).commit()
    }

    /** Stores [values] as the settings of version [code], starts the update and returns all settings but the version code. */
    private fun upgradeFrom(ime: LatinIME, code: Int, values: Map<String, Any>): Map<String, Any?> {
        val prefs = ime.prefs()
        write(prefs, values, code)
        checkVersionUpgrade(ime)
        assertEquals(BuildConfig.VERSION_CODE, prefs.getInt(Settings.PREF_VERSION_CODE, -1), "the update from $code did run")
        return prefs.all.filterKeys { it != Settings.PREF_VERSION_CODE }
    }

    private fun layoutFile(ime: LatinIME) = File(File(DeviceProtectedUtils.getFilesDir(ime), "layouts"), "custom.numpad.")

    @Test fun versionCodesOfTaenAreOutsideTheWindowOfTheEarlierKeyboards() {
        // the first release of the earlier keyboards has code 1000: a Taen code that reaches it would run their migrations on Taen data
        assertTrue(BuildConfig.VERSION_CODE < 1000, "versionCode ${BuildConfig.VERSION_CODE}")
        assertTrue(taenCodes.all { it < 1000 })
    }

    // the reported case

    @Test fun updateFromVersion20KeepsTheKeyGap() {
        withIme { ime ->
            assertEquals(gapValues, upgradeFrom(ime, 20, gapValues))
        }
    }

    // every Taen version, every preference of every migration

    @Test fun anUpdateFromAnyTaenVersionChangesNoSetting() {
        withIme { ime ->
            val before = legacyPrefs()
            for (code in taenCodes) {
                val file = layoutFile(ime)
                file.parentFile!!.mkdirs()
                file.writeText("layout $code") // a custom layout in the place of the old versions: migration 2303 would move it
                val after = upgradeFrom(ime, code, before)
                assertEquals<Map<String, Any?>>(before, after, "settings after the update from $code")
                assertEquals("layout $code", file.takeIf { it.exists() }?.readText(), "custom layout after the update from $code")
                file.delete()
            }
        }
    }

    @Test fun anUpdateFromAnyTaenVersionKeepsTheKeyGapWhenTheOldNarrowGapSettingIsOffToo() {
        withIme { ime ->
            for (code in taenCodes) {
                val after = upgradeFrom(ime, code, gapValues + ("narrow_key_gaps" to false))
                assertEquals(gapValues + ("narrow_key_gaps" to false), after, "from $code")
            }
        }
    }

    @Test fun anUpdateFromAnyTaenVersionKeepsTheToolbarsAndStillAddsAKeyThatIsNew() {
        withIme { ime ->
            val toolbars = mapOf(
                Settings.PREF_TOOLBAR_KEYS to flipped(defaultToolbarPref),
                Settings.PREF_PINNED_TOOLBAR_KEYS to flipped(defaultPinnedToolbarPref),
                Settings.PREF_CLIPBOARD_TOOLBAR_KEYS to flipped(defaultClipboardToolbarPref),
            )
            // a toolbar of an older version that does not have the last key yet: the update adds it as the default says (not part of the legacy migrations)
            val lastEntry = defaultToolbarPref.split(Separators.ENTRY).last()
            val shorter = flipped(defaultToolbarPref).split(Separators.ENTRY).dropLast(1).joinToString(Separators.ENTRY)
            for (code in taenCodes.filter { it != BuildConfig.VERSION_CODE }) { // an install of the same version starts no update
                assertEquals(toolbars, upgradeFrom(ime, code, toolbars), "toolbars unchanged from $code")
                val added = upgradeFrom(ime, code, toolbars + (Settings.PREF_TOOLBAR_KEYS to shorter))
                assertEquals(shorter + Separators.ENTRY + lastEntry, added[Settings.PREF_TOOLBAR_KEYS], "new key added from $code")
            }
        }
    }

    // the control: data of the earlier keyboards still goes through the migrations as before

    @Test fun versionCodeOfTheKeyboardTaenWasMadeFromRunsNoMigration() {
        withIme { ime ->
            val before = legacyPrefs()
            // 4201 is above the newest migration (4005): nothing changes, so a change in the next tests comes from the migrations
            assertEquals<Map<String, Any?>>(before, upgradeFrom(ime, 4201, before))
        }
    }

    @Test fun update3901FromTheEarlierKeyboardsSetsTheKeyGapAndRenamesTheOldKeys() {
        withIme { ime ->
            val prefs = mapOf("emoji_recent_keys" to "[{\"String\":\"a\"}]", "auto_correct_threshold" to 0.05f) + gapValues
            val after = upgradeFrom(ime, 3901, prefs)
            assertEquals(listOf(1.75f, 1.1f, 1.75f, 1.1f), (0..3).map { after[gapKey(it)] }) // the migration's defaults replace the 2.11 and 1.31
            assertNull(after["auto_correct_threshold"]) // 0.05 lies in 0 to 0.1: moved and converted to 0.65
            assertEquals(0.65f, after[Settings.PREF_AUTO_CORRECT_CONFIDENCE])
            assertNull(after["emoji_recent_keys"]) // moved by 4005
        }
    }

    @Test fun update3200FromTheEarlierKeyboardsMovesTheSizeKeysAndDerivesPunctuation() {
        withIme { ime ->
            val old = createPrefKeyForBooleanSettings(Settings.PREF_SPLIT_SPACER_SCALE_PREFIX, 1, 1)
            val moved = createPrefKeyForBooleanSettings(Settings.PREF_SPLIT_SPACER_SCALE_PREFIX, 1, 2)
            val prefs = mapOf(old to 0.41f, Settings.PREF_BIGRAM_PREDICTIONS to true, Settings.PREF_SUGGEST_PUNCTUATION to true,
                Settings.PREF_SPACE_HORIZONTAL_SWIPE to "move_cursor")
            val after = upgradeFrom(ime, 3200, prefs)
            assertNull(after[old])
            assertEquals(0.41f, after[moved])
            assertEquals(false, after[Settings.PREF_SUGGEST_PUNCTUATION]) // 3201: the opposite of next word prediction
            assertEquals("MOVE_CURSOR", after[Settings.PREF_SPACE_HORIZONTAL_SWIPE]) // 3901
        }
    }

    @Test fun update3001FromTheEarlierKeyboardsReplacesAnUnlimitedRetentionAndMovesOldPaddingKeys() {
        withIme { ime ->
            val after = upgradeFrom(ime, 3001, mapOf(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME to 0, "bottom_padding_scale" to 0.37f))
            assertEquals(121, after[Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME])
            assertNull(after["bottom_padding_scale"]) // 3101 renames it, 3901 moves it once more
            assertEquals(0.37f, after[createPrefKeyForBooleanSettings(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 0, 2)])
        }
    }

    @Test fun update2303FromTheEarlierKeyboardsMovesACustomLayoutFile() {
        withIme { ime ->
            val file = layoutFile(ime)
            file.parentFile!!.mkdirs()
            file.writeText("numpad")
            val after = upgradeFrom(ime, 2303, emptyMap())
            assertFalse(file.exists())
            assertEquals("custom.${encodeBase36("numpad")}.", after[Settings.PREF_LAYOUT_PREFIX + "NUMPAD"])
        }
    }
}
