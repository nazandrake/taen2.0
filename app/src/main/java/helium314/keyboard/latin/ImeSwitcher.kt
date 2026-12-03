// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

/**
 * Whether the system asked the keyboard to show its own IME switcher (Android 16 and later, InputMethodService.onCustomImeSwitcherButtonRequestedVisible).
 * While it is requested the language key is on the keyboard even when the setting or the number of languages would hide it: it is the switcher
 * (a tap cycles Taen's languages, or goes to the next keyboard when Taen has one language; a long press opens the system picker).
 *
 * Taen leaves the system's keyboard bar (hide keyboard, switch keyboard) under the keys, as the phone's own keyboard does; the system asks for this
 * switcher only where it leaves out its bar by itself.
 */
object ImeSwitcher {
    @Volatile
    var requested = false

    enum class Tap { NEXT_LANGUAGE, NEXT_KEYBOARD, NOTHING }

    /** What a tap on the language key does while it is the system's switcher. */
    fun tap(otherLanguages: Boolean, somethingToSwitchTo: Boolean): Tap = when {
        otherLanguages -> Tap.NEXT_LANGUAGE
        somethingToSwitchTo -> Tap.NEXT_KEYBOARD
        else -> Tap.NOTHING
    }
}
