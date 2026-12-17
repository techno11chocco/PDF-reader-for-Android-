package com.example.pdfreader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/** Рисует правки поверх страницы. Холст должен быть в координатах страницы (пункты). */
object EditRenderer {
    const val LINE_HEIGHT = 1.2f
    const val MARKER_ALPHA = 0.35f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    /** Доля размера шрифта от верха строки до базовой линии. */
    var ascent = 0.8f
        private set

    fun init(context: Context) {
        try {
            textPaint.typeface = Typeface.createFromAsset(context.assets, "Onest.ttf")
        } catch (_: Exception) {
        }
        textPaint.textSize = 100f
        ascent = -textPaint.fontMetrics.ascent / 100f
    }

    fun measure(text: String, size: Float): Float {
        textPaint.textSize = 100f
        return textPaint.measureText(text) * size / 100f
    }

    fun draw(canvas: Canvas, session: EditSession?, page: Int) {
        session ?: return
        for (img in session.existingOn(page)) {
            if (!img.modified) continue
            fillPaint.color = Color.WHITE
            canvas.drawRect(img.original, fillPaint)
            if (!img.deleted && img.preview != null) canvas.drawBitmap(img.preview, null, img.rect, bitmapPaint)
        }
        for (e in session.edits) if (e.page == page) drawEdit(canvas, e)
    }

    fun drawEdit(canvas: Canvas, e: Edit) {
        when (e) {
            is InkEdit -> {
                if (e.points.isEmpty()) return
                inkPaint.color = e.color
                inkPaint.alpha = if (e.marker) (255 * MARKER_ALPHA).toInt() else 255
                inkPaint.strokeWidth = e.width
                path.reset()
                path.moveTo(e.points[0].x, e.points[0].y)
                if (e.points.size == 1) path.lineTo(e.points[0].x + 0.01f, e.points[0].y)
                for (i in 1 until e.points.size) path.lineTo(e.points[i].x, e.points[i].y)
                canvas.drawPath(path, inkPaint)
            }
            is TextEdit -> {
                textPaint.color = e.color
                textPaint.textSize = e.size
                e.lines.forEachIndexed { i, line ->
                    val baseline = e.y + i * e.size * LINE_HEIGHT + e.size * ascent
                    canvas.drawText(line, e.x, baseline, textPaint)
                }
            }
            is CoverEdit -> {
                fillPaint.color = e.color
                canvas.drawRect(e.rect, fillPaint)
            }
            is ImageEdit -> canvas.drawBitmap(e.bitmap, null, e.rect, bitmapPaint)
            is ExistingImage -> {}
        }
    }
}
