package com.moe.starflow.ocr.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * 在预览图上叠加识别框。
 *
 * 坐标是原图像素坐标，这里按 ImageView 的 fitCenter 规则换算到视图坐标，
 * 因此预览缩放/留白都不会让框跑偏。
 */
class BoxOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var imageWidth = 0
    private var imageHeight = 0
    private var quads: List<FloatArray> = emptyList()

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FF3B6B")
        strokeWidth = 2.5f * resources.displayMetrics.density
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#22FF3B6B")
    }

    fun setBoxes(width: Int, height: Int, boxes: List<FloatArray>) {
        imageWidth = width
        imageHeight = height
        quads = boxes
        invalidate()
    }

    fun clear() {
        quads = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (quads.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return
        val scale = min(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val dx = (width - imageWidth * scale) / 2f
        val dy = (height - imageHeight * scale) / 2f
        val path = Path()
        for (quad in quads) {
            if (quad.size < 8) continue
            path.reset()
            path.moveTo(dx + quad[0] * scale, dy + quad[1] * scale)
            for (i in 1 until 4) {
                path.lineTo(dx + quad[i * 2] * scale, dy + quad[i * 2 + 1] * scale)
            }
            path.close()
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }
    }
}
