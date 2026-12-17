package com.example.pdfreader

import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination

/** Ссылка на странице: либо адрес в интернете, либо переход на страницу документа. */
class PdfLink(val rect: RectF, val uri: String?, val page: Int?)

/** Все ссылки документа по страницам. Координаты — пункты от левого верхнего угла страницы. */
fun readLinks(doc: PDDocument): List<List<PdfLink>> {
    val catalog = doc.documentCatalog
    fun pageOf(dest: PDDestination?): Int? = try {
        when (dest) {
            is PDPageDestination -> dest.retrievePageNumber().takeIf { it >= 0 }
            is PDNamedDestination -> catalog.findNamedDestinationPage(dest)?.retrievePageNumber()?.takeIf { it >= 0 }
            else -> null
        }
    } catch (_: Exception) { null }

    return List(doc.numberOfPages) { i ->
        try {
            val page = doc.getPage(i)
            val cb = page.cropBox
            page.annotations.filterIsInstance<PDAnnotationLink>().mapNotNull { a ->
                val r = a.rectangle ?: return@mapNotNull null
                val action = try { a.action } catch (_: Exception) { null }
                val uri = (action as? PDActionURI)?.uri?.trim()?.takeIf { it.isNotEmpty() }
                val target = when {
                    uri != null -> null
                    action is PDActionGoTo -> pageOf(try { action.destination } catch (_: Exception) { null })
                    else -> pageOf(try { a.destination } catch (_: Exception) { null })
                }
                if (uri == null && target == null) return@mapNotNull null
                val rect = RectF(
                    r.lowerLeftX - cb.lowerLeftX, cb.upperRightY - r.upperRightY,
                    r.upperRightX - cb.lowerLeftX, cb.upperRightY - r.lowerLeftY
                )
                rect.sort()
                PdfLink(rect, uri, target)
            }.distinctBy { Triple(it.rect, it.uri, it.page) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
