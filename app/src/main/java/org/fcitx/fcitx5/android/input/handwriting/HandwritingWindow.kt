/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.res.ColorStateList
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.wrapContent

/**
 * Lightweight offline single-character Chinese handwriting panel powered by HanziHandwritingEngine
 * (HanziLookupJS / Make Me a Hanzi). Provides instant stroke recognition, scrollable candidate strip,
 * idle punctuation shortcuts, undo/clear, backspace, space, and return.
 */
class HandwritingWindow : InputWindow.ExtendedInputWindow<HandwritingWindow>(), InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val theme: Theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()

    private val keyBorder by ThemeManager.prefs.keyBorder
    private val keyRipple by ThemeManager.prefs.keyRippleEffect
    private val keyRadius by ThemeManager.prefs.keyRadius

    private lateinit var canvasView: HandwritingCanvasView
    private lateinit var candidateContainer: LinearLayout
    private lateinit var candidateScroll: HorizontalScrollView

    private var preloadJob: Job? = null
    private var recognizeJob: Job? = null
    private var recognizeGen = 0L
    private var onlineJob: Job? = null
    private var onlineConfig: OnlineHandwriting.Config? = null
    private var ink = emptyList<List<PointF>>()
    private var localCandidates = emptyList<String>()
    private var onlineCandidates = emptyList<String>()
    private var inkWidth = 0f
    private var inkHeight = 0f

    private val aiButton by lazy {
        createActionKey(
            context.getString(R.string.handwriting_ai_action),
            accent = false,
            sound = InputFeedbacks.SoundEffect.Standard,
            onClick = ::recognizeOnline
        ).apply { visibility = View.GONE }
    }

    private val idlePunctuations = listOf("，", "。", "？", "！", "、", "：", "；", "“", "”")

    private val undoButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_undo_24, theme).apply {
            contentDescription = context.getString(R.string.handwriting_undo_stroke)
            setOnClickListener {
                InputFeedbacks.hapticFeedback(it)
                InputFeedbacks.soundEffect(InputFeedbacks.SoundEffect.Standard)
                if (::canvasView.isInitialized) canvasView.undoLastStroke()
            }
        }
    }

    private val backToKeyboardButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_keyboard_24, theme).apply {
            contentDescription = context.getString(R.string.handwriting_back_keyboard)
            setOnClickListener {
                windowManager.attachWindow(KeyboardWindow)
            }
        }
    }

    private val barExtension by lazy {
        context.horizontalLayout {
            add(aiButton, lParams(wrapContent, dp(40)))
            add(undoButton, lParams(dp(40), dp(40)))
            add(backToKeyboardButton, lParams(dp(40), dp(40)))
        }
    }

    override val title: String by lazy {
        context.getString(R.string.handwriting_panel_title)
    }

    override fun onCreateBarExtension(): View = barExtension

    override fun onCreateView(): View {
        candidateContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = dp(6)
            setPadding(padH, 0, padH, 0)
        }
        candidateScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(candidateContainer, ViewGroup.LayoutParams(wrapContent, matchParent))
        }

        val divider = View(context).apply {
            setBackgroundColor(theme.dividerColor)
        }

        canvasView = HandwritingCanvasView(context, theme).apply {
            onStrokesChanged = { strokes, w, h ->
                triggerRecognition(strokes, w, h)
            }
        }

        val sideActions = context.verticalLayout {
            val pad = dp(4)
            setPadding(pad, 0, pad, 0)
            add(
                createActionKey(
                    label = context.getString(R.string.handwriting_clear),
                    accent = false,
                    sound = InputFeedbacks.SoundEffect.Standard
                ) {
                    // Invalidate any in-flight recognition so it cannot refill
                    // the candidate strip after the ink is gone.
                    ++recognizeGen
                    recognizeJob?.cancel()
                    clearOnlineInput()
                    canvasView.fadeOutAndClear()
                    renderIdlePunctuations()
                },
                LinearLayout.LayoutParams(matchParent, 0, 1f).apply { bottomMargin = dp(4) }
            )
            add(
                createActionKey(
                    label = context.getString(R.string.handwriting_backspace),
                    accent = false,
                    sound = InputFeedbacks.SoundEffect.Delete
                ) {
                    if (canvasView.hasStrokes) {
                        canvasView.undoLastStroke()
                    } else {
                        commonKeyActionListener.listener.onKeyAction(
                            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)),
                            KeyActionListener.Source.Keyboard
                        )
                    }
                },
                LinearLayout.LayoutParams(matchParent, 0, 1f).apply { bottomMargin = dp(4) }
            )
            add(
                createActionKey(
                    label = context.getString(R.string.handwriting_space),
                    accent = false,
                    sound = InputFeedbacks.SoundEffect.SpaceBar
                ) {
                    commonKeyActionListener.listener.onKeyAction(
                        KeyAction.CommitAction(" "),
                        KeyActionListener.Source.Keyboard
                    )
                },
                LinearLayout.LayoutParams(matchParent, 0, 1f).apply { bottomMargin = dp(4) }
            )
            add(
                createActionKey(
                    label = context.getString(R.string.handwriting_enter),
                    accent = true,
                    sound = InputFeedbacks.SoundEffect.Return
                ) {
                    commonKeyActionListener.listener.onKeyAction(
                        KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_Return), KeyStates.Virtual),
                        KeyActionListener.Source.Keyboard
                    )
                },
                LinearLayout.LayoutParams(matchParent, 0, 1f)
            )
        }

        val bodyRow = context.horizontalLayout {
            val pad = dp(6)
            setPadding(pad, dp(4), pad, dp(6))
            add(canvasView, LinearLayout.LayoutParams(0, matchParent, 0.80f))
            add(sideActions, LinearLayout.LayoutParams(0, matchParent, 0.20f))
        }

        return context.verticalLayout {
            if (!keyBorder) {
                backgroundColor = theme.barColor
            }
            add(candidateScroll, lParams(matchParent, dp(52)))
            add(divider, lParams(matchParent, maxOf(1, dp(1))))
            add(bodyRow, LinearLayout.LayoutParams(matchParent, 0, 1f))
        }
    }

    private fun createActionKey(
        label: String,
        accent: Boolean,
        sound: InputFeedbacks.SoundEffect,
        onClick: () -> Unit
    ): TextView {
        val radiusPx = context.dp(keyRadius.toFloat().coerceAtLeast(6f))
        val bgColor = if (accent) theme.accentKeyBackgroundColor else theme.altKeyBackgroundColor
        val txtColor = if (accent) theme.accentKeyTextColor else theme.altKeyTextColor
        val normalBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(bgColor)
            if (keyBorder && !accent) {
                setStroke(maxOf(1, context.dp(1)), theme.dividerColor)
            }
        }
        return TextView(context).apply {
            text = label
            contentDescription = label
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(txtColor)
            background = if (keyRipple) {
                RippleDrawable(ColorStateList.valueOf(theme.keyPressHighlightColor), normalBg, normalBg)
            } else {
                StateListDrawable().apply {
                    addState(
                        intArrayOf(android.R.attr.state_pressed),
                        GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = radiusPx
                            setColor(theme.keyPressHighlightColor)
                        }
                    )
                    addState(intArrayOf(), normalBg)
                }
            }
            setOnClickListener {
                InputFeedbacks.hapticFeedback(it)
                InputFeedbacks.soundEffect(sound)
                onClick()
            }
        }
    }

    private fun triggerRecognition(strokes: List<List<PointF>>, width: Float, height: Float) {
        val gen = ++recognizeGen
        recognizeJob?.cancel()
        clearOnlineInput()
        ink = strokes
        inkWidth = width
        inkHeight = height
        updateOnlineButton()
        if (strokes.isEmpty()) {
            renderIdlePunctuations()
            return
        }
        recognizeJob = service.lifecycleScope.launch {
            val ready = withContext(Dispatchers.Default) {
                HanziHandwritingEngine.ensureLoaded(context)
            }
            if (gen != recognizeGen) return@launch
            if (!ready) {
                if (onlineCandidates.isEmpty()) renderMessage(context.getString(R.string.handwriting_load_failed))
                return@launch
            }
            val matches = withContext(Dispatchers.Default) {
                HanziHandwritingEngine.recognize(strokes, width, height, limit = 16)
            }
            val personalized = if (onlineConfig != null && canSendInk(service.currentInputEditorInfo)) {
                withContext(Dispatchers.IO) {
                    PersonalHandwriting.suggest(context, HanziLookupCore.inkFeatures(strokes, width, height))
                }
            } else emptyList()
            val imported = withContext(Dispatchers.IO) { ImportedHandwriting.suggest(context, strokes) }
            if (gen != recognizeGen) return@launch
            localCandidates = (personalized + imported + matches).distinct().take(16)
            val candidates = (onlineCandidates + localCandidates).distinct()
            if (candidates.isEmpty()) {
                renderMessage(context.getString(R.string.handwriting_no_match))
            } else {
                renderCandidates(candidates)
            }
        }
    }

    private fun clearOnlineInput() {
        onlineJob?.cancel()
        onlineJob = null
        ink = emptyList()
        localCandidates = emptyList()
        onlineCandidates = emptyList()
        updateOnlineButton()
    }

    private fun canSendInk(editor: EditorInfo?): Boolean {
        if (editor == null || editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
        val variation = editor.inputType and InputType.TYPE_MASK_VARIATION
        return when (editor.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> true
        }
    }

    private fun updateOnlineButton() {
        aiButton.visibility = if (onlineConfig != null && canSendInk(service.currentInputEditorInfo)) View.VISIBLE else View.GONE
        aiButton.isEnabled = ink.isNotEmpty() && onlineJob == null
        aiButton.alpha = if (aiButton.isEnabled) 1f else 0.5f
        aiButton.setText(if (onlineJob == null) R.string.handwriting_ai_action else R.string.handwriting_ai_wait)
    }

    private fun recognizeOnline() {
        val config = onlineConfig ?: return
        val editor = service.currentInputEditorInfo
        val strokes = ink
        if (!canSendInk(editor) || strokes.isEmpty() || onlineJob != null) return
        val hints = localCandidates
        val gen = recognizeGen
        onlineJob = service.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { OnlineHandwriting.recognize(config, strokes, hints) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (gen != recognizeGen) return@launch
            onlineJob = null
            updateOnlineButton()
            if (editor !== service.currentInputEditorInfo || !canSendInk(editor)) return@launch
            when {
                result == null -> Toast.makeText(context, R.string.handwriting_ai_failed, Toast.LENGTH_SHORT).show()
                result.isEmpty() -> Toast.makeText(context, R.string.handwriting_no_match, Toast.LENGTH_SHORT).show()
                else -> {
                    onlineCandidates = result
                    renderCandidates((result + localCandidates).distinct())
                }
            }
        }
        updateOnlineButton()
    }

    private fun renderCandidates(chars: List<String>) {
        val gen = recognizeGen
        candidateContainer.removeAllViews()
        candidateScroll.scrollTo(0, 0)
        val fontSizeSp = AppPrefs.getInstance().candidates.fontSize.getValue().coerceIn(18, 26).toFloat()
        val radiusPx = context.dp(8f)
        chars.forEachIndexed { idx, ch ->
            val primary = idx == 0
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(if (primary) theme.accentKeyBackgroundColor else theme.keyBackgroundColor)
                if (keyBorder && !primary) {
                    setStroke(maxOf(1, context.dp(1)), theme.dividerColor)
                }
            }
            val chip = AutoScaleTextView(context).apply {
                scaleMode = AutoScaleTextView.Mode.Proportional
                text = ch
                contentDescription = ch
                gravity = Gravity.CENTER
                includeFontPadding = false
                isSingleLine = true
                minWidth = dp(46)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
                setTypeface(typeface, if (primary) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (primary) theme.accentKeyTextColor else theme.candidateTextColor)
                background = if (keyRipple) {
                    RippleDrawable(ColorStateList.valueOf(theme.keyPressHighlightColor), bg, bg)
                } else {
                    StateListDrawable().apply {
                        addState(
                            intArrayOf(android.R.attr.state_pressed),
                            GradientDrawable().apply {
                                shape = GradientDrawable.RECTANGLE
                                cornerRadius = radiusPx
                                setColor(theme.keyPressHighlightColor)
                            }
                        )
                        addState(intArrayOf(), bg)
                    }
                }
                setOnClickListener {
                    if (gen != recognizeGen) return@setOnClickListener
                    if (ch in onlineCandidates && canSendInk(service.currentInputEditorInfo)) {
                        val strokes = ink
                        val width = inkWidth
                        val height = inkHeight
                        val app = context.applicationContext
                        service.lifecycleScope.launch(Dispatchers.IO) {
                            runCatching {
                                PersonalHandwriting.learn(app, ch, HanziLookupCore.inkFeatures(strokes, width, height))
                            }
                        }
                    }
                    InputFeedbacks.hapticFeedback(it)
                    InputFeedbacks.soundEffect(InputFeedbacks.SoundEffect.Standard)
                    commonKeyActionListener.listener.onKeyAction(
                        KeyAction.CommitAction(ch),
                        KeyActionListener.Source.Keyboard
                    )
                    // Invalidate any in-flight recognition so it cannot refill
                    // the candidate strip after the ink is gone.
                    ++recognizeGen
                    recognizeJob?.cancel()
                    clearOnlineInput()
                    canvasView.fadeOutAndClear()
                    renderIdlePunctuations()
                }
            }
            candidateContainer.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(40)).apply {
                    marginEnd = context.dp(6)
                }
            )
        }
    }

    private fun renderIdlePunctuations() {
        candidateContainer.removeAllViews()
        candidateScroll.scrollTo(0, 0)
        val radiusPx = context.dp(8f)
        idlePunctuations.forEach { sym ->
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(theme.altKeyBackgroundColor)
                if (keyBorder) {
                    setStroke(maxOf(1, context.dp(1)), theme.dividerColor)
                }
            }
            val chip = AutoScaleTextView(context).apply {
                scaleMode = AutoScaleTextView.Mode.Proportional
                text = sym
                contentDescription = sym
                gravity = Gravity.CENTER
                includeFontPadding = false
                isSingleLine = true
                minWidth = dp(42)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
                setTextColor(theme.altKeyTextColor)
                background = if (keyRipple) {
                    RippleDrawable(ColorStateList.valueOf(theme.keyPressHighlightColor), bg, bg)
                } else {
                    bg
                }
                setOnClickListener {
                    InputFeedbacks.hapticFeedback(it)
                    InputFeedbacks.soundEffect(InputFeedbacks.SoundEffect.Standard)
                    commonKeyActionListener.listener.onKeyAction(
                        KeyAction.CommitAction(sym),
                        KeyActionListener.Source.Keyboard
                    )
                    // Invalidate any in-flight recognition so it cannot refill
                    // the candidate strip after the ink is gone.
                    ++recognizeGen
                    recognizeJob?.cancel()
                    clearOnlineInput()
                    canvasView.fadeOutAndClear()
                }
            }
            candidateContainer.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(38)).apply {
                    marginEnd = context.dp(6)
                }
            )
        }
    }

    private fun renderMessage(msg: String) {
        candidateContainer.removeAllViews()
        candidateContainer.addView(
            TextView(context).apply {
                text = msg
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTextColor(theme.altKeyTextColor)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    override fun onAttached() {
        onlineConfig = OnlineHandwriting.load(context)
        updateOnlineButton()
        if (!HanziHandwritingEngine.isReady) {
            renderMessage(context.getString(R.string.handwriting_loading))
            preloadJob?.cancel()
            preloadJob = service.lifecycleScope.launch {
                val ok = withContext(Dispatchers.Default) {
                    HanziHandwritingEngine.ensureLoaded(context)
                }
                if (!canvasView.hasStrokes) {
                    if (ok) renderIdlePunctuations()
                    else renderMessage(context.getString(R.string.handwriting_load_failed))
                }
            }
        } else {
            renderIdlePunctuations()
        }
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags) {
        if (!::canvasView.isInitialized || !canvasView.isAttachedToWindow) return
        ++recognizeGen
        recognizeJob?.cancel()
        clearOnlineInput()
        canvasView.clear()
        renderIdlePunctuations()
    }

    override fun onDetached() {
        clearOnlineInput()
        preloadJob?.cancel()
        preloadJob = null
        recognizeJob?.cancel()
        recognizeJob = null
    }
}
