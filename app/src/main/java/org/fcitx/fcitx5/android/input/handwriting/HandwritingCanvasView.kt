/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.alpha
import splitties.dimensions.dp
import kotlin.math.hypot

/**
 * Smooth quadratic-Bezier handwriting canvas with subtle Mi-zi-ge guide lines,
 * finger + active stylus (S-Pen) pressure tuning, undo-last-stroke, instant stroke callbacks,
 * single-active-pointer multi-touch isolation, and explicit fade-and-clear.
 */
@SuppressLint("ViewConstructor")
class HandwritingCanvasView(
    context: Context,
    private val theme: Theme
) : View(context) {

    var onStrokesChanged: ((strokes: List<List<PointF>>, width: Float, height: Float) -> Unit)? = null

    private data class VisualStroke(
        val points: MutableList<PointF>,
        val path: Path,
        val baseWidthPx: Float
    )

    private val strokes = ArrayList<VisualStroke>()
    private var activeStroke: VisualStroke? = null
    private var activePointerId: Int? = null
    private var lastX = 0f
    private var lastY = 0f

    private val boardRect = RectF()
    private val cornerRadiusPx = dp(10f)
    private val baseStrokeWidthPx = dp(4.5f)
    private val minMoveDistPx = dp(1.5f)
    private val hintText = context.getString(R.string.handwriting_canvas_hint)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var remainingFadeSteps = 0
    private var fadeClearPending = false
    private var inkFade = 1f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = theme.keyBackgroundColor
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = theme.dividerColor
    }

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = theme.altKeyTextColor.alpha(0.22f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(5f)), 0f)
    }

    private val diagGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
        color = theme.altKeyTextColor.alpha(0.12f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(6f)), 0f)
    }

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.altKeyTextColor.alpha(0.45f)
        textSize = dp(14f)
        textAlign = Paint.Align.CENTER
    }

    private val inkColor = theme.keyTextColor

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = inkColor
        strokeWidth = baseStrokeWidthPx
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = inkColor
    }

    private val fadeStepRunnable = object : Runnable {
        override fun run() {
            if (remainingFadeSteps <= 0) return
            remainingFadeSteps--
            inkFade = remainingFadeSteps.toFloat() / FADE_STEP_COUNT
            applyInkAlpha()
            if (remainingFadeSteps > 0) {
                mainHandler.postDelayed(this, fadeIntervalMillis())
            } else {
                // Fade finished: drop the committed ink so the next character starts clean.
                // Intentionally no emitSnapshot(): the window clears the candidate strip
                // itself on submit/clear, and an empty snapshot would only re-trigger
                // recognition on empty ink.
                strokes.clear()
                activeStroke = null
                fadeClearPending = false
                inkFade = 1f
                applyInkAlpha()
            }
            invalidate()
        }
    }

    val hasStrokes: Boolean
        get() = strokes.isNotEmpty()

    fun undoLastStroke() {
        cancelFade()
        if (strokes.isEmpty()) return
        strokes.removeAt(strokes.lastIndex)
        activeStroke = null
        activePointerId = null
        invalidate()
        emitSnapshot()
    }

    fun clear() {
        cancelFade()
        if (strokes.isEmpty() && activeStroke == null) return
        strokes.clear()
        activeStroke = null
        activePointerId = null
        invalidate()
        emitSnapshot()
    }

    private fun emitSnapshot() {
        val snapshot = strokes.map { st ->
            st.points.map { PointF(it.x, it.y) }
        }
        onStrokesChanged?.invoke(snapshot, width.toFloat(), height.toFloat())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = dp(2f)
        boardRect.set(inset, inset, (w - inset).coerceAtLeast(inset), (h - inset).coerceAtLeast(inset))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRoundRect(boardRect, cornerRadiusPx, cornerRadiusPx, bgPaint)
        canvas.drawRoundRect(boardRect, cornerRadiusPx, cornerRadiusPx, borderPaint)

        // Subtle Mi-zi-ge reference crosshairs and diagonals inside the writing area
        val cx = boardRect.centerX()
        val cy = boardRect.centerY()
        val pad = dp(8f)
        canvas.drawLine(boardRect.left + pad, boardRect.top + pad, boardRect.right - pad, boardRect.bottom - pad, diagGuidePaint)
        canvas.drawLine(boardRect.right - pad, boardRect.top + pad, boardRect.left + pad, boardRect.bottom - pad, diagGuidePaint)
        canvas.drawLine(boardRect.left + pad, cy, boardRect.right - pad, cy, guidePaint)
        canvas.drawLine(cx, boardRect.top + pad, cx, boardRect.bottom - pad, guidePaint)

        if (strokes.isEmpty()) {
            val fm = hintPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(hintText, cx, baseline, hintPaint)
            return
        }

        for (st in strokes) {
            inkPaint.strokeWidth = st.baseWidthPx
            if (st.points.size == 1) {
                // A tap (no movement past the noise filter) is still a visible, committed dot.
                val p = st.points[0]
                canvas.drawCircle(p.x, p.y, st.baseWidthPx * 0.5f, dotPaint)
            } else {
                canvas.drawPath(st.path, inkPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A new primary pointer arrived while a stroke was still open: commit it first.
                if (activeStroke != null) {
                    commitActiveStroke(lastX, lastY)
                }
                if (strokes.size >= HanziHandwritingEngine.MAX_CHARACTER_STROKE_COUNT) {
                    // REJECT is API 30+ (minSdk 23): silently ignored below API 30, and on
                    // Android 12+ it follows the system haptic-feedback switch (no
                    // FLAG_IGNORE_VIEW_SETTING is passed), so there may be no feedback at
                    // all when the user has haptics off. No fallback Toast by design.
                    performHapticFeedback(HapticFeedbackConstants.REJECT)
                    activePointerId = null
                    return true
                }
                if (fadeClearPending) {
                    mainHandler.removeCallbacks(fadeStepRunnable)
                    remainingFadeSteps = 0
                    strokes.clear()
                    activeStroke = null
                    fadeClearPending = false
                    inkFade = 1f
                    applyInkAlpha()
                    invalidate()
                } else {
                    cancelFade()
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                startStroke(
                    clampX(event.x),
                    clampY(event.y),
                    isStylus = event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS,
                    pressure = event.pressure
                )
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Additional fingers are ignored while the active pointer owns the stroke.
                if (activePointerId != null && activeStroke != null) return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != null && activeStroke != null) {
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex < 0) return true
                    val st = activeStroke ?: return true
                    // Process historical high-refresh stylus/touch samples for crisp curves
                    for (h in 0 until event.historySize) {
                        appendPoint(
                            st,
                            clampX(event.getHistoricalX(pointerIndex, h)),
                            clampY(event.getHistoricalY(pointerIndex, h))
                        )
                    }
                    appendPoint(
                        st,
                        clampX(event.getX(pointerIndex)),
                        clampY(event.getY(pointerIndex))
                    )
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (activePointerId != null && activeStroke != null) {
                    // Only the active pointer ends the stroke; other fingers lifting are ignored.
                    if (event.getPointerId(event.actionIndex) != activePointerId) return true
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex >= 0) {
                        commitActiveStroke(
                            clampX(event.getX(pointerIndex)),
                            clampY(event.getY(pointerIndex))
                        )
                    } else {
                        discardActiveStroke()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (activePointerId != null && activeStroke != null) {
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex >= 0) {
                        commitActiveStroke(
                            clampX(event.getX(pointerIndex)),
                            clampY(event.getY(pointerIndex))
                        )
                    } else {
                        discardActiveStroke()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (activePointerId != null || activeStroke != null) {
                    discardActiveStroke()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacks(fadeStepRunnable)
        remainingFadeSteps = 0
        activePointerId = null
    }

    private fun startStroke(x: Float, y: Float, isStylus: Boolean, pressure: Float) {
        val pressureFactor = if (isStylus && pressure > 0.05f) {
            (0.75f + pressure * 0.55f).coerceIn(0.75f, 1.35f)
        } else {
            1.0f
        }
        val path = Path().apply { moveTo(x, y) }
        val pts = mutableListOf(PointF(x, y))
        val st = VisualStroke(pts, path, baseStrokeWidthPx * pressureFactor)
        strokes.add(st)
        activeStroke = st
        lastX = x
        lastY = y
        invalidate()
    }

    /**
     * Finalizes the in-progress stroke at (x, y). A tap (no movement past the noise filter)
     * stays a single-point stroke and is drawn as a dot; any longer stroke extends its smoothed
     * path to the finger-up position. The snapshot contains the full accumulated stroke list.
     */
    private fun commitActiveStroke(x: Float, y: Float) {
        val st = activeStroke ?: return
        appendPoint(st, x, y)
        if (st.points.size > 1) {
            // Reach the exact finger-up position after the last quadratic midpoint.
            st.path.lineTo(x, y)
        }
        activeStroke = null
        activePointerId = null
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
        emitSnapshot()
    }

    private fun discardActiveStroke() {
        val st = activeStroke
        if (st != null && strokes.lastOrNull() === st) {
            strokes.removeAt(strokes.lastIndex)
        }
        activeStroke = null
        activePointerId = null
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    /**
     * Fades committed ink away before clearing it. Recognition receives snapshots through
     * [emitSnapshot]. Undo or clear cancels the pending fade and restores full ink opacity;
     * starting the next character discards the old ink immediately.
     *
     * Edge case (known, narrow): a stroke already in progress ([activeStroke] /
     * [activePointerId]) is not cancelled here. If that finger lifts while the fade is
     * running, the stroke commits into the fading ink and emits a snapshot; the final
     * fade step then clears it without emitting a snapshot, so the candidate strip may
     * briefly show candidates for ink that has already vanished. A second finger is
     * ignored while the first is down, so this needs a tap on a chip from another
     * finger mid-stroke.
     */
    fun fadeOutAndClear() {
        cancelFade()
        if (strokes.isEmpty()) return
        fadeClearPending = true
        remainingFadeSteps = FADE_STEP_COUNT
        mainHandler.postDelayed(fadeStepRunnable, fadeIntervalMillis())
    }

    private fun cancelFade() {
        mainHandler.removeCallbacks(fadeStepRunnable)
        fadeClearPending = false
        if (remainingFadeSteps == 0) return
        remainingFadeSteps = 0
        inkFade = 1f
        applyInkAlpha()
        invalidate()
    }

    private fun applyInkAlpha() {
        val color = inkColor.alpha(inkFade)
        inkPaint.color = color
        dotPaint.color = color
    }

    private fun fadeIntervalMillis(): Long {
        return if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            LANDSCAPE_FADE_INTERVAL_MILLIS
        } else {
            PORTRAIT_FADE_INTERVAL_MILLIS
        }
    }

    private fun clampX(x: Float): Float = x.coerceIn(boardRect.left, boardRect.right)

    private fun clampY(y: Float): Float = y.coerceIn(boardRect.top, boardRect.bottom)

    private fun appendPoint(st: VisualStroke, x: Float, y: Float) {
        if (hypot((x - lastX).toDouble(), (y - lastY).toDouble()) < minMoveDistPx) return
        val midX = (lastX + x) * 0.5f
        val midY = (lastY + y) * 0.5f
        st.path.quadTo(lastX, lastY, midX, midY)
        st.points.add(PointF(x, y))
        lastX = x
        lastY = y
    }

    companion object {
        private const val FADE_STEP_COUNT = 5
        private const val PORTRAIT_FADE_INTERVAL_MILLIS = 200L
        private const val LANDSCAPE_FADE_INTERVAL_MILLIS = 400L
    }
}
