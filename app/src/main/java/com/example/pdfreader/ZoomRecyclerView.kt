package com.example.pdfreader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * RecyclerView с масштабированием: щипок двумя пальцами, двойной тап,
 * панорамирование при увеличении.
 */
class ZoomRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : RecyclerView(context, attrs) {

    /** Одиночный тап в координатах содержимого (как если бы зума не было). */
    var onTap: ((Float, Float) -> Unit)? = null

    private var scale = 1f
    private var tx = 0f
    private var ty = 0f
    private val maxScale = 5f

    private var zoomGesture = false
    private var lastX = 0f
    private var lastY = 0f
    private var scrollRemainder = 0f
    private var velocityTracker: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                applyScale(scale * d.scaleFactor, d.focusX, d.focusY)
                return true
            }
        })

    private val gestureDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // экранная точка → точка содержимого (с учётом зума)
                onTap?.invoke((e.x - tx) / scale, (e.y - ty) / scale)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                animateScale(if (scale > 1.1f) 1f else 2.5f, e.x, e.y)
                return true
            }
        })

    fun resetZoom() {
        animator?.cancel()
        scale = 1f; tx = 0f; ty = 0f
        invalidate()
    }

    private fun applyScale(newScale: Float, fx: Float, fy: Float) {
        val s = newScale.coerceIn(1f, maxScale)
        val f = s / scale
        tx = fx - (fx - tx) * f
        ty = fy - (fy - ty) * f
        scale = s
        clamp()
        invalidate()
    }

    private fun animateScale(target: Float, fx: Float, fy: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(scale, target).apply {
            duration = 200
            addUpdateListener { applyScale(it.animatedValue as Float, fx, fy) }
            start()
        }
    }

    private fun clamp() {
        tx = tx.coerceIn(width - width * scale, 0f)
        ty = ty.coerceIn(height - height * scale, 0f)
    }

    private fun pan(dx: Float, dy: Float) {
        tx = (tx + dx).coerceIn(width - width * scale, 0f)
        val wanted = ty + dy
        ty = wanted.coerceIn(height - height * scale, 0f)
        val rest = wanted - ty
        if (rest != 0f) {
            // остаток движения по вертикали — прокрутка документа
            scrollRemainder += -rest / scale
            val step = scrollRemainder.toInt()
            scrollRemainder -= step
            if (step != 0) scrollBy(0, step)
        }
        invalidate()
    }

    private fun focus(e: MotionEvent): Pair<Float, Float> {
        val skip = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) {
            if (i == skip) continue
            sx += e.getX(i); sy += e.getY(i); n++
        }
        return if (n == 0) Pair(e.x, e.y) else Pair(sx / n, sy / n)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        gestureDetector.onTouchEvent(e)

        // Без зума — обычная прокрутка RecyclerView
        if (!zoomGesture && scale <= 1f && !scaleDetector.isInProgress) {
            return super.onTouchEvent(e)
        }

        if (!zoomGesture) {
            zoomGesture = true
            val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
            super.onTouchEvent(cancel)
            cancel.recycle()
            val (fx, fy) = focus(e)
            lastX = fx; lastY = fy
            velocityTracker?.recycle()
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(e)

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> stopScroll()
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                val (fx, fy) = focus(e)
                lastX = fx; lastY = fy
            }
            MotionEvent.ACTION_MOVE -> {
                val (fx, fy) = focus(e)
                pan(fx - lastX, fy - lastY)
                lastX = fx; lastY = fy
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.let { vt ->
                    vt.computeCurrentVelocity(1000)
                    val vy = vt.yVelocity
                    if (scale > 1f && abs(vy) > 500) fling(0, (-vy / scale).toInt())
                }
                endGesture()
            }
            MotionEvent.ACTION_CANCEL -> endGesture()
        }
        return true
    }

    private fun endGesture() {
        zoomGesture = false
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clamp()
    }

    override fun dispatchDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        super.dispatchDraw(canvas)
        canvas.restore()
    }
}
