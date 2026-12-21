// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.privacy.Privacy
import helium314.keyboard.latin.profiles.ProfileKeys
import helium314.keyboard.latin.settings.KeyboardScaleLimits
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.settings.findIndexOfDefaultSetting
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
 * A finger that lands on a drawn key has to get that key. Fingers land low: the gap under a key belongs to that key, down to the next row.
 * The gap at the side of a key is split in the middle. The drawn rectangle is the one KeyboardView paints (drawX, y, drawWidth, height); the key is the one
 * KeyDetector returns for a touch. The expectations come from that contract, not from what the layout code returned.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w448dp-h997dp-port-360dpi", shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class,
    ShadowInputMethodService::class, ShadowKeyboardSwitcher::class, ShadowFacilitator2::class])
class KeyHitTest {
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

    private fun build(ime: LatinIME, locale: Locale, element: KeyboardElement, store: (SharedPreferences.Editor) -> Unit): Keyboard {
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
        return set.getKeyboard(element)
    }

    private class Drawn(val key: Key) {
        val left = key.drawX
        val right = key.drawX + key.drawWidth
        val top = key.y
        val bottom = key.y + key.height
        val centerX = (left + right) / 2
        val centerY = (top + bottom) / 2
        val name = "${key.label ?: key.code}[$left,$top ${right - left}x${bottom - top}]"
    }

    private fun detector(kb: Keyboard) = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }

    /** What was checked in one keyboard, so that a test can tell that its loops did not run empty. */
    private class Counts(var keys: Int = 0, var rowPairs: Int = 0, var columnPairs: Int = 0, var sweepPoints: Int = 0, var columns: Int = 0, var changes: Int = 0, var expectedChanges: Int = 0)

    /** The key of the next row that is under the centre line of [a]; null when that row has no key there (the gap is then not a key gap). */
    private fun below(a: Drawn, all: List<Drawn>) = all.filter { it.top > a.bottom && it.left <= a.centerX && a.centerX < it.right }
        .minByOrNull { it.top }?.takeIf { it.top - a.bottom < a.key.height }

    /** The next key to the right of [a] in its row; null when there is none or the space between them is not a key gap (a spacer of a split keyboard). */
    private fun rightOf(a: Drawn, all: List<Drawn>, spacers: List<Key>) = all.filter { it.left >= a.right && it.top < a.bottom && a.top < it.bottom }
        .minByOrNull { it.left }?.takeIf { next -> spacers.none { it.x < next.left && it.x + it.width > a.right && it.y < a.bottom && a.top < it.y + it.height } }

    /**
     * Every problem with the way [kb] answers touches: a touch on a drawn key (its centre, 1 px inside each edge, 25 % from each edge) gets that key,
     * the gap below a key answers with that key down to the first pixel row of the next one, and the gap at the side is split in the middle.
     */
    private fun problems(kb: Keyboard, counts: Counts): List<String> {
        val detector = detector(kb)
        val keys = kb.sortedKeys.filter { !it.isSpacer }.map { Drawn(it) }
        val spacers = kb.sortedKeys.filter { it.isSpacer }
        val out = ArrayList<String>()
        fun expect(k: Drawn, x: Int, y: Int, what: String) {
            val got = detector.detectHitKey(x, y)
            if (got != k.key) out.add("${k.name}: $what at $x,$y gave ${got?.let { "${it.label ?: it.code}[${it.x},${it.y}]" }}")
        }
        for (k in keys) {
            counts.keys++
            val w = k.right - k.left
            val h = k.bottom - k.top
            expect(k, k.centerX, k.centerY, "centre")
            expect(k, k.left + 1, k.centerY, "1 px inside the left edge")
            expect(k, k.right - 1, k.centerY, "1 px inside the right edge")
            expect(k, k.centerX, k.top + 1, "1 px inside the top edge")
            expect(k, k.centerX, k.bottom - 1, "1 px inside the bottom edge")
            expect(k, k.left + w / 4, k.top + h / 4, "25 % from the top left")
            expect(k, k.right - w / 4, k.bottom - h / 4, "25 % from the bottom right")
        }
        // the outer edge of the first and of the last row did not move: touches in the empty area above and below the keys still get the edge keys
        val firstTop = keys.minOf { it.top }
        val lastTop = keys.maxOf { it.top }
        for (k in keys) {
            if (k.top == firstTop && k.key.hitBox.top != kb.mTopPadding) out.add("${k.name}: the first row's touch area starts at ${k.key.hitBox.top}, not at the top padding ${kb.mTopPadding}")
            val rowsEnd = kb.mTopPadding + kb.mBaseHeight
            if (k.top == lastTop && Math.abs(k.key.hitBox.bottom - rowsEnd) > 1) out.add("${k.name}: the last row's touch area ends at ${k.key.hitBox.bottom}, not at the end of the rows $rowsEnd")
        }
        for (a in keys) {
            val b = below(a, keys)
            if (b != null) {
                val gap = b.top - a.bottom
                if (gap >= 4) {
                    counts.columnPairs++
                    expect(a, a.centerX, a.bottom + gap / 4, "a quarter of the gap below it, above ${b.name}")
                    expect(a, a.centerX, b.top - 1, "the last pixel row of the gap, above ${b.name}")
                    expect(b, a.centerX, b.top, "the top pixel row, below ${a.name}")
                }
            }
            val r = rightOf(a, keys, spacers)
            if (r != null) {
                val gap = r.left - a.right
                if (gap >= 4) {
                    counts.rowPairs++
                    expect(a, a.right + gap / 4, a.centerY, "a quarter of the gap before ${r.name}, after it")
                    expect(r, r.left - gap / 4, r.centerY, "a quarter of the gap after ${a.name}, before it")
                }
            }
        }
        sweep(kb, keys, counts, out)
        return out
    }

    /**
     * Every integer y from the top of the first row to the bottom of the last row, on the centre line of every drawn key: exactly one key (by the hit boxes)
     * answers it, KeyDetector returns that key, and it is the drawn key at that y or, in a gap between two rows, the upper key.
     */
    private fun sweep(kb: Keyboard, keys: List<Drawn>, counts: Counts, out: MutableList<String>) {
        val detector = detector(kb)
        val firstTop = keys.minOf { it.top }
        val lastBottom = keys.maxOf { it.bottom }
        for (x in keys.map { it.centerX }.distinct()) {
            val column = keys.filter { it.left <= x && x < it.right }.sortedBy { it.top }
            var previous: Key? = null
            for (y in firstTop until lastBottom) {
                val inside = column.firstOrNull { it.top <= y && y < it.bottom }
                val above = column.lastOrNull { it.bottom <= y }
                val below = column.firstOrNull { it.top > y }
                val expected = inside?.key ?: above?.takeIf { below != null && below.top - above.bottom < above.key.height }?.key
                val owners = kb.sortedKeys.filter { !it.isSpacer && it.hitBox.contains(x, y) } // a spacer never answers a touch (KeyDetector skips it)
                val got = detector.detectHitKey(x, y)
                counts.sweepPoints++
                if (expected != null && owners.size != 1) out.add("x $x y $y: ${owners.size} hit boxes contain it: ${owners.map { "${it.label ?: it.code}[${it.x},${it.y}]" }}")
                if (expected != null && got != owners.singleOrNull()) out.add("x $x y $y: KeyDetector gave ${got?.let { "${it.label ?: it.code}[${it.x},${it.y}]" }}, the hit boxes ${owners.size}")
                if (expected != null && got != expected) out.add("x $x y $y: expected ${expected.label ?: expected.code}[${expected.x},${expected.y}], got ${got?.let { "${it.label ?: it.code}[${it.x},${it.y}]" }}")
                if (expected != null && previous != null && got != previous) counts.changes++
                if (expected != null) previous = got
            }
            counts.columns++
            counts.expectedChanges += column.size - 1
        }
    }

    private fun key2(prefix: String) = createPrefKeyForBooleanSettings(prefix, findIndexOfDefaultSetting(false, false), 2)
    private fun key3(prefix: String, split: Boolean = false) = createPrefKeyForBooleanSettings(prefix, findIndexOfDefaultSetting(false, split, false), 3)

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
        "key gap 1.75" to slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 1.75f),
        "key gap max" to slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, KeyboardScaleLimits.KEY_GAP.endInclusive),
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
        "number row, height max, bottom row 2, bottom padding 5, gap 2.5" to { e ->
            e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 1.5f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 2f)(e)
            slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, 5f)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
        "height 0.8" to slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.8f),
        "height 0.95, number row" to { e -> e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true); slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.95f)(e) },
        "height 1.2, gap 1.3" to { e -> slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 1.2f)(e); slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 1.3f)(e) },
        "height 1.37, number row, bottom row 2" to { e ->
            e.putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 1.37f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 2f)(e)
        },
        "height min, bottom row 0.5, gap 2.5" to { e ->
            slider(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0.3f)(e)
            slider(Settings.PREF_BOTTOM_ROW_SCALE_PREFIX, 0.5f)(e)
            slider(Settings.PREF_KEY_GAP_SCALE_PREFIX, 2.5f)(e)
        },
    )

    private val elements = listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED, KeyboardElement.NUMPAD, KeyboardElement.PHONE)

    @Test fun aTouchJustAboveTheNextRowStillGetsTheKeyAbove() = withIme { ime ->
        for (locale in listOf(Locale.ENGLISH, Locale("bg"))) {
            val kb = build(ime, locale, KeyboardElement.ALPHABET) { }
            val detector = detector(kb)
            val keys = kb.sortedKeys.filter { !it.isSpacer }.map { Drawn(it) }
            var checked = 0
            for (a in keys) {
                val b = below(a, keys) ?: continue
                assertEquals(a.key, detector.detectHitKey(a.centerX, b.top - 1), "${locale.language}: ${a.name} above ${b.name}")
                checked++
            }
            assertTrue(checked >= 15, "${locale.language}: checked $checked keys with a key below")
        }
    }

    /**
     * Narrow keys with a tall gap under them: the low part of the gap is farther from the drawn key than the nearest keys reach. It still answers
     * with the key above; a point in no key's touch area (a large space under the keys) answers with no key.
     */
    @Test fun theLowPartOfATallGapStillGetsTheKeyAbove() = withIme { ime ->
        val narrow = scenarios.first { it.first == "split, spacer 2, side 3, gap 2.5" }.second
        fun keyboard(store: (SharedPreferences.Editor) -> Unit) = build(ime, Locale.ENGLISH, KeyboardElement.ALPHABET, store)
        val kb = keyboard(narrow)
        val detector = detector(kb)
        val keys = kb.sortedKeys.filter { !it.isSpacer }.map { Drawn(it) }
        val a = keys.first { it.key.code == 'a'.code }
        val b = below(a, keys)!!
        assertTrue(b.top - a.bottom > a.key.width * 6 / 5, "the gap ${b.top - a.bottom} is no taller than the reach of the nearest keys")
        assertEquals(a.key, detector.detectHitKey(a.centerX, b.top - 1))
        assertEquals(a.key, detector.detectHitKey(a.right + 1, b.top - 1)) // the key's half of the side gap goes with it
        // the indent before the first key of a row is both a spacer and that key's touch area: the key answers, never the spacer
        val indent = a.key.hitBox.left + 1
        assertTrue(kb.sortedKeys.any { it.isSpacer && it.hitBox.contains(indent, b.top - 1) }, "no spacer at $indent")
        assertEquals(a.key, detector.detectHitKey(indent, b.top - 1))

        val padded = keyboard { e -> narrow(e); slider(Settings.PREF_BOTTOM_PADDING_SCALE_PREFIX, KeyboardScaleLimits.BOTTOM_PADDING.endInclusive)(e) }
        val low = padded.sortedKeys.filter { !it.isSpacer }.map { Drawn(it) }.first { it.key.code == Constants.CODE_SPACE }
        val far = low.bottom + padded.mVerticalGap + 40
        assertTrue(far < padded.mOccupiedHeight && padded.sortedKeys.none { it.hitBox.contains(low.centerX, far) }, "$far of ${padded.mOccupiedHeight}")
        assertEquals(low.key, detector(padded).detectHitKey(low.centerX, low.bottom - 1))
        assertEquals(null, detector(padded).detectHitKey(low.centerX, far))
    }

    @Test fun theGapUnderAKeyBelongsToThatKey() = withIme { ime ->
        val counts = Counts()
        assertEquals(emptyList(), problems(build(ime, Locale.ENGLISH, KeyboardElement.ALPHABET) { }, counts))
        assertTrue(counts.keys >= 30 && counts.columnPairs >= 15 && counts.rowPairs >= 20, "checked ${counts.keys} keys, ${counts.columnPairs} below and ${counts.rowPairs} next to each other")
        assertTrue(counts.columns >= 10 && counts.sweepPoints >= 1500, "swept ${counts.sweepPoints} points in ${counts.columns} columns")
        assertEquals(counts.expectedChanges, counts.changes)
    }

    /** Pixel rows of the gap between two rows that answered no key (w448dp-h997dp-port-360dpi: rows at 16, 185, 353 and 522, keys 143 high). */
    @Test fun noPixelRowBetweenTwoRowsOfKeysAnswersNoKey() = withIme { ime ->
        val checked = HashSet<Int>()
        for (element in listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS)) {
            val kb = build(ime, Locale.ENGLISH, element) { }
            val detector = detector(kb)
            val keys = kb.sortedKeys.filter { !it.isSpacer }.map { Drawn(it) }
            for (a in keys) {
                val b = below(a, keys) ?: continue
                for (y in listOf(172, 509)) if (y > a.bottom && y < b.top) {
                    checked.add(y)
                    val got = detector.detectHitKey(a.centerX, y)
                    assertEquals(a.key, got, "$element: ${a.name} above ${b.name}: y $y at x ${a.centerX} gave ${got?.let { "${it.label ?: it.code}[${it.x},${it.y}]" }}")
                }
            }
        }
        assertEquals(setOf(172, 509), checked) // positive control: both of these rows were reached
    }

    @Test fun aTouchOnADrawnKeyGetsItAndEveryGapHasOneOwnerAtEverySizeSetting() = withIme { ime ->
        for (locale in listOf(Locale.ENGLISH, Locale("bg"))) for ((name, store) in scenarios) for (element in elements) {
            val counts = Counts()
            val kb = build(ime, locale, element, store)
            assertEquals(emptyList(), problems(kb, counts), "${locale.language} $name $element in ${kb.mOccupiedWidth}x${kb.mOccupiedHeight}")
            // positive control: the keyboard had keys and neighbours to check, so "no problems" is not an empty loop
            assertTrue(counts.keys >= 10 && counts.columnPairs >= 3 && counts.rowPairs >= 3, "${locale.language} $name $element: checked ${counts.keys} keys, ${counts.columnPairs} below and ${counts.rowPairs} next to each other")
            assertTrue(counts.columns >= 3 && counts.sweepPoints >= 100, "${locale.language} $name $element: swept ${counts.sweepPoints} points in ${counts.columns} columns")
            assertEquals(counts.expectedChanges, counts.changes, "${locale.language} $name $element: the key changed ${counts.changes} times, once between each two keys of a column")
        }
    }
}
