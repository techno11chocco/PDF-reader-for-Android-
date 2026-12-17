package com.example.pdfreader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.max

/** Поле, в котором пальцем рисуют подпись. */
class SignatureView(context: Context) : View(context) {
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(15, 30, 110)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val line = Paint().apply { color = Color.LTGRAY; strokeWidth = resources.displayMetrics.density }
    var isEmpty = true
        private set

    init { setBackgroundColor(Color.WHITE) }

    fun clear() { path.reset(); isEmpty = true; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val y = height * 0.75f
        canvas.drawLine(width * 0.08f, y, width * 0.92f, y, line)
        canvas.drawPath(path, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { path.moveTo(e.x, e.y); path.lineTo(e.x + 0.1f, e.y); isEmpty = false }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.historySize) path.lineTo(e.getHistoricalX(i), e.getHistoricalY(i))
                path.lineTo(e.x, e.y)
            }
        }
        invalidate()
        return true
    }

    /** Подпись на прозрачном фоне, обрезанная по краям. */
    fun export(): Bitmap? {
        if (isEmpty) return null
        val b = RectF()
        path.computeBounds(b, true)
        val pad = paint.strokeWidth * 2
        b.inset(-pad, -pad)
        val w = max(b.width().toInt(), 1)
        val h = max(b.height().toInt(), 1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(-b.left, -b.top)
        c.drawPath(path, paint)
        return bmp
    }
}

object BitmapStore {
    private fun signatureFile(context: Context) = File(context.filesDir, "signature.png")

    fun loadSignature(context: Context): Bitmap? =
        signatureFile(context).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    fun saveSignature(context: Context, bmp: Bitmap) {
        signatureFile(context).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Загружает картинку с учётом поворота, уменьшая до maxSide по большей стороне. */
    fun loadImage(context: Context, uri: Uri, maxSide: Int = 2000): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val s = max(info.size.width, info.size.height)
                if (s > maxSide) {
                    val k = maxSide.toFloat() / s
                    decoder.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (max(opts.outWidth, opts.outHeight) / sample > maxSide) sample *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
        }
    } catch (_: Exception) {
        null
    }
}
