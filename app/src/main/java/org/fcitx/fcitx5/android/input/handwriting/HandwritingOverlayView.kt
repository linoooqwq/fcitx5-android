package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class HandwritingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    strokeWidthDp: Float = DEFAULT_STROKE_WIDTH_DP,
    inkColor: Int = Color.BLACK
) : View(context, attrs, defStyleAttr) {

    private val painter = OverlayPainter(initialStrokeWidthDp = strokeWidthDp, initialInkColor = inkColor)
    private var activePointerId: Int? = null

    init {
        visibility = GONE
        isClickable = false
        isLongClickable = false
        background = null
    }

    fun setStrokeWidthDp(strokeWidthDp: Float) {
        painter.setStrokeWidthDp(strokeWidthDp)
    }

    fun setBounds(left: Float, top: Float, right: Float, bottom: Float) {
        painter.setBounds(left, top, right, bottom)
    }

    fun setInkColor(color: Int) {
        painter.setInkColor(color)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        painter.onSizeChanged(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        painter.draw(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val timestamp = SystemClock.uptimeMillis()
        val bounds = painter.bounds
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!bounds.contains(event.x, event.y)) {
                    activePointerId = null
                    return false
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                painter.addMotionPoint(event.x, event.y, timestamp, isStrokeStart = true)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activePointerId != null && painter.isDrawing) return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != null && painter.isDrawing) {
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex < 0) return true
                    painter.addMotionPoint(
                        event.getX(pointerIndex).coerceIn(bounds.left, bounds.right),
                        event.getY(pointerIndex).coerceIn(bounds.top, bounds.bottom),
                        timestamp
                    )
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (activePointerId != null && painter.isDrawing) {
                    if (event.getPointerId(event.actionIndex) != activePointerId) return true
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex >= 0) {
                        painter.addMotionPoint(
                            event.getX(pointerIndex).coerceIn(bounds.left, bounds.right),
                            event.getY(pointerIndex).coerceIn(bounds.top, bounds.bottom),
                            timestamp,
                            isStrokeEnd = true
                        )
                    }
                    parent?.requestDisallowInterceptTouchEvent(false)
                    activePointerId = null
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activePointerId != null && painter.isDrawing) {
                    val pointerIndex = event.findPointerIndex(activePointerId!!)
                    if (pointerIndex >= 0 && event.actionMasked == MotionEvent.ACTION_UP) {
                        painter.addMotionPoint(
                            event.getX(pointerIndex).coerceIn(bounds.left, bounds.right),
                            event.getY(pointerIndex).coerceIn(bounds.top, bounds.bottom),
                            timestamp,
                            isStrokeEnd = true
                        )
                    } else {
                        painter.clearActiveStroke()
                    }
                    parent?.requestDisallowInterceptTouchEvent(false)
                    activePointerId = null
                    return true
                }
                if (event.actionMasked == MotionEvent.ACTION_CANCEL && !painter.isDrawing) {
                    activePointerId = null
                    painter.addMotionPoint(
                        event.x.coerceIn(bounds.left, bounds.right),
                        event.y.coerceIn(bounds.top, bounds.bottom),
                        timestamp
                    )
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        painter.onDetached()
        activePointerId = null
    }

    private inner class OverlayPainter(
        initialStrokeWidthDp: Float,
        initialInkColor: Int
    ) : IHandwritingPainter {

        private val pointBuffer = ArrayDeque<TouchPoint>()
        private val activePath = Path()
        private val activeStrokeBounds = RectF()
        private val strokeDirtyRect = RectF()
        private val _bounds = RectF()

        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = initialInkColor
            strokeWidth = initialStrokeWidthDp * resources.displayMetrics.density
        }
        private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            alpha = FADE_STEP_ALPHA
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }

        private var offscreenBitmap: Bitmap? = null
        private var offscreenCanvas: Canvas? = null
        private val mainHandler = Handler(Looper.getMainLooper())
        private var lastRawPoint: TouchPoint? = null
        private var lastSmoothedPoint: TouchPoint? = null
        private var hasSmoothedSegment = false
        private var hasCustomBounds = false
        private var remainingFadeSteps = 0

        val bounds: RectF get() = _bounds
        val isDrawing: Boolean get() = lastRawPoint != null

        private val flushBufferedPointsRunnable = Runnable { flushBufferedPoints() }
        private val fadeStepRunnable = object : Runnable {
            override fun run() {
                if (remainingFadeSteps <= 0) return
                eraseOneFadeStep()
                remainingFadeSteps--
                if (remainingFadeSteps > 0) {
                    mainHandler.postDelayed(this, fadeIntervalMillis())
                }
            }
        }

        override fun addMotionPoint(
            x: Float,
            y: Float,
            timestampMillis: Long,
            isStrokeStart: Boolean,
            isStrokeEnd: Boolean
        ) {
            val point = TouchPoint(x, y, timestampMillis)
            if (isStrokeStart) {
                startStroke(point)
                invalidateStroke()
                return
            }
            if (!isDrawing) return

            val previous = lastRawPoint
            if (previous != null &&
                abs(point.x - previous.x) < minMoveDistancePx &&
                abs(point.y - previous.y) < minMoveDistancePx
            ) {
                return
            }

            pointBuffer.addLast(point)
            lastRawPoint = point
            flushBufferedPoints(beforeTimestampMillis = timestampMillis - POINT_BUFFER_DELAY_MILLIS)
            mainHandler.removeCallbacks(flushBufferedPointsRunnable)
            mainHandler.postDelayed(flushBufferedPointsRunnable, POINT_BUFFER_DELAY_MILLIS)

            if (isStrokeEnd) finishStroke()
        }

        override fun draw(canvas: Canvas) {
            activeOffscreenBitmap()?.let { bitmap ->
                canvas.drawBitmap(bitmap, 0f, 0f, null)
            }
            canvas.drawPath(activePath, inkPaint)
        }

        override fun clear() {
            cancelPendingWork()
            resetActiveStroke()
            activeOffscreenBitmap()?.eraseColor(Color.TRANSPARENT)
            invalidate()
        }

        override fun fadeOut() {
            cancelPendingWork()
            resetActiveStroke()
            ensureOffscreenBitmap()
            remainingFadeSteps = FADE_STEP_COUNT
            mainHandler.postDelayed(fadeStepRunnable, fadeIntervalMillis())
        }

        override fun setBounds(left: Float, top: Float, right: Float, bottom: Float) {
            require(right > left) { "Right must be greater than left" }
            require(bottom > top) { "Bottom must be greater than top" }
            _bounds.set(left, top, right, bottom)
            hasCustomBounds = true
        }

        fun setStrokeWidthDp(strokeWidthDp: Float) {
            require(strokeWidthDp > 0f) { "Stroke width must be positive" }
            inkPaint.strokeWidth = strokeWidthDp * resources.displayMetrics.density
        }

        fun setInkColor(color: Int) {
            inkPaint.color = color
        }

        fun onSizeChanged(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            if (!hasCustomBounds) {
                _bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            }
            val wasFading = remainingFadeSteps > 0
            if (wasFading) {
                cancelPendingWork()
            }
            recreateOffscreenBitmap(width, height)
            if (wasFading) {
                remainingFadeSteps = FADE_STEP_COUNT
                mainHandler.postDelayed(fadeStepRunnable, fadeIntervalMillis())
            }
        }

        private fun startStroke(point: TouchPoint) {
            cancelPendingWork()
            resetActiveStroke()
            lastRawPoint = point
            lastSmoothedPoint = point
            activePath.moveTo(point.x, point.y)
            activeStrokeBounds.set(point.x, point.y, point.x, point.y)
        }

        private fun finishStroke() {
            mainHandler.removeCallbacks(flushBufferedPointsRunnable)
            flushBufferedPoints(beforeTimestampMillis = Long.MAX_VALUE)
            val finalPoint = lastRawPoint
            if (finalPoint != null && lastSmoothedPoint != null && !hasSmoothedSegment) {
                drawDot(finalPoint.x, finalPoint.y)
            } else if (finalPoint != null &&
                lastSmoothedPoint != null &&
                finalPoint != lastSmoothedPoint
            ) {
                activePath.quadTo(
                    lastSmoothedPoint!!.x,
                    lastSmoothedPoint!!.y,
                    finalPoint.x,
                    finalPoint.y
                )
                hasSmoothedSegment = true
            }
            commitActiveStroke()
            resetActiveStroke()
            invalidate()
        }

        private fun flushBufferedPoints(beforeTimestampMillis: Long = Long.MAX_VALUE) {
            while (pointBuffer.isNotEmpty() && pointBuffer.first().timestampMillis <= beforeTimestampMillis) {
                val point = pointBuffer.removeFirst()
                appendSmoothedPoint(point)
            }
            if (pointBuffer.isNotEmpty() || hasSmoothedSegment) {
                invalidateStroke()
            }
        }

        private fun appendSmoothedPoint(point: TouchPoint) {
            val previous = lastSmoothedPoint
            if (previous == null) {
                activePath.moveTo(point.x, point.y)
                lastSmoothedPoint = point
                expandStrokeBounds(point.x, point.y)
                return
            }

            val midX = (previous.x + point.x) * 0.5f
            val midY = (previous.y + point.y) * 0.5f
            activePath.quadTo(previous.x, previous.y, midX, midY)
            lastSmoothedPoint = point
            hasSmoothedSegment = true
            expandStrokeBounds(point.x, point.y)
        }

        private fun drawDot(x: Float, y: Float) {
            val bitmapCanvas = ensureOffscreenBitmapCanvas() ?: return
            val radius = inkPaint.strokeWidth * 0.5f
            val dotPaint = Paint(inkPaint).apply { style = Paint.Style.FILL }
            bitmapCanvas.drawCircle(x, y, radius, dotPaint)
            expandStrokeBounds(x + radius, y + radius)
            expandStrokeBounds(x - radius, y - radius)
        }

        private fun commitActiveStroke() {
            val bitmapCanvas = ensureOffscreenBitmapCanvas() ?: return
            if (hasSmoothedSegment) {
                bitmapCanvas.drawPath(activePath, inkPaint)
            }
            strokeDirtyRect.set(activeStrokeBounds)
            strokeDirtyRect.inset(-dirtyRectPadding(), -dirtyRectPadding())
            val dirtyRect = Rect().apply { strokeDirtyRect.roundOut(this) }
            invalidate(dirtyRect)
        }

        private fun expandStrokeBounds(x: Float, y: Float) {
            activeStrokeBounds.union(x, y, x, y)
        }

        private fun invalidateStroke() {
            strokeDirtyRect.set(activeStrokeBounds)
            strokeDirtyRect.inset(-dirtyRectPadding(), -dirtyRectPadding())
            val dirtyRect = Rect().apply { strokeDirtyRect.roundOut(this) }
            invalidate(dirtyRect)
        }

        private fun dirtyRectPadding(): Float = inkPaint.strokeWidth / 2f + DIRTY_RECT_PADDING

        private fun resetActiveStroke() {
            pointBuffer.clear()
            activePath.reset()
            activeStrokeBounds.setEmpty()
            lastRawPoint = null
            lastSmoothedPoint = null
            hasSmoothedSegment = false
        }

        fun clearActiveStroke() {
            mainHandler.removeCallbacks(flushBufferedPointsRunnable)
            resetActiveStroke()
        }

        fun onDetached() {
            cancelPendingWork()
            resetActiveStroke()
            activeOffscreenBitmap()?.recycle()
            offscreenBitmap = null
            offscreenCanvas = null
        }

        private fun cancelPendingWork() {
            mainHandler.removeCallbacks(flushBufferedPointsRunnable)
            mainHandler.removeCallbacks(fadeStepRunnable)
            remainingFadeSteps = 0
        }

        private fun ensureOffscreenBitmap() {
            if ((offscreenBitmap == null || offscreenBitmap?.isRecycled == true) &&
                width > 0 &&
                height > 0
            ) {
                recreateOffscreenBitmap(width, height)
            }
        }

        private fun activeOffscreenBitmap(): Bitmap? {
            return offscreenBitmap?.takeIf { !it.isRecycled }
        }

        private fun ensureOffscreenBitmapCanvas(): Canvas? {
            ensureOffscreenBitmap()
            val bitmap = activeOffscreenBitmap() ?: return null
            return offscreenCanvas?.takeIf { bitmap === offscreenBitmap }
        }

        private fun recreateOffscreenBitmap(width: Int, height: Int) {
            val oldBitmap = offscreenBitmap
            if (oldBitmap != null && !oldBitmap.isRecycled &&
                oldBitmap.width == width && oldBitmap.height == height
            ) {
                return
            }
            val newBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val newCanvas = Canvas(newBitmap)
            if (oldBitmap != null && !oldBitmap.isRecycled) {
                newCanvas.drawBitmap(oldBitmap, 0f, 0f, null)
            }
            offscreenBitmap = newBitmap
            offscreenCanvas = newCanvas
            oldBitmap?.takeIf { it !== newBitmap && !it.isRecycled }?.recycle()
        }

        private fun eraseOneFadeStep() {
            val bitmapCanvas = ensureOffscreenBitmapCanvas() ?: return
            val bitmap = activeOffscreenBitmap() ?: return
            bitmapCanvas.drawRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), fadePaint)
            invalidate()
        }

        private fun fadeIntervalMillis(): Long {
            return if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                LANDSCAPE_FADE_INTERVAL_MILLIS
            } else {
                PORTRAIT_FADE_INTERVAL_MILLIS
            }
        }

        private val minMoveDistancePx: Float
            get() = NOISE_FILTER_DISTANCE_DP * resources.displayMetrics.density
    }

    companion object {
        private const val DEFAULT_STROKE_WIDTH_DP = 6f
        private const val NOISE_FILTER_DISTANCE_DP = 1.5f
        private const val POINT_BUFFER_DELAY_MILLIS = 150L
        private const val FADE_STEP_COUNT = 5
        private const val FADE_STEP_ALPHA = 48
        private const val DIRTY_RECT_PADDING = 2f
        private const val PORTRAIT_FADE_INTERVAL_MILLIS = 200L
        private const val LANDSCAPE_FADE_INTERVAL_MILLIS = 400L
    }
}
