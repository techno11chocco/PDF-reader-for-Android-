package com.example.pdfreader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Экран редактирования одной страницы.
 * Один палец — инструмент, два пальца — масштаб и сдвиг.
 */
class EditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onTextRequest(page: Int, x: Float, y: Float, existing: TextEdit?)
        fun onFixTextRequest(page: Int, rect: RectF)
        fun onSelectionChanged(selected: Edit?)
        fun onChanged()
    }

    var listener: Listener? = null
    var session: EditSession? = null
    var tool = Tool.MOVE
        set(value) { field = value; select(null) }
    var penColor = Color.rgb(20, 60, 200)
    var markerColor = Color.rgb(255, 214, 0)
    var penWidth = 1.6f
    var markerWidth = 12f

    var page = 0
        private set
    private var pageW = 1f
    private var pageH = 1f
    private var bitmap: Bitmap? = null

    private val matrix = Matrix()
    private val inverse = Matrix()
    private var userScaled = false

    var selected: Edit? = null
        private set

    // --- жесты ---
    private enum class Mode { NONE, TOOL, PINCH }
    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var lastPage = PointF()
    private var currentInk: InkEdit? = null
    private var fixRect: RectF? = null
    private var dragStart: Any? = null
    private var resizing = false
    private var tapOnSelected = false
    private val pinchStart = Matrix()
    private var pinchSpan = 1f
    private var pinchFx = 0f
    private var pinchFy = 0f

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint().apply { color = Color.WHITE }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = context.accentColor
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.accentColor }
    private val fixPaint = Paint().apply { color = (context.accentColor and 0x00FFFFFF) or (90 shl 24) }

    fun showPage(index: Int, widthPt: Int, heightPt: Int, pageBitmap: Bitmap?) {
        page = index
        pageW = widthPt.toFloat()
        pageH = heightPt.toFloat()
        bitmap = pageBitmap
        userScaled = false
        select(null)
        fitToView()
        invalidate()
    }

    fun setBitmap(b: Bitmap?) { bitmap = b; invalidate() }

    private fun fitToView() {
        if (width == 0 || height == 0) return
        val s = min(width / pageW, height / pageH)
        matrix.reset()
        matrix.postScale(s, s)
        matrix.postTranslate((width - pageW * s) / 2, (height - pageH * s) / 2)
        matrix.invert(inverse)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (!userScaled) fitToView()
    }

    /** Центр видимой части страницы — сюда вставляются картинки и подпись. */
    fun visibleCenter(): PointF = toPage(width / 2f, height / 2f)

    fun visibleWidthPt(): Float = min(pageW, toPage(width.toFloat(), 0f).x - toPage(0f, 0f).x)

    private fun scale(): Float { val v = FloatArray(9); matrix.getValues(v); return v[Matrix.MSCALE_X] }

    private fun toPage(x: Float, y: Float): PointF {
        val p = floatArrayOf(x, y)
        inverse.mapPoints(p)
        return PointF(p[0], p[1])
    }

    fun select(e: Edit?) {
        if (selected === e) return
        selected = e
        listener?.onSelectionChanged(e)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(matrix)
        val pageRect = RectF(0f, 0f, pageW, pageH)
        canvas.drawRect(pageRect, bgPaint)
        bitmap?.let { canvas.drawBitmap(it, null, pageRect, bmpPaint) }
        EditRenderer.draw(canvas, session, page)
        fixRect?.let { canvas.drawRect(it, fixPaint) }
        selected?.let { drawSelection(canvas, it) }
        canvas.restore()
    }

    private fun drawSelection(canvas: Canvas, e: Edit) {
        val s = scale()
        val b = e.bounds()
        b.inset(-4 * density / s, -4 * density / s)
        selPaint.strokeWidth = 1.5f * density / s
        selPaint.pathEffect = DashPathEffect(floatArrayOf(6 * density / s, 4 * density / s), 0f)
        canvas.drawRect(b, selPaint)
        if (e.resizable) canvas.drawCircle(b.right, b.bottom, 9 * density / s, handlePaint)
    }

    private fun hitTest(p: PointF): Edit? {
        val tol = 12 * density / scale()
        val candidates = session?.editsOn(page).orEmpty().reversed() +
            session?.existingOn(page).orEmpty().filter { !it.deleted }
        return candidates.firstOrNull { e ->
            val b = e.bounds(); b.inset(-tol, -tol); b.contains(p.x, p.y)
        }
    }

    private fun onHandle(p: PointF): Boolean {
        val e = selected ?: return false
        if (!e.resizable) return false
        val b = e.bounds()
        val s = scale()
        b.inset(-4 * density / s, -4 * density / s)
        return hypot(p.x - b.right, p.y - b.bottom) < 22 * density / s
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.TOOL
                downX = e.x; downY = e.y; moved = false
                toolDown(toPage(e.x, e.y))
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == Mode.TOOL) toolCancel()
                mode = Mode.PINCH
                pinchStart.set(matrix)
                pinchSpan = max(span(e), 1f)
                pinchFx = focusX(e); pinchFy = focusY(e)
            }
            MotionEvent.ACTION_MOVE -> when (mode) {
                Mode.TOOL -> {
                    if (hypot(e.x - downX, e.y - downY) > 8 * density) moved = true
                    toolMove(toPage(e.x, e.y))
                }
                Mode.PINCH -> if (e.pointerCount >= 2) {
                    val k = span(e) / pinchSpan
                    matrix.set(pinchStart)
                    matrix.postScale(k, k, pinchFx, pinchFy)
                    matrix.postTranslate(focusX(e) - pinchFx, focusY(e) - pinchFy)
                    limitScale()
                    matrix.invert(inverse)
                    userScaled = true
                    invalidate()
                }
                Mode.NONE -> {}
            }
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.TOOL) toolUp(toPage(e.x, e.y))
                mode = Mode.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.TOOL) toolCancel()
                mode = Mode.NONE
            }
        }
        return true
    }

    private fun limitScale() {
        val fit = min(width / pageW, height / pageH)
        val s = scale()
        val k = when {
            s < fit -> fit / s
            s > fit * 8 -> fit * 8 / s
            else -> 1f
        }
        if (k != 1f) matrix.postScale(k, k, width / 2f, height / 2f)
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun focusX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun focusY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2

    // --- инструменты ---

    private fun toolDown(p: PointF) {
        lastPage = p
        val s = session ?: return
        when (tool) {
            Tool.PEN, Tool.MARKER -> {
                val marker = tool == Tool.MARKER
                val ink = InkEdit(page, if (marker) markerColor else penColor,
                    if (marker) markerWidth else penWidth, marker)
                ink.points.add(p)
                currentInk = ink
                s.edits.add(ink) // в стек отмены попадёт по окончании штриха
                invalidate()
            }
            Tool.FIX_TEXT -> fixRect = RectF(p.x, p.y, p.x, p.y)
            Tool.MOVE -> {
                resizing = onHandle(p)
                val hit = if (resizing) selected else hitTest(p)
                tapOnSelected = hit != null && hit === selected
                if (!resizing) select(hit)
                dragStart = selected?.snapshot()
            }
            Tool.TEXT -> {}
        }
    }

    private fun toolMove(p: PointF) {
        when (tool) {
            Tool.PEN, Tool.MARKER -> currentInk?.let { ink ->
                val last = ink.points.last()
                if (hypot(p.x - last.x, p.y - last.y) > 0.6f / max(scale(), 0.1f) * density) ink.points.add(p)
            }
            Tool.FIX_TEXT -> fixRect?.let { r ->
                r.set(min(downPage().x, p.x), min(downPage().y, p.y), max(downPage().x, p.x), max(downPage().y, p.y))
            }
            Tool.MOVE -> {
                val sel = selected ?: return
                val start = dragStart ?: return
                if (resizing) {
                    sel.resizeTo(start, p.x, p.y)
                } else if (moved) {
                    sel.offset(p.x - lastPage.x, p.y - lastPage.y)
                }
            }
            Tool.TEXT -> {}
        }
        lastPage = p
        invalidate()
    }

    private fun downPage() = toPage(downX, downY)

    private fun toolUp(p: PointF) {
        val s = session ?: return
        when (tool) {
            Tool.PEN, Tool.MARKER -> currentInk?.let { ink ->
                s.edits.remove(ink)
                s.add(ink)
                currentInk = null
                listener?.onChanged()
            }
            Tool.FIX_TEXT -> {
                val r = fixRect
                fixRect = null
                if (r != null && r.width() > 3f && r.height() > 3f) listener?.onFixTextRequest(page, r)
            }
            Tool.TEXT -> if (!moved) {
                val hit = hitTest(p) as? TextEdit
                listener?.onTextRequest(page, hit?.x ?: p.x, hit?.y ?: p.y, hit)
            }
            Tool.MOVE -> {
                val sel = selected
                val start = dragStart
                if (sel != null && start != null && (moved || resizing)) {
                    s.recordChange(sel, start)
                    listener?.onChanged()
                } else if (sel is TextEdit && tapOnSelected && !moved && !resizing) {
                    // тап по уже выбранному тексту — редактировать
                    listener?.onTextRequest(page, sel.x, sel.y, sel)
                }
                resizing = false
                dragStart = null
            }
        }
        invalidate()
    }

    private fun toolCancel() {
        currentInk?.let { session?.edits?.remove(it) }
        currentInk = null
        fixRect = null
        selected?.let { sel -> dragStart?.let { sel.restore(it) } }
        dragStart = null
        resizing = false
        invalidate()
    }
}
