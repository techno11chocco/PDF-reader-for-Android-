package com.example.pdfreader

import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Текст одной страницы: строка и рамка каждого символа (null — пробел или перевод строки). */
class PageText(val text: String, val boxes: List<RectF?>)

/** Найденное совпадение: страница и рамки (по одной на строку, если слово перенеслось). */
class SearchHit(val page: Int, val rects: List<RectF>)

/** Достаёт текст с координатами со всех страниц. Координаты — пункты от левого верхнего угла страницы. */
fun extractText(doc: PDDocument, isCancelled: () -> Boolean = { false }): List<PageText> {
    val result = ArrayList<PageText>(doc.numberOfPages)
    for (i in 0 until doc.numberOfPages) {
        if (isCancelled()) break
        val sb = StringBuilder()
        val boxes = ArrayList<RectF?>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: List<TextPosition>) {
                for (p in textPositions) {
                    val u = p.unicode ?: continue
                    val h = max(p.heightDir, 1f)
                    val r = RectF(p.xDirAdj, p.yDirAdj - h, p.xDirAdj + p.widthDirAdj, p.yDirAdj + h * 0.2f)
                    for (ch in u) { sb.append(ch); boxes.add(r) }
                }
            }
            override fun writeWordSeparator() { sb.append(' '); boxes.add(null) }
            override fun writeLineSeparator() { sb.append(' '); boxes.add(null) }
        }
        stripper.sortByPosition = true
        stripper.startPage = i + 1
        stripper.endPage = i + 1
        try { stripper.getText(doc) } catch (_: Exception) { }
        result += PageText(sb.toString(), boxes)
    }
    return result
}

private fun norm(c: Char): Char {
    val l = c.lowercaseChar()
    return when (l) {
        'ё' -> 'е'
        '\u00A0', '\t' -> ' '
        else -> l
    }
}

/** Поиск без учёта регистра (и «ё» = «е»); несколько пробелов подряд считаются одним. */
fun searchText(pages: List<PageText>, query: String): List<SearchHit> {
    val q = query.trim().map(::norm).joinToString("").replace(Regex(" +"), " ")
    if (q.isEmpty()) return emptyList()
    val hits = ArrayList<SearchHit>()
    for ((pi, page) in pages.withIndex()) {
        // нормализованный текст и соответствие его символов исходным индексам
        val chars = StringBuilder()
        val map = ArrayList<Int>()
        var lastSpace = false
        for ((i, c) in page.text.withIndex()) {
            val n = norm(c)
            if (n == ' ') { if (lastSpace) continue; lastSpace = true } else lastSpace = false
            chars.append(n); map.add(i)
        }
        val t = chars.toString()
        var from = 0
        while (true) {
            val at = t.indexOf(q, from)
            if (at < 0) break
            val rects = mergeByLine((at until at + q.length).mapNotNull { page.boxes.getOrNull(map[it]) })
            if (rects.isNotEmpty()) hits += SearchHit(pi, rects)
            from = at + max(q.length, 1)
        }
    }
    return hits
}

/** Склеивает рамки символов, стоящих на одной строке, в одну. */
private fun mergeByLine(boxes: List<RectF>): List<RectF> {
    val out = ArrayList<RectF>()
    for (b in boxes) {
        val last = out.lastOrNull()
        if (last != null && abs(last.centerY() - b.centerY()) < max(last.height(), b.height()) * 0.5f) {
            last.set(min(last.left, b.left), min(last.top, b.top), max(last.right, b.right), max(last.bottom, b.bottom))
        } else out += RectF(b)
    }
    return out
}

/** Пункт оглавления: заголовок, глубина вложенности и страница (или null, если её не найти). */
class OutlineEntry(val title: String, val depth: Int, val page: Int?)

fun readOutline(doc: PDDocument): List<OutlineEntry> {
    val root = doc.documentCatalog.documentOutline ?: return emptyList()
    val out = ArrayList<OutlineEntry>()
    fun walk(node: PDOutlineNode, depth: Int) {
        for (item in node.children()) {
            if (out.size > 2000 || depth > 12) return
            val page = try { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) }?.takeIf { it >= 0 } } catch (_: Exception) { null }
            out += OutlineEntry(item.title?.trim().orEmpty().ifEmpty { "—" }, depth, page)
            walk(item, depth + 1)
        }
    }
    try { walk(root, 0) } catch (_: Exception) { }
    return out
}
