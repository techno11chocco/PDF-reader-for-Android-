package com.example.pdfreader

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.math.min

/** Настройки печати этикеток (TSPL, 203 dpi — Xprinter XP-420B и совместимые). */
data class LabelSettings(
    val widthMm: Int = 100,
    val heightMm: Int = 150,
    val media: Media = Media.GAP,
    val density: Int = 8,
    val copies: Int = 1,
    val dither: Boolean = false,
    val rotate180: Boolean = false,
    val invert: Boolean = false,
    val shiftXmm: Int = 0,
    val shiftYmm: Int = 0
) {
    enum class Media { GAP, CONTINUOUS, BLACK_MARK }

    val widthDots get() = min(widthMm * DOTS_PER_MM, MAX_WIDTH_DOTS)
    val heightDots get() = heightMm * DOTS_PER_MM

    companion object {
        const val DOTS_PER_MM = 8          // 203 dpi
        const val MAX_WIDTH_DOTS = 864     // 108 мм — ширина головки XP-420B
    }
}

object Tspl {
    private fun cmd(s: String) = (s + "\r\n").toByteArray(Charsets.US_ASCII)

    fun header(s: LabelSettings): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(cmd("SIZE ${s.widthMm} mm,${s.heightMm} mm"))
        out.write(cmd(when (s.media) {
            LabelSettings.Media.GAP -> "GAP 2 mm,0 mm"
            LabelSettings.Media.CONTINUOUS -> "GAP 0 mm,0 mm"
            LabelSettings.Media.BLACK_MARK -> "BLINE 2 mm,0 mm"
        }))
        out.write(cmd("DIRECTION ${if (s.rotate180) 1 else 0},0"))
        out.write(cmd("REFERENCE ${s.shiftXmm * LabelSettings.DOTS_PER_MM},${s.shiftYmm * LabelSettings.DOTS_PER_MM}"))
        out.write(cmd("DENSITY ${s.density.coerceIn(0, 15)}"))
        out.write(cmd("SET TEAR ON"))
        return out.toByteArray()
    }

    /** Одна этикетка: картинка во всю ширину + команда печати. */
    fun label(bmp: Bitmap, s: LabelSettings): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val wb = (w + 7) / 8
        val mono = toMono(bmp, s.dither, s.invert)
        val out = ByteArrayOutputStream(mono.size + 64)
        out.write(cmd("CLS"))
        out.write("BITMAP 0,0,$wb,$h,0,".toByteArray(Charsets.US_ASCII))
        out.write(mono)
        out.write(cmd(""))
        out.write(cmd("PRINT 1,${s.copies.coerceIn(1, 999)}"))
        return out.toByteArray()
    }

    /**
     * Какие точки термоголовка прожжёт (true = чёрная).
     * Порог 150 из 255; со сглаживанием — Флойд–Стейнберг для фото и полутонов.
     */
    fun monoMask(bmp: Bitmap, dither: Boolean): BooleanArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val lum = FloatArray(w * h) { i ->
            val c = px[i]
            val a = Color.alpha(c) / 255f
            val l = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
            l * a + 255f * (1 - a)
        }
        val mask = BooleanArray(w * h)
        val threshold = 150f
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val old = lum[i]
                val black = old < threshold
                if (dither) {
                    val err = old - if (black) 0f else 255f
                    if (x + 1 < w) lum[i + 1] += err * 7 / 16
                    if (y + 1 < h) {
                        if (x > 0) lum[i + w - 1] += err * 3 / 16
                        lum[i + w] += err * 5 / 16
                        if (x + 1 < w) lum[i + w + 1] += err * 1 / 16
                    }
                }
                mask[i] = black
            }
        }
        return mask
    }

    /** 1 бит на точку, старший бит слева. В TSPL 0 = печать (чёрный), 1 = белый. */
    private fun toMono(bmp: Bitmap, dither: Boolean, invert: Boolean): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val wb = (w + 7) / 8
        val mask = monoMask(bmp, dither)
        val out = ByteArray(wb * h) { 0xFF.toByte() }
        for (y in 0 until h) for (x in 0 until w) {
            if (mask[y * w + x] != invert) {
                val bi = y * wb + x / 8
                out[bi] = (out[bi].toInt() and (0x80 ushr (x % 8)).inv()).toByte()
            }
        }
        return out
    }

    /** Картинка «как напечатает принтер»: только чёрные и белые точки. */
    fun previewBitmap(bmp: Bitmap, dither: Boolean): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val mask = monoMask(bmp, dither)
        val px = IntArray(w * h) { if (mask[it]) 0xFF1A1A1A.toInt() else Color.WHITE }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}

object BluetoothPrinter {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    /** Подключение к принтеру по Bluetooth (классический SPP), с запасными способами. */
    @SuppressLint("MissingPermission")
    fun connect(adapter: BluetoothAdapter, device: BluetoothDevice): BluetoothSocket {
        try { adapter.cancelDiscovery() } catch (_: SecurityException) {}
        val attempts = listOf<() -> BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            {
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as BluetoothSocket
            }
        )
        var last: Exception? = null
        for (make in attempts) {
            var socket: BluetoothSocket? = null
            try {
                socket = make()
                socket.connect()
                return socket
            } catch (e: Exception) {
                last = e
                try { socket?.close() } catch (_: IOException) {}
            }
        }
        throw IOException(tr("Не удалось подключиться к принтеру: ", "Could not connect to the printer: ") + (last?.message ?: tr("нет ответа", "no response")))
    }

    fun write(out: OutputStream, data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val n = min(4096, data.size - off)
            out.write(data, off, n)
            off += n
        }
        out.flush()
    }
}

/** «1-3,5» → [0,1,2,4]; пусто — все страницы. */
fun parsePages(text: String, count: Int): List<Int> {
    val t = text.trim()
    if (t.isEmpty()) return (0 until count).toList()
    val result = LinkedHashSet<Int>()
    for (part in t.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
        val range = part.split('-', '–')
        val a = range[0].trim().toIntOrNull() ?: continue
        val b = if (range.size > 1) range[1].trim().toIntOrNull() ?: a else a
        for (p in min(a, b)..maxOf(a, b)) if (p in 1..count) result += p - 1
    }
    return result.toList()
}
