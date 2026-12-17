package com.example.pdfreader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Все координаты правок — в пунктах PDF относительно видимой области страницы,
 * начало в ЛЕВОМ ВЕРХНЕМ углу, ось Y вниз (как на экране).
 */
enum class Tool { MOVE, PEN, MARKER, TEXT, FIX_TEXT }

sealed class Edit(val page: Int) {
    abstract fun bounds(): RectF
    abstract fun offset(dx: Float, dy: Float)
    abstract fun snapshot(): Any
    abstract fun restore(s: Any)
    open val resizable: Boolean get() = false
    /** Растянуть так, чтобы правый нижний угол оказался в (x, y); start — снимок до начала жеста. */
    open fun resizeTo(start: Any, x: Float, y: Float) {}
}

class InkEdit(page: Int, val color: Int, val width: Float, val marker: Boolean) : Edit(page) {
    val points = ArrayList<PointF>()

    override fun bounds(): RectF {
        if (points.isEmpty()) return RectF()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (p in points) { l = min(l, p.x); t = min(t, p.y); r = max(r, p.x); b = max(b, p.y) }
        val h = width / 2
        return RectF(l - h, t - h, r + h, b + h)
    }

    override fun offset(dx: Float, dy: Float) { points.forEach { it.offset(dx, dy) } }
    override fun snapshot(): Any = points.map { PointF(it.x, it.y) }
    @Suppress("UNCHECKED_CAST")
    override fun restore(s: Any) { points.clear(); (s as List<PointF>).forEach { points.add(PointF(it.x, it.y)) } }
}

class TextEdit(page: Int, var x: Float, var y: Float, var text: String, var size: Float, var color: Int) : Edit(page) {
    val lines: List<String> get() = text.split('\n')

    override fun bounds(): RectF {
        val w = lines.maxOf { EditRenderer.measure(it, size) }
        val h = lines.size * size * EditRenderer.LINE_HEIGHT
        return RectF(x, y, x + max(w, size / 2), y + h)
    }

    override fun offset(dx: Float, dy: Float) { x += dx; y += dy }
    override fun snapshot(): Any = floatArrayOf(x, y, size)
    override fun restore(s: Any) { val a = s as FloatArray; x = a[0]; y = a[1]; size = a[2] }
    override val resizable get() = true

    override fun resizeTo(start: Any, x: Float, y: Float) {
        val a = start as FloatArray
        restore(a)
        val b = bounds()
        if (b.height() <= 0f) return
        val k = ((y - b.top) / b.height()).coerceIn(0.2f, 10f)
        size = (a[2] * k).coerceIn(4f, 200f)
    }
}

/** Белая «замазка» поверх старого текста (для исправления). */
class CoverEdit(page: Int, val rect: RectF, val color: Int = Color.WHITE) : Edit(page) {
    override fun bounds() = RectF(rect)
    override fun offset(dx: Float, dy: Float) = rect.offset(dx, dy)
    override fun snapshot(): Any = RectF(rect)
    override fun restore(s: Any) = rect.set(s as RectF)
    override val resizable get() = true
    override fun resizeTo(start: Any, x: Float, y: Float) {
        val r = start as RectF
        rect.set(r.left, r.top, max(x, r.left + 4f), max(y, r.top + 4f))
    }
}

/** Добавленная картинка или подпись. */
class ImageEdit(page: Int, val rect: RectF, val bitmap: Bitmap) : Edit(page) {
    override fun bounds() = RectF(rect)
    override fun offset(dx: Float, dy: Float) = rect.offset(dx, dy)
    override fun snapshot(): Any = RectF(rect)
    override fun restore(s: Any) = rect.set(s as RectF)
    override val resizable get() = true
    override fun resizeTo(start: Any, x: Float, y: Float) = resizeKeepingAspect(rect, start as RectF, x)
}

/** Картинка, которая уже была в PDF: её можно сдвинуть, растянуть или удалить. */
class ExistingImage(
    page: Int,
    val doIndex: Int,          // номер оператора Do в содержимом страницы
    val ctm: DoubleArray,      // матрица на момент отрисовки (a b c d e f)
    val original: RectF,       // исходное место (экранные координаты страницы)
    val preview: Bitmap?
) : Edit(page) {
    val rect = RectF(original)
    var deleted = false
    val modified get() = deleted || rect != original

    override fun bounds() = RectF(rect)
    override fun offset(dx: Float, dy: Float) = rect.offset(dx, dy)
    override fun snapshot(): Any = Pair(RectF(rect), deleted)
    @Suppress("UNCHECKED_CAST")
    override fun restore(s: Any) { val p = s as Pair<RectF, Boolean>; rect.set(p.first); deleted = p.second }
    override val resizable get() = true
    override fun resizeTo(start: Any, x: Float, y: Float) {
        @Suppress("UNCHECKED_CAST")
        resizeKeepingAspect(rect, (start as Pair<RectF, Boolean>).first, x)
    }
}

private fun resizeKeepingAspect(rect: RectF, start: RectF, x: Float) {
    val aspect = if (start.width() > 0f) start.height() / start.width() else 1f
    val w = max(x - start.left, 8f)
    rect.set(start.left, start.top, start.left + w, start.top + w * aspect)
}

/** Все несохранённые изменения открытого документа. */
class EditSession(val pageSizes: List<Pair<Int, Int>>) {
    val edits = ArrayList<Edit>()
    val existing = HashMap<Int, List<ExistingImage>>()
    val formValues = LinkedHashMap<String, String>()
    private val undoStack = ArrayList<() -> Unit>()
    var dirty = false
        private set

    fun add(e: Edit) {
        edits.add(e)
        pushUndo { edits.remove(e) }
    }

    fun remove(e: Edit) {
        if (e is ExistingImage) {
            val s = e.snapshot()
            e.deleted = true
            pushUndo { e.restore(s) }
        } else {
            val i = edits.indexOf(e)
            if (i < 0) return
            edits.removeAt(i)
            pushUndo { edits.add(i.coerceAtMost(edits.size), e) }
        }
    }

    fun recordChange(e: Edit, before: Any) = pushUndo { e.restore(before) }
    fun recordFormChange() { dirty = true }

    fun pushUndo(action: () -> Unit) { undoStack.add(action); dirty = true }
    val canUndo get() = undoStack.isNotEmpty()
    fun undo() { if (undoStack.isNotEmpty()) undoStack.removeAt(undoStack.size - 1).invoke() }

    fun editsOn(page: Int) = edits.filter { it.page == page }
    fun existingOn(page: Int) = existing[page].orEmpty()

    val hasChanges: Boolean
        get() = edits.isNotEmpty() || formValues.isNotEmpty() ||
            existing.values.any { list -> list.any { it.modified } }
}
