package com.example.pdfreader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Выбор прямоугольной области страницы для печати.
 * Один палец — тянуть углы, двигать рамку или нарисовать новую; два пальца — масштаб.
 */
class CropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onChanged: (() -> Unit)? = null
    /** Область этой страницы уже добавлена в список печати. */
    var saved = false
        set(v) { field = v; invalidate() }

    var page = 0
        private set
    private var pageW = 1f
    private var pageH = 1f
    private var bitmap: Bitmap? = null
    /** Выбранная область в пунктах страницы (начало — левый верхний угол). */
    val crop = RectF()

    private val matrix = Matrix()
    private val inverse = Matrix()
    private var userScaled = false

    private enum class Drag { NONE, NEW, MOVE, TL, TR, BL, BR, PINCH }
    private var drag = Drag.NONE
    private var last = PointF()
    private var anchor = PointF()
    private val pinchStart = Matrix()
    private var pinchSpan = 1f
    private var pinchFx = 0f
    private var pinchFy = 0f

    private val density = resources.displayMetrics.density
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val white = Paint().apply { color = Color.WHITE }
    private val dim = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(33, 150, 243) }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(33, 150, 243) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14 * density
        typeface = try { androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_medium) } catch (_: Exception) { null }
    }
    private val textBg = Paint().apply { color = Color.argb(170, 0, 0, 0) }

    fun showPage(index: Int, widthPt: Int, heightPt: Int, b: Bitmap?, initial: RectF?) {
        page = index
        pageW = widthPt.toFloat()
        pageH = heightPt.toFloat()
        bitmap = b
        userScaled = false
        if (initial != null) crop.set(initial)
        else crop.set(pageW * 0.25f, pageH * 0.25f, pageW * 0.75f, pageH * 0.5f)
        fit()
        invalidate()
        onChanged?.invoke()
    }

    fun setBitmap(b: Bitmap?) { bitmap = b; invalidate() }

    /** Подогнать высоту рамки под пропорции этикетки (с учётом поворота). */
    fun matchAspect(labelW: Int, labelH: Int) {
        if (labelW <= 0 || labelH <= 0) return
        val landscapeCrop = crop.width() >= crop.height()
        val ratio = if (landscapeCrop == (labelW >= labelH)) labelH.toFloat() / labelW else labelW.toFloat() / labelH
        val cx = crop.centerX(); val cy = crop.centerY()
        var w = crop.width(); var h = w * ratio
        if (h > pageH) { h = pageH; w = h / ratio }
        crop.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        keepInside()
        invalidate()
        onChanged?.invoke()
    }

    fun selectWholePage() { crop.set(0f, 0f, pageW, pageH); invalidate(); onChanged?.invoke() }

    /** Подогнать рамку под страницу другого размера (для «на все страницы» и переноса рамки). */
    fun fitted(r: RectF, w: Float, h: Float): RectF {
        val out = RectF(r)
        out.intersect(0f, 0f, w, h)
        if (out.width() < 5f || out.height() < 5f) out.set(0f, 0f, w, h)
        return out
    }

    private fun keepInside() {
        val dx = when { crop.left < 0 -> -crop.left; crop.right > pageW -> pageW - crop.right; else -> 0f }
        val dy = when { crop.top < 0 -> -crop.top; crop.bottom > pageH -> pageH - crop.bottom; else -> 0f }
        crop.offset(dx, dy)
        crop.intersect(0f, 0f, pageW, pageH)
    }

    private fun fit() {
        if (width == 0 || height == 0) return
        val pad = 16 * density
        val s = min((width - 2 * pad) / pageW, (height - 2 * pad) / pageH)
        matrix.reset()
        matrix.postScale(s, s)
        matrix.postTranslate((width - pageW * s) / 2, (height - pageH * s) / 2)
        matrix.invert(inverse)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { if (!userScaled) fit() }

    private fun scale(): Float { val v = FloatArray(9); matrix.getValues(v); return v[Matrix.MSCALE_X] }

    private fun toPage(x: Float, y: Float): PointF {
        val p = floatArrayOf(x, y); inverse.mapPoints(p); return PointF(p[0], p[1])
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(matrix)
        val pageRect = RectF(0f, 0f, pageW, pageH)
        canvas.drawRect(pageRect, white)
        bitmap?.let { canvas.drawBitmap(it, null, pageRect, bmpPaint) }
        // затемняем всё вне рамки
        canvas.save()
        canvas.clipOutRect(crop)
        canvas.drawRect(pageRect, dim)
        canvas.restore()
        val s = scale()
        border.strokeWidth = 2 * density / s
        canvas.drawRect(crop, border)
        val r = 8 * density / s
        for (p in corners()) canvas.drawCircle(p.x, p.y, r, handle)
        canvas.restore()

        // размер в миллиметрах
        val label = tr("%.0f × %.0f мм", "%.0f × %.0f mm").format(crop.width() * MM_PER_PT, crop.height() * MM_PER_PT) +
            if (saved) tr(" · добавлена", " · added") else ""
        val tw = text.measureText(label)
        val x = 12 * density; val y = 12 * density
        canvas.drawRect(x - 6 * density, y - 2 * density, x + tw + 6 * density, y + text.textSize + 6 * density, textBg)
        canvas.drawText(label, x, y + text.textSize, text)
    }

    private fun corners() = listOf(
        PointF(crop.left, crop.top), PointF(crop.right, crop.top),
        PointF(crop.left, crop.bottom), PointF(crop.right, crop.bottom)
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val p = toPage(e.x, e.y)
                last = p
                val tol = 28 * density / scale()
                val c = corners()
                val near = c.indices.minByOrNull { hypot(c[it].x - p.x, c[it].y - p.y) }!!
                drag = if (hypot(c[near].x - p.x, c[near].y - p.y) < tol) {
                    anchor = c[3 - near] // противоположный угол
                    arrayOf(Drag.TL, Drag.TR, Drag.BL, Drag.BR)[near]
                } else if (crop.contains(p.x, p.y)) {
                    Drag.MOVE
                } else {
                    anchor = p
                    Drag.NEW
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                drag = Drag.PINCH
                pinchStart.set(matrix)
                pinchSpan = max(span(e), 1f)
                pinchFx = (e.getX(0) + e.getX(1)) / 2
                pinchFy = (e.getY(0) + e.getY(1)) / 2
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag == Drag.PINCH) {
                    if (e.pointerCount >= 2) {
                        val k = span(e) / pinchSpan
                        matrix.set(pinchStart)
                        matrix.postScale(k, k, pinchFx, pinchFy)
                        matrix.postTranslate((e.getX(0) + e.getX(1)) / 2 - pinchFx, (e.getY(0) + e.getY(1)) / 2 - pinchFy)
                        val fitS = min(width / pageW, height / pageH) * 0.8f
                        val sc = scale()
                        if (sc < fitS) matrix.postScale(fitS / sc, fitS / sc, width / 2f, height / 2f)
                        matrix.invert(inverse)
                        userScaled = true
                    }
                } else {
                    val p = toPage(e.x, e.y)
                    val px = p.x.coerceIn(0f, pageW)
                    val py = p.y.coerceIn(0f, pageH)
                    when (drag) {
                        Drag.MOVE -> { crop.offset(p.x - last.x, p.y - last.y); keepInside() }
                        Drag.NEW, Drag.TL, Drag.TR, Drag.BL, Drag.BR -> {
                            if (drag != Drag.NEW || abs(px - anchor.x) > 2 || abs(py - anchor.y) > 2) {
                                crop.set(min(anchor.x, px), min(anchor.y, py), max(anchor.x, px), max(anchor.y, py))
                            }
                        }
                        else -> {}
                    }
                    last = p
                    onChanged?.invoke()
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (crop.width() < 5f || crop.height() < 5f) {
                    // слишком маленькая рамка — делаем минимальную вокруг точки
                    val cx = crop.centerX(); val cy = crop.centerY()
                    crop.set(cx - 20f, cy - 20f, cx + 20f, cy + 20f)
                    keepInside()
                }
                drag = Drag.NONE
                invalidate()
                onChanged?.invoke()
            }
        }
        return true
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    companion object { const val MM_PER_PT = 25.4f / 72f }
}
