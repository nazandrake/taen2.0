// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals

class ImeSwitcherTest {
    @Test fun aTapCyclesLanguagesThenGoesToAnotherKeyboardThenDoesNothing() {
        assertEquals(ImeSwitcher.Tap.NEXT_LANGUAGE, ImeSwitcher.tap(otherLanguages = true, somethingToSwitchTo = true))
        assertEquals(ImeSwitcher.Tap.NEXT_LANGUAGE, ImeSwitcher.tap(otherLanguages = true, somethingToSwitchTo = false))
        assertEquals(ImeSwitcher.Tap.NEXT_KEYBOARD, ImeSwitcher.tap(otherLanguages = false, somethingToSwitchTo = true))
        assertEquals(ImeSwitcher.Tap.NOTHING, ImeSwitcher.tap(otherLanguages = false, somethingToSwitchTo = false))
    }

    @Test fun theSystemBarIsRequestedOnlyWithSomethingToSwitchTo() {
        assertEquals(true, ImeSwitcher.shouldRequest(true))
        assertEquals(false, ImeSwitcher.shouldRequest(false))
    }

    // the space under the keys while the system's bar is left out: the bar's height, nothing while the bar is shown or the keyboard floats, never
    // negative
    @Test fun theSpaceUnderTheKeysIsTheBarsHeightOnlyWhileTheBarIsLeftOut() {
        try {
            ImeSwitcher.hiddenBarHeight = 108
            ImeSwitcher.requested = false
            assertEquals(0, ImeSwitcher.spaceBelowKeys(floating = false), "the system shows its bar")
            ImeSwitcher.requested = true
            assertEquals(108, ImeSwitcher.spaceBelowKeys(floating = false))
            assertEquals(0, ImeSwitcher.spaceBelowKeys(floating = true), "a floating keyboard")
            ImeSwitcher.hiddenBarHeight = -5
            assertEquals(0, ImeSwitcher.spaceBelowKeys(floating = false), "a negative inset counts as none")
        } finally {
            ImeSwitcher.requested = false
            ImeSwitcher.hiddenBarHeight = 0
        }
    }
}
