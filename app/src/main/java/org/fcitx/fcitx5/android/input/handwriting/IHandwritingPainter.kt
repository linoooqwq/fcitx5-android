package org.fcitx.fcitx5.android.input.handwriting

import android.graphics.Canvas

data class TouchPoint(
    val x: Float,
    val y: Float,
    val timestampMillis: Long
)

interface IHandwritingPainter {
    fun addMotionPoint(
        x: Float,
        y: Float,
        timestampMillis: Long,
        isStrokeStart: Boolean = false,
        isStrokeEnd: Boolean = false
    )

    fun draw(canvas: Canvas)
    fun clear()
    fun fadeOut()
    fun setBounds(left: Float, top: Float, right: Float, bottom: Float)
}
