// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.isGone
import androidx.core.view.isVisible
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.compat.isDeviceLocked
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.privacy.ClipboardCapture
import helium314.keyboard.latin.privacy.PasteChip
import helium314.keyboard.latin.privacy.PrivacyPolicy
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.FieldText
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey

class ClipboardHistoryManager(
        private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var clipboardSuggestionView: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val expiryRunnable = Runnable {
        dao()?.clearOldClips()
        scheduleExpiry()
    }

    /** The encrypted history. Null while the device or the screen is locked (then nothing is stored); it is opened again on later calls. */
    private fun dao(): ClipboardDao? = ClipboardDao.getInstance(latinIME)

    /** When this service started (ClipboardCapture: a clip that was on the clipboard before is never stored). */
    private val startedAt = System.currentTimeMillis()

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        dao()
        // F1: the clip on the clipboard at service start is not read. The field it was copied in is unknown (a password field copy is not
        // flagged sensitive), so only copies seen while the keyboard runs (onPrimaryClipChanged, with the field known) are stored.
        scheduleExpiry()
    }

    // A window with no text field starts an input (onStartInput with an empty editor of the new app) but no input view, so the settings,
    // and with them the PrivacyPolicy decision, still belong to the previous field (measured on the reference phone, Android 12). The decision of
    // the window that has the focus is kept here until settings are loaded for a field (new InputAttributes). A rebuild by a preference
    // write reuses the previous field's InputAttributes object, so it does not end the window's decision.
    private var startDecision: PrivacyPolicy.Decision? = null
    private var attributesAtStart: InputAttributes? = null

    fun onStartInput(editorInfo: EditorInfo?) {
        attributesAtStart = latinIME.mSettings.current.mInputAttributes
        startDecision = if (editorInfo == null) null else SettingsValues.decidePrivacy(
            latinIME, latinIME.prefs(), InputAttributes(editorInfo, false, latinIME.packageName), isDeviceLocked(latinIME))
        // a copy that waits has to be allowed by every field in use until its time is up: one that is not (a password, no-learning or incognito field, or no
        // field at all, which is unknown) takes the copy for good, whatever field follows
        if (startDecision?.storeClipboard != true) pendingCopies.forEach { it.seenPrivateField = true }
    }

    /** What may be remembered for a copy made now: the window that started the last input, unless settings were loaded for a field since. */
    private fun privacyDecision(): PrivacyPolicy.Decision {
        val current = latinIME.mSettings.current
        return startDecision?.takeIf { current.mInputAttributes === attributesAtStart } ?: current.mPrivacy
    }

    fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(this)
        handler.removeCallbacks(expiryRunnable)
        handler.removeCallbacks(pasteChipExpiry)
        dropPendingCopies() // a copy that was still waiting is never stored after the service ended
    }

    // entries leave the history when they reach the retention time, even if nothing is copied or shown meanwhile
    private fun scheduleExpiry() {
        handler.removeCallbacks(expiryRunnable)
        val expiresAt = dao()?.nextExpiry() ?: return
        val delay = (expiresAt - System.currentTimeMillis()).coerceIn(1_000L, MAX_EXPIRY_CHECK_DELAY_MILLIS)
        handler.postDelayed(expiryRunnable, delay)
    }

    override fun onPrimaryClipChanged() {
        // Make sure we read clipboard content only if history settings is set
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) {
            fetchPrimaryClip()
            dontShowCurrentSuggestion = false
        }
        armPasteChip()
    }

    /**
     * A copy that the field of the moment allows to keep, held in memory until the field has had [SETTLE_MILLIS] to settle (see [fetchPrimaryClip]):
     * the text, when it was made and whether it was flagged. Never held for a copy that is not allowed when it arrives.
     */
    private class PendingCopy(val text: String, val timestamp: Long, val sensitiveFlag: Boolean?) {
        lateinit var settle: Runnable

        /** A field that does not allow a copy (or an unknown one) was started since the copy: the copy is never stored, even if a plain field follows. */
        var seenPrivateField = false
    }

    private val pendingCopies = ArrayList<PendingCopy>()

    /** How many copies wait for their field to settle (tests: none is kept longer than [SETTLE_MILLIS], and none after the service ends or the screen goes off). */
    internal fun pendingCopyCount() = pendingCopies.size

    /** Drops every waiting copy without storing it (the service ends, the screen goes off). */
    private fun dropPendingCopies() {
        pendingCopies.forEach { handler.removeCallbacks(it.settle) }
        pendingCopies.clear()
    }

    /** Stores the waiting copies now, each by the same rule as when its time was up (the history is about to be shown). */
    private fun settlePendingCopies() {
        for (copy in pendingCopies.toList()) {
            handler.removeCallbacks(copy.settle)
            copy.settle.run()
        }
    }

    private val pasteChip = PasteChip({ SystemClock.elapsedRealtime() })
    private val pasteChipExpiry = Runnable {
        pasteChip.clear()
        latinIME.refreshPasteChip()
    }

    /**
     * A copy offers the Paste chip (PasteChip decides). Only the description of the clip is looked at (is it text); its content is not read here,
     * and it is read when the chip is tapped, by the paste. The history setting does not matter: the chip stores nothing.
     */
    private fun armPasteChip() {
        val hasText = clipboardManager.primaryClipDescription?.hasMimeType("text/*") == true
        pasteChip.onCopy(latinIME.mSettings.current.mSuggestPaste, privacyDecision(), hasText, clipboardManager.primaryClipDescription?.timestamp ?: 0L)
        handler.removeCallbacks(pasteChipExpiry)
        if (pasteChip.remainingMillis() > 0) handler.postDelayed(pasteChipExpiry, pasteChip.remainingMillis())
        latinIME.refreshPasteChip()
    }

    /** The current field shows the chip (called by the strip each time it lays out its keys). */
    fun pasteChipVisible(): Boolean {
        val current = latinIME.mSettings.current
        return pasteChip.visible(current.mSuggestPaste, current.mPrivacy)
    }

    fun onPasteChipUsed() {
        pasteChip.onUsed()
        handler.removeCallbacks(pasteChipExpiry)
    }

    /** The screen went off: no chip is offered across the lock, and the one on the strip goes at once. */
    fun onScreenOff() {
        dropPendingCopies() // the lock closes the store: a copy that was waiting is not kept
        pasteChip.clear()
        handler.removeCallbacks(pasteChipExpiry)
        latinIME.refreshPasteChip()
    }

    // Only text is stored. Whether a copy may be stored is decided by ClipboardCapture (sensitive flag, password field, locked device).
    //
    // The system reports a copy to the keyboard without telling which field it was made in, and an app can copy while its field takes the focus: the
    // report may come before the keyboard has started its input in that field (observed on the reference phone: a copy made at once when a password field
    // opens was stored, one made 300 ms later was not). So the field of the moment is not enough: a copy is stored only when the field allows it when the
    // copy arrives, in every field that starts until SETTLE_MILLIS have passed, and when that time is up, or earlier when the history is about to be shown
    // (fail closed: a copy made just before the user moves into a password, no-learning or incognito field is not kept, also when the user moves on to a
    // plain field before the time is up).
    private fun fetchPrimaryClip() {
        val clipData = clipboardManager.primaryClip ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description ?: return
        if (!description.hasMimeType("text/*")) return
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        val content = clipItem.coerceToText(latinIME)
        val sensitiveFlag = ClipboardManagerCompat.getClipSensitivity(description)
        // not allowed now: nothing can allow it later, so nothing is held
        if (!shouldStore(content, timeStamp, sensitiveFlag, fieldAllows = privacyDecision().storeClipboard)) return
        val copy = PendingCopy(content.toString(), timeStamp, sensitiveFlag)
        copy.settle = Runnable {
            pendingCopies.remove(copy)
            if (!copy.seenPrivateField && shouldStore(copy.text, copy.timestamp, copy.sensitiveFlag, fieldAllows = privacyDecision().storeClipboard)) {
                dao()?.addClip(copy.timestamp, copy.text)
                scheduleExpiry()
            }
        }
        pendingCopies.add(copy)
        handler.postDelayed(copy.settle, SETTLE_MILLIS)
    }

    private fun shouldStore(content: CharSequence?, timeStamp: Long, sensitiveFlag: Boolean?, fieldAllows: Boolean) = ClipboardCapture.shouldStore(
        historyEnabled = latinIME.mSettings.current.mClipboardHistoryEnabled,
        storeAvailable = dao() != null,
        sensitiveFlag = sensitiveFlag,
        incognito = !fieldAllows, // PrivacyPolicy: password field, no-learning flag, force-incognito, listed app, locked device
        text = content,
        clipMadeAt = timeStamp,
        serviceStartedAt = startedAt,
    )

    fun getPrimaryClipIfText(): String? {
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        return if (clipData.description?.hasMimeType("text/*") == true)
            clipItem.coerceToText(latinIME).toString().takeIf { it.isNotEmpty() }
        else null
    }

    fun toggleClipPinned(id: Long) {
        dao()?.togglePinned(id)
    }

    fun clearHistory() {
        dao()?.clear() // every entry, pinned ones too
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
        removeClipboardSuggestion()
    }

    fun canRemove(index: Int) = dao()?.isPinned(index) == false

    fun removeEntry(index: Int) {
        if (canRemove(index))
            dao()?.deleteClipAt(index)
    }

    fun sortHistoryEntries() {
        dao()?.sort()
    }

    // We do not want to update history while user is visualizing it, so we check retention only
    // when history is about to be shown
    fun prepareClipboardHistory() {
        settlePendingCopies() // a copy of the last moments is in the list that opens
        dao()?.clearOldClips()
        scheduleExpiry()
    }

    fun getHistorySize() = dao()?.count() ?: 0

    fun getHistoryEntry(position: Int) = dao()?.getAt(position)

    fun getHistoryEntryContent(id: Long) = dao()?.get(id)

    fun setHistoryChangeListener(listener: ClipboardDao.Listener?) {
        dao()?.listener = listener
    }

    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        // maybe no need to create a new view
        // but a cache has to consider a few possible changes, so better don't implement without need
        clipboardSuggestionView = null

        // get the content, or return null
        if (!latinIME.mSettings.current.mSuggestClipboardContent) return null
        if (dontShowCurrentSuggestion) return null
        if (parent == null) return null
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        // password fields get no clipboard suggestion at all (PrivacyPolicy, SettingsValues.mSuggestClipboardContent); a clip flagged sensitive (a copy made
        // in a password field, or by another app that marks it) is offered in no field, not even as stars
        if (ClipboardManagerCompat.getClipSensitivity(clipData.description) == true) return null
        val hasText = clipData.description?.hasMimeType("text/*") == true
        val hasImage = clipData.description?.hasMimeType("image/*") == true && clipItem.uri != null
        if (!hasText && !hasImage) return null
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        if (System.currentTimeMillis() - timeStamp > RECENT_TIME_MILLIS) return null
        val content = clipItem.coerceToText(latinIME)

        // create the view
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight) // scale the icon to the text
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        // a number, phone or date field is offered, and pastes, what it accepts of the text (the same filter as the paste key)
        val pasteText = if (hasText) FieldText.forField(content, inputType, FieldText.decimalSeparator(editorInfo?.hintLocales)) else ""
        if (hasText) {
            if (pasteText.isEmpty()) return null
            val shortenedContent = pasteText.take(200) // for display only
            KeyboardTypeface.applyToTextView(textView)
            textView.text = shortenedContent
        }
        val onClickListener = View.OnClickListener {
            dontShowCurrentSuggestion = true
            if (hasText) latinIME.onTextInput(pasteText)
            else latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
        }
        textView.setOnClickListener(onClickListener)

        if (hasImage) {
            if (FieldText.isNumericField(inputType)) return null
            val imageView = binding.clipboardSuggestionImage
            imageView.isVisible = true
            try {
                imageView.setImageURI(clipItem.uri)
            } catch (e: Exception) {
                Log.w(TAG, "error setting clipboard image") // happens with SecurityException: Permission Denial
                return null
            }
            imageView.setOnClickListener(onClickListener)
        }

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        closeButton.layoutParams.width = textView.lineHeight // scale the icon to the text
        closeButton.layoutParams.height = textView.lineHeight
        closeButton.setOnClickListener { removeClipboardSuggestion() }

        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)

        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    private fun removeClipboardSuggestion() {
        dontShowCurrentSuggestion = true
        val csv = clipboardSuggestionView ?: return
        if (csv.parent != null && !csv.isGone) {
            // clipboard view is shown ->
            latinIME.setNeutralSuggestionStrip()
            latinIME.mHandler.postResumeSuggestions(false)
        }
        csv.isGone = true
    }

    companion object {
        private val TAG = "ClipboardHistoryManager"

        // avoid showing the current suggestion because it has been dismissed or pasted
        private var dontShowCurrentSuggestion: Boolean = false

        const val RECENT_TIME_MILLIS = 3 * 60 * 1000L // 3 minutes (for clipboard suggestions)

        /** How long a copy waits for the keyboard to start its input in the field it was made in (the start was measured 0.3 to 0.6 s after the field opened). */
        const val SETTLE_MILLIS = 1500L
        private const val MAX_EXPIRY_CHECK_DELAY_MILLIS = 60 * 1000L
    }
}
