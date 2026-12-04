// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.settings

import helium314.keyboard.latin.profiles.ProfileKeys

/**
 * The only owner of how far the keyboard size settings may stretch the keys.
 * The sliders use these ranges, Settings applies them to every stored, imported or older value when it reads a scale,
 * and the layout and drawing code use the fit functions so that no combination of settings makes keys or their text overlap.
 */
object KeyboardScaleLimits {
    val SPLIT_SPACER = 0.5f..2f
    val KEY_GAP = 0.5f..2.5f
    val HEIGHT = ProfileKeys.HEIGHT_MIN..ProfileKeys.HEIGHT_MAX
    val BOTTOM_ROW = 0.5f..2f
    val BOTTOM_PADDING = 0f..5f
    val SIDE_PADDING = 0f..3f
    val FONT = 0.5f..1.5f
    val HINT_FONT = 0.5f..1.5f
    val EMOJI_FONT = 0.5f..1.5f
    /** The one-handed mode's extra shrink of the keyboard width (the resize handle moves within it); the width is 1 - (1 - 0.86) * scale of the screen. */
    val ONE_HANDED = 0.5f..2.5f

    /** The most of a key's width or height (its pitch, the key plus the gap) a gap may take, so that a key is at least 1.5 times its gap. */
    const val MAX_GAP_SHARE = 0.4f
    /** The most rows a keyboard has (four rows and the number row); the vertical gap limit assumes this many. */
    const val MAX_ROWS = 5
    /** The fewest rows; with these the bottom row scale takes the most from the other rows. */
    const val MIN_ROWS = 4
    /** The most of the key's height a letter or label text may use. */
    const val LETTER_MAX_OF_HEIGHT = 0.6f
    /** The most of the key's width a single letter may use (a W is about 0.95 times the text size wide). */
    const val LETTER_MAX_OF_WIDTH = 1.0f
    /** The most of the key's height a hint may use; with [LETTER_MAX_OF_HEIGHT] a hint and a centered letter never share a line. */
    const val HINT_MAX_OF_HEIGHT = 0.3f
    /** The space between the bottom of a hint's letters and the top of the key's letter, of the key's height, so that they do not touch. */
    const val HINT_CLEARANCE_OF_HEIGHT = 0.03f

    /** A stored value outside [range] is moved to the nearest end, a value that is not a number is replaced by [default]. */
    @JvmStatic
    fun limit(value: Float, range: ClosedFloatingPointRange<Float>, default: Float): Float =
        if (value.isNaN()) default else value.coerceIn(range)

    @JvmStatic fun limitSplitSpacer(value: Float, default: Float) = limit(value, SPLIT_SPACER, default)
    @JvmStatic fun limitKeyGap(value: Float, default: Float) = limit(value, KEY_GAP, default)
    @JvmStatic fun limitHeight(value: Float, default: Float) = limit(value, HEIGHT, default)
    @JvmStatic fun limitBottomRow(value: Float, default: Float) = limit(value, BOTTOM_ROW, default)
    @JvmStatic fun limitBottomPadding(value: Float, default: Float) = limit(value, BOTTOM_PADDING, default)
    @JvmStatic fun limitSidePadding(value: Float, default: Float) = limit(value, SIDE_PADDING, default)
    @JvmStatic fun limitFont(value: Float, default: Float) = limit(value, FONT, default)
    @JvmStatic fun limitHintFont(value: Float, default: Float) = limit(value, HINT_FONT, default)
    @JvmStatic fun limitEmojiFont(value: Float, default: Float) = limit(value, EMOJI_FONT, default)
    @JvmStatic fun limitOneHanded(value: Float, default: Float) = limit(value, ONE_HANDED, default)

    /** The widest gap (pixels) next to a key that is [pitch] pixels wide including the gap. */
    @JvmStatic
    fun maxGap(pitch: Float): Float = pitch * MAX_GAP_SHARE

    /**
     * The largest vertical gap (pixels) for a keyboard whose height minus top and bottom padding is [heightWithoutPadding].
     * The rows share that height plus one gap. The thinnest row is the bottom row with a scale below 1, or the other rows with a scale above 1
     * (they get (rows - scale) / (rows - 1) of an average row); its pitch is that share of (height + gap) / MAX_ROWS and the gap may be
     * MAX_GAP_SHARE of it: gap <= MAX_GAP_SHARE * share * (height + gap) / MAX_ROWS.
     */
    @JvmStatic
    fun maxVerticalGap(heightWithoutPadding: Int, bottomRowScale: Float): Int {
        val thinnest = minOf(bottomRowScale, (MIN_ROWS - bottomRowScale) / (MIN_ROWS - 1)).coerceAtLeast(0f)
        val share = MAX_GAP_SHARE * thinnest
        return (share * heightWithoutPadding / (MAX_ROWS - share)).toInt().coerceAtLeast(0)
    }

    /** The text size of a key label, at most [LETTER_MAX_OF_HEIGHT] of the key's height. A single letter also has to fit the key's width. */
    @JvmStatic
    fun fitLabelSize(textSize: Float, keyWidth: Int, keyHeight: Int, singleLetter: Boolean): Float {
        val byHeight = minOf(textSize, LETTER_MAX_OF_HEIGHT * keyHeight)
        return if (singleLetter) minOf(byHeight, LETTER_MAX_OF_WIDTH * keyWidth) else byHeight
    }

    /** The text size of a hint, at most [HINT_MAX_OF_HEIGHT] of the key's height. */
    @JvmStatic
    fun fitHintSize(textSize: Float, keyHeight: Int): Float = minOf(textSize, HINT_MAX_OF_HEIGHT * keyHeight)

    /**
     * The text size of a hint in the top corner of a key with a centered label, small enough that the bottom of the hint's letters is
     * [HINT_CLEARANCE_OF_HEIGHT] of the key's height above the top of the label's letters. [hintBottomPerSize] is how far below the top of the
     * key the hint's letters end, per pixel of the hint's text size (the font's ascent plus the theme's vertical adjustment, measured by the
     * caller), [labelTop] the top of the label's letters in pixels from the top of the key. A hint taller than the key's height share is already
     * cut by [fitHintSize].
     */
    @JvmStatic
    fun fitHintAboveLabel(textSize: Float, hintBottomPerSize: Float, labelTop: Float, keyHeight: Int): Float =
        if (hintBottomPerSize <= 0f) textSize
        else minOf(textSize, (labelTop - HINT_CLEARANCE_OF_HEIGHT * keyHeight).coerceAtLeast(0f) / hintBottomPerSize)
}
