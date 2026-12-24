package com.platinelab.controller

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** Simple live XY scope for one raw 8-bit DualSense stick. */
class StickScopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(83, 88, 112); style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(54, 59, 78); strokeWidth = 1.5f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(169, 145, 255); style = Paint.Style.FILL
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(55, 169, 145, 255); style = Paint.Style.FILL
    }
    @Volatile private var rawX = 128
    @Volatile private var rawY = 128

    fun setRawPosition(x: Int, y: Int) {
        rawX = x.coerceIn(0, 255)
        rawY = y.coerceIn(0, 255)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = min(width, height).toFloat()
        val radius = side * 0.39f
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, radius, grid)
        canvas.drawCircle(cx, cy, radius * 0.5f, grid)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, axis)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, axis)
        val px = cx + ((rawX - 127.5f) / 127.5f) * radius
        val py = cy + ((rawY - 127.5f) / 127.5f) * radius
        canvas.drawCircle(px, py, 12f, halo)
        canvas.drawCircle(px, py, 6f, dot)
    }
}
