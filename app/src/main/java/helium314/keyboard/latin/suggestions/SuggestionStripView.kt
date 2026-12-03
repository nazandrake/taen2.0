/*
 * Copyright (C) 2011 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */
package helium314.keyboard.latin.suggestions

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLongClickListener
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.R
import helium314.keyboard.latin.SuggestedWords
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.FieldText
import helium314.keyboard.latin.utils.ToolbarHold
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.ToolbarKeyBubble
import helium314.keyboard.latin.voice.VoiceSession
import helium314.keyboard.latin.utils.ToolbarMode
import helium314.keyboard.latin.utils.addPinnedKey
import helium314.keyboard.latin.utils.createToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.getCodeForToolbarKey
import helium314.keyboard.latin.utils.getEnabledToolbarKeys
import helium314.keyboard.latin.utils.getPinnedToolbarKeys
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.removeFirst
import helium314.keyboard.latin.utils.removePinnedKey
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import androidx.core.view.isGone
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("InflateParams")
class SuggestionStripView(context: Context, attrs: AttributeSet?, defStyle: Int) :
    RelativeLayout(context, attrs, defStyle), View.OnClickListener, OnLongClickListener, OnSharedPreferenceChangeListener {

    /** Construct a [SuggestionStripView] for showing suggestions to be picked by the user. */
    constructor(context: Context, attrs: AttributeSet?) : this(context, attrs, R.attr.suggestionStripViewStyle)

    interface Listener {
        fun pickSuggestionManually(word: SuggestedWordInfo?)
        fun onCodeInput(primaryCode: Int, x: Int, y: Int, isKeyRepeat: Boolean)
        fun removeSuggestion(word: String?)
        fun removeExternalSuggestions()
        fun onSwipeDownOnToolbar()
        /** The voice key was held down long enough (start = true), or released after that (start = false): record while held. */
        fun onVoiceHold(start: Boolean)
        /** The Paste chip is to be shown in the current field (a fresh copy, not used, not expired; PasteChip decides). */
        fun pasteChipVisible(): Boolean
        /** The Paste chip was tapped (after its paste): it is gone. */
        fun onPasteChipUsed()
    }

    private val moreSuggestionsContainer: View
    private val wordViews = ArrayList<TextView>()
    private val debugInfoViews = ArrayList<TextView>()
    private val dividerViews = ArrayList<View>()

    init {
        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.suggestions_strip, this)
        moreSuggestionsContainer = inflater.inflate(R.layout.more_suggestions, null)

        val colors = Settings.getValues().mColors
        colors.setBackground(this, ColorType.STRIP_BACKGROUND)
        repeat(SuggestedWords.MAX_SUGGESTIONS) {
            val word = TextView(context, null, R.attr.suggestionWordStyle)
            word.contentDescription = resources.getString(R.string.spoken_empty_suggestion)
            word.setOnClickListener(this)
            word.setOnLongClickListener(this)
            colors.setBackground(word, ColorType.STRIP_BACKGROUND)
            wordViews.add(word)
            val divider = inflater.inflate(R.layout.suggestion_divider, null)
            dividerViews.add(divider)
            val info = TextView(context, null, R.attr.suggestionWordStyle)
            info.setTextColor(colors.get(ColorType.KEY_TEXT))
            info.setTextSize(TypedValue.COMPLEX_UNIT_DIP, DEBUG_INFO_TEXT_SIZE_IN_DIP)
            debugInfoViews.add(info)
        }

        DEBUG_SUGGESTIONS = context.prefs().getBoolean(DebugSettings.PREF_SHOW_SUGGESTION_INFOS, Defaults.PREF_SHOW_SUGGESTION_INFOS)
    }

    // toolbar views, drawables and setup
    private val toolbar: ViewGroup = findViewById(R.id.toolbar)
    private val toolbarContainer: View = findViewById(R.id.toolbar_container)
    private val pinnedKeys: ViewGroup = findViewById(R.id.pinned_keys)
    private val suggestionsStrip: ViewGroup = findViewById(R.id.suggestions_strip)
    private val toolbarExpandKey = findViewById<ImageButton>(R.id.suggestions_strip_toolbar_key)
    private val incognitoIcon = KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.INCOGNITO.name, context)
    private val toolbarArrowIcon = KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_TOOLBAR_KEY, context)
    private val defaultToolbarBackground: Drawable = toolbarExpandKey.background
    private val enabledToolKeyBackground = GradientDrawable()
    private var direction = 1 // 1 if LTR, -1 if RTL

    private val toolbarKeyLayoutParams = LinearLayout.LayoutParams(
        resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_edge_key_width),
        LinearLayout.LayoutParams.MATCH_PARENT
    )

    /** The keys added to the pinned row while the field is a number, phone or date field (see [updateFieldKeys]). */
    private val fieldKeys = ArrayList<View>()
    /** The pinned keys hidden while the field is a password field (see [updateFieldKeys]). */
    private val hiddenByPolicy = ArrayList<View>()
    /** The always-open toolbar of the "toolbar keys" mode was closed for a password field and is opened again in the next field ([applyToolbarPolicy]). */
    private var toolbarClosedByPolicy = false
    /** The Paste chip: the first view of the pinned row while [Listener.pasteChipVisible] says so (see [updateFieldKeys]). */
    private var pasteChipView: TextView? = null
    /** The label over a pressed toolbar key (names and long press actions). */
    private val keyBubble = ToolbarKeyBubble()

    init {
        val colors = Settings.getValues().mColors

        // expand key
        // weird way of setting size (default is config_suggestions_strip_edge_key_width)
        // but better not change it or people will complain
        val toolbarHeight = min(toolbarExpandKey.layoutParams.height, resources.getDimension(R.dimen.config_suggestions_strip_height).toInt())
        toolbarExpandKey.layoutParams.height = toolbarHeight
        toolbarExpandKey.layoutParams.width = toolbarHeight // we want it square
        colors.setBackground(toolbarExpandKey, ColorType.STRIP_BACKGROUND) // necessary because background is re-used for defaultToolbarBackground
        colors.setColor(toolbarExpandKey, ColorType.TOOL_BAR_EXPAND_KEY)
        colors.setColor(toolbarExpandKey.background, ColorType.TOOL_BAR_EXPAND_KEY_BACKGROUND)

        // background indicator for pinned keys
        val color = colors.get(ColorType.TOOL_BAR_KEY_ENABLED_BACKGROUND) or -0x1000000 // ignore alpha (in Java this is more readable 0xFF000000)
        enabledToolKeyBackground.colors = intArrayOf(color, Color.TRANSPARENT)
        enabledToolKeyBackground.gradientType = GradientDrawable.RADIAL_GRADIENT
        enabledToolKeyBackground.gradientRadius = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) / 2.1f

        val mToolbarMode = if (isGone) ToolbarMode.HIDDEN else Settings.getValues().mToolbarMode
        if (mToolbarMode == ToolbarMode.TOOLBAR_KEYS) {
            setToolbarVisibility(true)
        }

        // toolbar keys setup (no need to hide them any more when locked, because then suggestion strip is gone anyway
        for (key in getEnabledToolbarKeys(context.prefs())) {
            val button = createToolbarKey(context, key)
            button.layoutParams = toolbarKeyLayoutParams
            setupKey(button, colors)
            toolbar.addView(button)
        }
        for (pinnedKey in getPinnedToolbarKeys(context.prefs())) {
            val button = createToolbarKey(context, pinnedKey)
            button.layoutParams = toolbarKeyLayoutParams
            setupKey(button, colors)
            pinnedKeys.addView(button)
            val pinnedKeyInToolbar = toolbar.findViewWithTag<View>(pinnedKey)
            if (pinnedKeyInToolbar != null && Settings.getValues().mQuickPinToolbarKeys)
                pinnedKeyInToolbar.background = enabledToolKeyBackground
        }
        toolbarContainer.doOnNextLayout {
            // set min with of the toolbar so the weight of the toolbar keys actually does something
            toolbar.minimumWidth = toolbarContainer.width
        }

        updateKeys()
    }

    private lateinit var listener: Listener
    private var suggestedWords = SuggestedWords.getEmptyInstance()
    private var startIndexOfMoreSuggestions = 0
    private var isExternalSuggestionVisible = false // Required to disable the more suggestions if other suggestions are visible
    private val layoutHelper = SuggestionStripLayoutHelper(context, attrs, defStyle, wordViews, dividerViews, debugInfoViews)
    private val moreSuggestionsView = moreSuggestionsContainer.findViewById<MoreSuggestionsView>(R.id.more_suggestions_view).apply {
        val slidingListener = object : SimpleOnGestureListener() {
            override fun onScroll(down: MotionEvent?, me: MotionEvent, deltaX: Float, deltaY: Float): Boolean {
                if (down == null) return false
                val dy = me.y - down.y
                val dx = me.x - down.x

                if (Settings.getValues().mToolbarSwipeDownToHide && dy > 50.dpToPx(resources) && abs(dy) > abs(dx)) {
                    listener.onSwipeDownOnToolbar()
                    return true
                }

                return if (!isExternalSuggestionVisible && toolbarContainer.visibility != VISIBLE && deltaY > 0 && dy < (-10).dpToPx(resources)) showMoreSuggestions()
                else false
            }
        }
        gestureDetector = GestureDetector(context, slidingListener)
    }

    // public stuff

    val isShowingMoreSuggestionPanel get() = moreSuggestionsView.isShowingInParent

    /** A connection back to the input method. */
    fun setListener(newListener: Listener, inputView: View) {
        listener = newListener
        moreSuggestionsView.listener = newListener
        moreSuggestionsView.mainKeyboardView = inputView.findViewById(R.id.keyboard_view)
    }

    fun setRtl(isRtlLanguage: Boolean) {
        val newLayoutDirection: Int
        if (!Settings.getValues().mVarToolbarDirection)
            newLayoutDirection = LAYOUT_DIRECTION_LOCALE
        else {
            newLayoutDirection = if (isRtlLanguage) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
            direction = if (isRtlLanguage) -1 else 1
            toolbarExpandKey.scaleX = (if (toolbarContainer.visibility != VISIBLE) 1f else -1f) * direction
        }
        layoutDirection = newLayoutDirection
        suggestionsStrip.layoutDirection = newLayoutDirection
    }

    fun setToolbarVisibility(toolbarVisible: Boolean) {
        pinnedKeys.isVisible = !toolbarVisible
        suggestionsStrip.isVisible = !toolbarVisible
        toolbarContainer.isVisible = toolbarVisible

        if (DEBUG_SUGGESTIONS) {
            for (view in debugInfoViews) {
                view.visibility = suggestionsStrip.visibility
            }
        }

        toolbarExpandKey.scaleX = (if (toolbarVisible) -1f else 1f) * direction
    }

    /**
     * "Auto show toolbar": the toolbar keys fill the strip while it has nothing else to show, as on the phone's own keyboard. The one place that
     * decides it: not when the strip shows words or punctuation, a clipboard suggestion, the Paste chip, or the keys of a number field
     * ([updateFieldKeys]); never in a password field (PrivacyPolicy.Decision.toolbar: the field keeps the strip of 2.0.9). Returns whether the
     * toolbar is shown. Suggestions take its place again ("Auto hide toolbar").
     */
    fun autoShowToolbar(): Boolean {
        val settings = Settings.getValues()
        if (!settings.mAutoShowToolbar || !settings.mPrivacy.toolbar) return false
        if (!suggestedWords.isEmpty || isExternalSuggestionVisible || pasteChipView != null) return false
        if (FieldText.isNumericField(settings.mInputAttributes.mInputType)) return false
        setToolbarVisibility(true)
        return true
    }

    /**
     * The Paste chip came or went: the keys are laid out again. The chip shows in place of toolbar keys that fill the strip (as a clipboard
     * suggestion does, "Auto hide toolbar"); once it is gone they fill the empty strip again ([autoShowToolbar]).
     */
    fun refreshPasteChip() {
        updateFieldKeys()
        if (pasteChipView == null) autoShowToolbar()
        else if (Settings.getValues().mAutoHideToolbar) setToolbarVisibility(false)
    }

    fun setSuggestions(suggestions: SuggestedWords, isRtlLanguage: Boolean) {
        clear()
        setRtl(isRtlLanguage)
        suggestedWords = suggestions
        startIndexOfMoreSuggestions = layoutHelper.layoutAndReturnStartIndexOfMoreSuggestions(
            context, suggestedWords, suggestionsStrip, this
        )
        isExternalSuggestionVisible = false
        updateKeys()
    }

    fun setExternalSuggestionView(view: View?, addCloseButton: Boolean) {
        clear()
        isExternalSuggestionVisible = true

        if (addCloseButton) {
            val wrapper = LinearLayout(context)
            suggestionsStrip.doOnNextLayout {
                wrapper.layoutParams = LinearLayout.LayoutParams(suggestionsStrip.width - 30.dpToPx(resources), LayoutParams.MATCH_PARENT)
            }
            wrapper.addView(view)
            suggestionsStrip.addView(wrapper)

            val closeButton = createToolbarKey(context, ToolbarKey.CLOSE_HISTORY)
            closeButton.layoutParams = toolbarKeyLayoutParams
            setupKey(closeButton, Settings.getValues().mColors)
            closeButton.setOnClickListener {
                listener.removeExternalSuggestions()
            }
            suggestionsStrip.addView(closeButton)
        } else {
            suggestionsStrip.addView(view)
        }

        if (Settings.getValues().mAutoHideToolbar) setToolbarVisibility(false)
    }

    fun setMoreSuggestionsHeight(remainingHeight: Int) {
        layoutHelper.setMoreSuggestionsHeight(remainingHeight)
    }

    fun dismissMoreSuggestionsPanel() {
        moreSuggestionsView.dismissPopupKeysPanel()
    }

    // overrides: necessarily public, but not used from outside

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        setToolbarButtonsActivatedStateOnPrefChange(pinnedKeys, key)
        setToolbarButtonsActivatedStateOnPrefChange(toolbar, key)
        if (key == Settings.PREF_ALWAYS_INCOGNITO_MODE)
            GlobalScope.launch { delay(10); withContext(Dispatchers.Main) { updateKeys() } }
    }

    override fun onVisibilityChanged(view: View, visibility: Int) {
        super.onVisibilityChanged(view, visibility)
        // workaround for a bug with inline suggestions views that just keep showing up otherwise, https://github.com/HeliBorg/HeliBoard/pull/386
        if (view === this)
            suggestionsStrip.visibility = visibility
    }

    override fun onDetachedFromWindow() {
        voicePulse?.cancel() // the recording indicator's animation does not outlive the view
        voicePulse = null
        super.onDetachedFromWindow()
        dismissMoreSuggestionsPanel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Called by the framework when the size is known. Show the important notice if applicable.
        // This may be overridden by showing suggestions later, if applicable.
    }

    override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent): Boolean {
        // Don't populate accessibility event with suggested words and voice key.
        return true
    }

    override fun onInterceptTouchEvent(motionEvent: MotionEvent): Boolean {
        // Detecting sliding up finger to show MoreSuggestionsView.
        return moreSuggestionsView.shouldInterceptTouchEvent(motionEvent)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(motionEvent: MotionEvent): Boolean {
        moreSuggestionsView.touchEvent(motionEvent)
        return true
    }

    override fun onClick(view: View) {
        if (view === pasteChipView) { // the paste key's own code; the chip does not outlive its use
            if (!listener.pasteChipVisible()) { // the rule is asked again: a lock may have come with the strip not laid out since
                updateFieldKeys()
                return
            }
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
            val code = getCodeForToolbarKey(ToolbarKey.PASTE)
            if (code != KeyCode.UNSPECIFIED) listener.onCodeInput(code, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false)
            listener.onPasteChipUsed()
            refreshPasteChip()
            return
        }
        val tag = view.tag
        if (tag is ToolbarKey) {
            onClickToolbarKey(view) { listener.onCodeInput(it, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false) }
            return
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS)
        if (view === toolbarExpandKey) {
            setToolbarVisibility(toolbarContainer.visibility != VISIBLE)
        }

        // tag for word views is set in SuggestionStripLayoutHelper (setupWordViewsTextAndColor, layoutPunctuationSuggestions)
        if (tag is Int) {
            if (tag >= suggestedWords.size()) {
                return
            }
            val wordInfo = suggestedWords.getInfo(tag)
            listener.pickSuggestionManually(wordInfo)
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (view.tag == ToolbarKey.VOICE) { // hold to talk: recording stops when the finger lifts (see setupKey)
            AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
            listener.onVoiceHold(true)
            return true
        }
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view)
            return true
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
        return if (view is TextView && wordViews.contains(view)) {
            onLongClickSuggestion(view)
        } else {
            showMoreSuggestions()
        }
    }

    // actually private stuff

    /** The key the user pinned to the pinned row (the keys of a number field are not the user's pins). */
    private fun userPinnedView(tag: ToolbarKey) =
        (0 until pinnedKeys.childCount).map { pinnedKeys.getChildAt(it) }.firstOrNull { it.tag == tag && it !in fieldKeys }

    /** What a long press on [view] does: the one place that decides it, for the long press itself and for the label over the key (ToolbarKeyBubble). */
    private fun longPressOf(view: View): ToolbarHold {
        val tag = view.tag as? ToolbarKey ?: return ToolbarHold.NONE
        return when {
            tag == ToolbarKey.VOICE -> ToolbarHold.VOICE
            !Settings.getValues().mQuickPinToolbarKeys || view.parent === pinnedKeys -> ToolbarHold.ACTION
            view.parent === toolbar -> if (userPinnedView(tag) == null) ToolbarHold.PIN else ToolbarHold.UNPIN
            else -> ToolbarHold.NONE
        }
    }

    private fun onLongClickToolbarKey(view: View) {
        val tag = view.tag as? ToolbarKey ?: return
        when (val hold = longPressOf(view)) {
            ToolbarHold.ACTION ->
                onLongClickToolbarKey(view) { code, isRepeat -> listener.onCodeInput(code, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, isRepeat) }
            ToolbarHold.PIN, ToolbarHold.UNPIN -> {
                AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
                if (hold == ToolbarHold.PIN) {
                    addKeyToPinnedKeys(tag)
                    toolbar.findViewWithTag<View>(tag).background = enabledToolKeyBackground
                    addPinnedKey(context.prefs(), tag)
                } else {
                    removePinnedKey(context.prefs(), tag)
                    toolbar.findViewWithTag<View>(tag).background = defaultToolbarBackground.constantState?.newDrawable(resources)
                    pinnedKeys.removeView(userPinnedView(tag))
                }
                updateFieldKeys()
            }
            else -> {}
        }
    }

    @SuppressLint("ClickableViewAccessibility") // no need for View#performClick, we only return false mostly anyway
    private fun onLongClickSuggestion(wordView: TextView): Boolean {
        var showIcon = true
        if (wordView.tag is Int) {
            val index = wordView.tag as Int
            val type = suggestedWords.getInfo(index).mSourceDict
            if (type == Dictionary.DICTIONARY_USER_TYPED || type == Dictionary.DICTIONARY_HARDCODED)
                showIcon = false
        }
        if (showIcon) {
            val icon = KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_BIN, context)!!
            Settings.getValues().mColors.setColor(icon, ColorType.REMOVE_SUGGESTION_ICON)
            val w = icon.intrinsicWidth
            val h = icon.intrinsicHeight
            wordView.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
            wordView.ellipsize = TextUtils.TruncateAt.END
            val downOk = AtomicBoolean(false)
            wordView.setOnTouchListener { _, motionEvent ->
                if (motionEvent.action == MotionEvent.ACTION_UP && downOk.get()) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        removeSuggestion(wordView)
                        wordView.cancelLongPress()
                        wordView.isPressed = false
                        return@setOnTouchListener true
                    }
                } else if (motionEvent.action == MotionEvent.ACTION_DOWN) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        downOk.set(true)
                    }
                }
                false
            }
        }
        if (DebugFlags.DEBUG_ENABLED && (isShowingMoreSuggestionPanel || !showMoreSuggestions())) {
            showSourceDict(wordView)
            return true
        }
        return showMoreSuggestions()
    }

    private fun showMoreSuggestions(): Boolean {
        if (suggestedWords.size() <= startIndexOfMoreSuggestions) {
            return false
        }
        if (!moreSuggestionsView.show(
                suggestedWords, startIndexOfMoreSuggestions, moreSuggestionsContainer, layoutHelper, this
        ))
            return false
        for (i in 0..<startIndexOfMoreSuggestions) {
            wordViews[i].isPressed = false
        }
        return true
    }

    private fun showSourceDict(wordView: TextView) {
        val word = wordView.text.toString()
        val index = wordView.tag as? Int ?: return
        if (index >= suggestedWords.size()) return
        val info = suggestedWords.getInfo(index)
        if (info.word != word) return

        val text = info.mSourceDict.mDictType + ":" + info.mSourceDict.mLocale
        if (isShowingMoreSuggestionPanel) {
            moreSuggestionsView.dismissPopupKeysPanel()
        }
        KeyboardSwitcher.getInstance().showToast(text, true)
    }

    private fun removeSuggestion(wordView: TextView) {
        val word = wordView.text.toString()
        listener.removeSuggestion(word)
        moreSuggestionsView.dismissPopupKeysPanel()
        // show suggestions, but without the removed word
        val suggestedWordInfos = ArrayList<SuggestedWordInfo>()
        for (i in 0..<suggestedWords.size()) {
            val info = suggestedWords.getInfo(i)
            if (info.word != word) suggestedWordInfos.add(info)
        }
        suggestedWords.mRawSuggestions?.removeFirst { it.word == word }

        val newSuggestedWords = SuggestedWords(
            suggestedWordInfos, suggestedWords.mRawSuggestions, suggestedWords.typedWordInfo, suggestedWords.mTypedWordValid,
            suggestedWords.mWillAutoCorrect, suggestedWords.mIsObsoleteSuggestions, suggestedWords.mInputStyle, suggestedWords.mSequenceNumber
        )
        setSuggestions(newSuggestedWords, direction != 1)
        suggestionsStrip.isVisible = true

        autoShowToolbar() // no suggestion left: the toolbar keys take the strip
    }

    private fun clear() {
        suggestionsStrip.removeAllViews()
        if (DEBUG_SUGGESTIONS) removeAllDebugInfoViews()
        if (!toolbarContainer.isVisible)
            suggestionsStrip.isVisible = true
        dismissMoreSuggestionsPanel()
        for (word in wordViews) {
            word.setOnTouchListener(null)
        }
    }

    private fun removeAllDebugInfoViews() {
        for (debugInfoView in debugInfoViews) {
            val parent = debugInfoView.parent
            if (parent is ViewGroup) {
                parent.removeView(debugInfoView)
            }
        }
    }

    private var voicePulse: ValueAnimator? = null

    /**
     * Recording indicator: while the microphone is open the voice key (toolbar and pinned) and the toolbar arrow are red and pulse;
     * while the text is being worked out they are amber and still; otherwise they have their normal colour.
     */
    fun setVoiceState(state: VoiceSession.State) {
        voicePulse?.cancel()
        voicePulse = null
        val views = listOfNotNull(toolbar.findViewWithTag<ImageButton>(ToolbarKey.VOICE), pinnedKeys.findViewWithTag(ToolbarKey.VOICE), toolbarExpandKey)
        val colors = Settings.getValues().mColors
        for (v in views) {
            v.alpha = 1f
            when (state) {
                VoiceSession.State.IDLE -> {
                    colors.setColor(v, ColorType.TOOL_BAR_KEY)
                    v.contentDescription = if (v === toolbarExpandKey) null else resources.getString(R.string.voice_key_description)
                }
                VoiceSession.State.RECORDING -> {
                    v.setColorFilter(RECORDING_RED)
                    v.contentDescription = resources.getString(R.string.voice_recording)
                }
                VoiceSession.State.TRANSCRIBING -> {
                    v.setColorFilter(WORKING_AMBER)
                    v.contentDescription = resources.getString(R.string.voice_working)
                }
            }
        }
        if (state == VoiceSession.State.RECORDING && views.isNotEmpty()) {
            voicePulse = ValueAnimator.ofFloat(1f, 0.35f).apply {
                duration = 600
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { a -> views.forEach { it.alpha = a.animatedValue as Float } }
                start()
            }
        }
    }

    /**
     * A number, phone or date field has no suggestions, so its strip carries paste, select all and clear all: one tap, no need to open the toolbar.
     * A password field (a number password too) gets no strip: none of these keys and none of the keys the user pinned (PrivacyPolicy decides, the
     * pinned keys come back in the next field), unless "Clipboard keys in password fields" is on: then a number password field gets these keys and
     * every password field the pinned keys. A key the user pinned already is not added again. Other fields get their own pinned keys back.
     * The keys are worked out from the field type at every call, whatever happened to the pinned row since (a key pinned or unpinned by a long
     * press, the row rebuilt).
     */
    fun updateFieldKeys() {
        fieldKeys.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        fieldKeys.clear()
        hiddenByPolicy.forEach { it.isVisible = true }
        hiddenByPolicy.clear()
        (pasteChipView?.parent as? ViewGroup)?.removeView(pasteChipView)
        pasteChipView = null
        updateVoiceKey() // the voice key has its own setting
        val settings = Settings.getValues()
        applyToolbarPolicy(settings)
        if (!settings.mPrivacy.suggestionStrip) {
            for (i in 0 until pinnedKeys.childCount) {
                val view = pinnedKeys.getChildAt(i)
                if (!view.isVisible) continue
                view.isVisible = false
                hiddenByPolicy.add(view)
            }
            addPasteChip(settings.mColors) // the chip is no clipboard key: it shows no text (PasteChip owns the rule), so a password field has it too
            return
        }
        // the Vim Esc key: one visible key on the strip (and in the toolbar) while Vim mode is on and allowed in this field
        if (settings.mVimMode && settings.mPrivacy.vimMode) {
            for (group in listOf(pinnedKeys, toolbar)) {
                if (group.findViewWithTag<View>(ToolbarKey.VIM) != null) continue
                val button = createToolbarKey(context, ToolbarKey.VIM)
                button.layoutParams = toolbarKeyLayoutParams
                setupKey(button, settings.mColors)
                group.addView(button, 0)
                fieldKeys.add(button)
            }
        }
        addPasteChip(settings.mColors)
        if (!FieldText.isNumericField(settings.mInputAttributes.mInputType)) return
        for (key in listOf(ToolbarKey.PASTE, ToolbarKey.SELECT_ALL, ToolbarKey.CLEAR_ALL)) {
            if (pinnedKeys.findViewWithTag<View>(key) != null) continue
            val button = createToolbarKey(context, key)
            button.layoutParams = toolbarKeyLayoutParams
            setupKey(button, Settings.getValues().mColors)
            pinnedKeys.addView(button)
            fieldKeys.add(button)
        }
    }

    /**
     * The toolbar and its expand key follow PrivacyPolicy.Decision.toolbar at every field start: in a password field the toolbar is closed (also
     * one left open by the field before, or the always-open toolbar of the "toolbar keys" mode, which comes back in the next field) and the expand
     * key (there the incognito sign) opens nothing, so the Clipboard key never reaches the strip of a password field.
     */
    private fun applyToolbarPolicy(settings: SettingsValues) {
        val allowed = settings.mPrivacy.toolbar
        toolbarExpandKey.setOnClickListener(if (allowed && settings.mToolbarMode == ToolbarMode.EXPANDABLE) this else null)
        if (!allowed) {
            if (!toolbarContainer.isVisible) return
            setToolbarVisibility(false)
            toolbarClosedByPolicy = settings.mToolbarMode == ToolbarMode.TOOLBAR_KEYS
        } else if (toolbarClosedByPolicy) {
            toolbarClosedByPolicy = false
            setToolbarVisibility(true)
        }
    }

    /**
     * The Paste chip: an icon and the label of the paste key, no text of the clip. First view of the pinned row, next to the word suggestions.
     * Not added while the toolbar replaces the strip (then the paste key is in the toolbar) or before the listener is set.
     */
    private fun addPasteChip(colors: Colors) {
        if (!::listener.isInitialized || !listener.pasteChipVisible()) return
        val label = resources.getString(R.string.paste)
        val chip = TextView(context, null, R.attr.suggestionWordStyle)
        chip.text = label
        chip.contentDescription = label
        chip.gravity = android.view.Gravity.CENTER
        chip.setTextColor(colors.get(ColorType.KEY_TEXT))
        KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.PASTE.name, context)?.let {
            colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON)
            it.setBounds(0, 0, chip.lineHeight, chip.lineHeight)
            chip.setCompoundDrawablesRelative(it, null, null, null)
            chip.compoundDrawablePadding = 4.dpToPx(resources)
        }
        chip.setPaddingRelative(8.dpToPx(resources), 0, 8.dpToPx(resources), 0)
        colors.setBackground(chip, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        chip.setOnClickListener(this)
        chip.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT)
        pinnedKeys.addView(chip, 0)
        pasteChipView = chip
    }

    fun updateVoiceKey() {
        val show = Settings.getValues().mShowsVoiceInputKey
        toolbar.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
        pinnedKeys.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
    }

    private fun updateKeys() {
        updateVoiceKey()
        updateFieldKeys()
        val settingsValues = Settings.getValues()

        val toolbarIsExpandable = settingsValues.mToolbarMode == ToolbarMode.EXPANDABLE
        if (settingsValues.mIncognitoModeEnabled) {
            toolbarExpandKey.setImageDrawable(incognitoIcon)
            toolbarExpandKey.isVisible = true
        } else {
            toolbarExpandKey.setImageDrawable(toolbarArrowIcon)
            toolbarExpandKey.isVisible = toolbarIsExpandable
        }

        pinnedKeys.visibility = suggestionsStrip.visibility
        isExternalSuggestionVisible = false
    }

    private fun addKeyToPinnedKeys(pinnedKey: ToolbarKey) {
        val original = toolbar.findViewWithTag<ImageButton>(pinnedKey) ?: return
        // copy the original key to a new ImageButton
        val copy = ImageButton(context, null, R.attr.suggestionWordStyle)
        copy.tag = pinnedKey
        copy.scaleType = original.scaleType
        copy.scaleX = original.scaleX
        copy.scaleY = original.scaleY
        copy.contentDescription = original.contentDescription
        copy.setImageDrawable(original.drawable)
        copy.layoutParams = original.layoutParams
        copy.isActivated = original.isActivated
        setupKey(copy, Settings.getValues().mColors)
        pinnedKeys.addView(copy)
    }

    private fun setupKey(view: ImageButton, colors: Colors) {
        view.setOnClickListener(this)
        view.setOnLongClickListener(this)
        val key = view.tag as? ToolbarKey
        if (key != null) // never consumes: the click and the long click still work
            keyBubble.attach(view, key, { longPressOf(view) }) { event ->
                if (key == ToolbarKey.VOICE && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) listener.onVoiceHold(false)
            }
        (view.layoutParams as LinearLayout.LayoutParams).weight = 1f
        colors.setColor(view, ColorType.TOOL_BAR_KEY)
        colors.setBackground(view, ColorType.STRIP_BACKGROUND)
    }

    companion object {
        @JvmField
        var DEBUG_SUGGESTIONS = false
        private const val DEBUG_INFO_TEXT_SIZE_IN_DIP = 6.5f
        private const val RECORDING_RED = 0xFFE53935.toInt()
        private const val WORKING_AMBER = 0xFFFFB300.toInt()
        private val TAG = SuggestionStripView::class.java.simpleName
    }
}
