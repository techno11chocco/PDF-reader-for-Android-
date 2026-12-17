package com.example.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.max

class PasswordProtectedException : Exception()

/**
 * Обёртка над системным PdfRenderer. Рендерер не потокобезопасен,
 * поэтому все операции идут через один фоновый поток.
 */
class PdfDocument private constructor(
    private val pfd: ParcelFileDescriptor,
    private val tempFile: File?
) : Closeable {

    private val renderer = PdfRenderer(pfd)
    val pageCount: Int = renderer.pageCount

    /** Размеры страниц в пунктах — чтобы заранее знать высоту и не было «прыжков» при прокрутке. */
    val pageSizes: List<Pair<Int, Int>> = List(pageCount) { i ->
        val page = renderer.openPage(i)
        try { Pair(max(page.width, 1), max(page.height, 1)) } finally { page.close() }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    @Volatile private var closed = false

    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 4).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
    }

    fun cached(index: Int): Bitmap? = cache.get(index)

    // Миниатюры страниц — свой маленький кэш, чтобы не вытеснять страницы в полном размере
    private val thumbs = object : LruCache<Int, Bitmap>(16 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount / 1024
    }

    fun cachedThumb(index: Int): Bitmap? = thumbs.get(index)

    suspend fun renderThumb(index: Int, width: Int): Bitmap? = withContext(dispatcher) {
        if (closed) return@withContext null
        thumbs.get(index)?.let { return@withContext it }
        val page = renderer.openPage(index)
        try {
            val w = max(width, 1)
            val h = max((w.toLong() * page.height / max(page.width, 1)).toInt(), 1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            thumbs.put(index, bmp)
            bmp
        } finally {
            page.close()
        }
    }

    suspend fun render(index: Int, width: Int): Bitmap? = withContext(dispatcher) {
        if (closed) return@withContext null
        cache.get(index)?.let { return@withContext it }
        val page = renderer.openPage(index)
        try {
            var w = width
            var h = (w.toLong() * page.height / max(page.width, 1)).toInt()
            // Защита от гигантских страниц (чертежи, плакаты): не больше ~12 Мп
            val maxPixels = 12_000_000L
            if (w.toLong() * h > maxPixels) {
                val k = Math.sqrt(maxPixels.toDouble() / (w.toLong() * h))
                w = (w * k).toInt(); h = (h * k).toInt()
            }
            val bmp = Bitmap.createBitmap(max(w, 1), max(h, 1), Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            cache.put(index, bmp)
            bmp
        } finally {
            page.close()
        }
    }

    /**
     * Рисует страницу для печати в картинку ровно w×h точек (вписывая по центру).
     * Возвращает картинку и матрицу «пункты страницы → точки», чтобы поверх можно было дорисовать правки.
     */
    suspend fun renderForPrint(
        index: Int, w: Int, h: Int, rotate: Boolean, region: android.graphics.RectF? = null
    ): Pair<Bitmap, android.graphics.Matrix>? =
        withContext(dispatcher) {
            if (closed) return@withContext null
            val page = renderer.openPage(index)
            try {
                // region — выделенная область страницы в пунктах; без неё печатается вся страница
                val area = region ?: android.graphics.RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())
                val pw = area.width()
                val ph = area.height()
                val cw = if (rotate) ph else pw
                val ch = if (rotate) pw else ph
                val m = android.graphics.Matrix()
                m.postTranslate(-area.left, -area.top)
                if (rotate) { m.postRotate(90f); m.postTranslate(ph, 0f) }
                val k = kotlin.math.min(w / cw, h / ch)
                m.postScale(k, k)
                m.postTranslate((w - cw * k) / 2, (h - ch * k) / 2)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                Pair(bmp, m)
            } finally {
                page.close()
            }
        }

    override fun close() {
        if (closed) return
        closed = true
        cache.evictAll()
        thumbs.evictAll()
        executor.execute {
            try { renderer.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
            tempFile?.delete()
        }
        executor.shutdown()
    }

    companion object {
        private fun create(pfd: ParcelFileDescriptor, temp: File?): PdfDocument =
            try { PdfDocument(pfd, temp) } catch (e: Exception) { pfd.close(); throw e }

        /** Блокирующий вызов — запускать не в главном потоке. */
        fun open(context: Context, uri: Uri): PdfDocument {
            val cr = context.contentResolver

            // 1. Пробуем открыть напрямую (файлы, большинство провайдеров)
            val direct = try { cr.openFileDescriptor(uri, "r") } catch (e: FileNotFoundException) { null }
            if (direct != null) {
                try {
                    return create(direct, null)
                } catch (e: SecurityException) {
                    throw PasswordProtectedException()
                } catch (e: IOException) {
                    // не поддерживает seek (почта, мессенджеры) — копируем во временный файл
                } catch (e: IllegalArgumentException) {
                }
            }

            // 2. Копия во временный файл
            context.cacheDir.listFiles { f -> f.name.startsWith("pdf_") }?.forEach { it.delete() }
            val temp = File(context.cacheDir, "pdf_${System.nanoTime()}.pdf")
            val input = cr.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
            input.use { i -> temp.outputStream().use { o -> i.copyTo(o) } }
            val pfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                return create(pfd, temp)
            } catch (e: SecurityException) {
                temp.delete(); throw PasswordProtectedException()
            } catch (e: Exception) {
                temp.delete(); throw e
            }
        }
    }
}
