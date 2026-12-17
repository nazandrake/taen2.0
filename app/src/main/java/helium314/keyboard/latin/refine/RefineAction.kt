// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.refine

import helium314.keyboard.latin.DictionaryFacilitator
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.settings.SettingsValues

/**
 * The Refine key (InputLogic, KeyCode.REFINE): reads the text before the cursor, refines it ([Refine]) and replaces it as one edit.
 * The text exists only in memory for the call: it is not stored, learned, logged or sent anywhere (no word is added to the learned words,
 * so a typo is not remembered), and nothing is read in a password field or while the device is locked.
 */
object RefineAction {
    enum class Result {
        /** The text was replaced. */
        CHANGED,

        /** There was nothing to change. */
        UNCHANGED,

        /** Not done: a password field, a locked device, a selection, no connection to the field or an editor that refused the edit. */
        REFUSED,

        /** The language of the keyboard is not Bulgarian or English: nothing was read or changed. */
        UNSUPPORTED,
    }

    @JvmStatic fun perform(connection: RichInputConnection, facilitator: DictionaryFacilitator, settings: SettingsValues): Result {
        if (settings.mInputAttributes.mIsPasswordField || settings.mIsLocked) return Result.REFUSED
        val lang = settings.mLocale.language
        if (lang !in Refine.LANGUAGES) return Result.UNSUPPORTED // before anything is read from the field
        if (!connection.isConnected || !connection.isCursorPositionKnown || connection.hasSelection()) return Result.REFUSED
        val before = connection.getTextBeforeCursor(Refine.MAX_CHARS + 1, 0) ?: return Result.REFUSED
        val after = connection.getTextAfterCursor(Refine.AFTER_CHARS, 0) ?: ""
        val plan = Refine.plan(before, after, connection.expectedSelectionStart) ?: return Result.UNCHANGED
        val lexicon = FacilitatorLexicon(facilitator, facilitator.userWordsForVoice(settings.mSettingsValuesForSuggestion))
        val refined = Refine.refine(plan.body, lang, plan.startsSentence, plan.atEnd, lexicon)
        if (refined == plan.body) return Result.UNCHANGED
        return if (connection.replaceBeforeCursor(plan.length, refined + plan.fragment)) Result.CHANGED else Result.REFUSED
    }
}
