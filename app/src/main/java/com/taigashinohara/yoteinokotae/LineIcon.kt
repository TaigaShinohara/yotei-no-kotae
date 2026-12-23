package com.taigashinohara.yoteinokotae

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** The app's one icon set: single-colour round-capped lines on a 24
 * unit square, so every screen's controls share one hand. */
class LineIcon(private val shape: Shape, color: Int, private val sizePx: Int) : Drawable() {
    enum class Shape { SEARCH, MENU, BACK, NEXT, CLOSE, PLUS, MORE, DOWN }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
        strokeWidth = if (shape == Shape.MORE) 2.8f else 1.8f
    }
    private val path = Path().apply {
        when (shape) {
            Shape.SEARCH -> { addCircle(11f, 11f, 6f, Path.Direction.CW); line(15.5f, 15.5f, 20f, 20f) }
            Shape.MENU -> { line(5f, 8f, 19f, 8f); line(5f, 12f, 19f, 12f); line(5f, 16f, 19f, 16f) }
            Shape.BACK -> { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) }
            Shape.NEXT -> { moveTo(9.5f, 6f); lineTo(15.5f, 12f); lineTo(9.5f, 18f) }
            Shape.CLOSE -> { line(6.5f, 6.5f, 17.5f, 17.5f); line(17.5f, 6.5f, 6.5f, 17.5f) }
            Shape.PLUS -> { line(12f, 6f, 12f, 18f); line(6f, 12f, 18f, 12f) }
            Shape.MORE -> { line(6f, 12f, 6.01f, 12f); line(12f, 12f, 12.01f, 12f); line(18f, 12f, 18.01f, 12f) }
            Shape.DOWN -> { moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f) }
        }
    }

    private fun Path.line(x0: Float, y0: Float, x1: Float, y1: Float) { moveTo(x0, y0); lineTo(x1, y1) }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val scale = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.exactCenterX() - 12f * scale, b.exactCenterY() - 12f * scale)
        canvas.scale(scale, scale)
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
