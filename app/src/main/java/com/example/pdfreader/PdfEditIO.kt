package com.example.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.util.Matrix
import java.io.OutputStream
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min

// ---------------------------------------------------------------------------
// Поиск картинок на странице
// ---------------------------------------------------------------------------

private class ImageFinder : PDFStreamEngine() {
    class Found(val doIndex: Int, val name: COSName, val ctm: Matrix)

    val found = ArrayList<Found>()
    private var doIndex = 0

    init {
        addOperator(Concatenate())
        addOperator(Save())
        addOperator(Restore())
    }

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        // Считаем только операторы Do самой страницы (не вложенных форм)
        if (operator.name == "Do" && isTopLevel()) {
            val name = operands.firstOrNull() as? COSName
            if (name != null && resources?.isImageXObject(name) == true) {
                found += Found(doIndex, name, graphicsState.currentTransformationMatrix.clone())
            }
            doIndex++
        }
        super.processOperator(operator, operands)
    }

    // Операторы форм мы не разбираем (нет DrawObject), так что все Do — верхнего уровня
    private fun isTopLevel() = true
}

private fun ctmArray(m: Matrix) = doubleArrayOf(
    m.scaleX.toDouble(), m.shearY.toDouble(), m.shearX.toDouble(),
    m.scaleY.toDouble(), m.translateX.toDouble(), m.translateY.toDouble()
)

/** Рамка картинки (единичный квадрат через CTM) в экранных координатах страницы. */
private fun imageRect(ctm: DoubleArray, page: PDPage): RectF {
    val cb = page.cropBox
    val xs = DoubleArray(4); val ys = DoubleArray(4)
    val corners = arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 1.0))
    corners.forEachIndexed { i, c ->
        xs[i] = ctm[0] * c[0] + ctm[2] * c[1] + ctm[4]
        ys[i] = ctm[1] * c[0] + ctm[3] * c[1] + ctm[5]
    }
    val left = xs.min() - cb.lowerLeftX
    val right = xs.max() - cb.lowerLeftX
    val top = cb.upperRightY - ys.max()
    val bottom = cb.upperRightY - ys.min()
    return RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
}

fun findExistingImages(doc: PDDocument, pageIndex: Int): List<ExistingImage> {
    val page = doc.getPage(pageIndex)
    val finder = ImageFinder()
    try { finder.processPage(page) } catch (_: Exception) { }
    val result = ArrayList<ExistingImage>()
    for (f in finder.found) {
        val ctm = ctmArray(f.ctm)
        val rect = imageRect(ctm, page)
        if (rect.width() < 4f || rect.height() < 4f) continue
        val preview = try {
            val x = page.resources.getXObject(f.name) as? PDImageXObject
            if (x == null) null else {
                val maxSide = max(x.width, x.height)
                var sub = 1
                while (maxSide / sub > 1200) sub *= 2
                x.getImage(null, sub)
            }
        } catch (_: Throwable) { null }
        result += ExistingImage(pageIndex, f.doIndex, ctm, rect, preview)
    }
    return result
}

// ---------------------------------------------------------------------------
// Аффинная арифметика (вектор-строка, как в PDF: p' = p × M)
// ---------------------------------------------------------------------------

private fun mul(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
    a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
    a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
    a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5]
)

private fun inv(m: DoubleArray): DoubleArray {
    val det = m[0] * m[3] - m[1] * m[2]
    val a = m[3] / det; val b = -m[1] / det; val c = -m[2] / det; val d = m[0] / det
    return doubleArrayOf(a, b, c, d, -(m[4] * a + m[5] * c), -(m[4] * b + m[5] * d))
}

// ---------------------------------------------------------------------------
// Сохранение
// ---------------------------------------------------------------------------

class PdfSaver(private val context: Context, private val doc: PDDocument, private val session: EditSession) {

    private var font: PDFont? = null
    private val images = IdentityHashMap<Bitmap, PDImageXObject>()

    private fun font(): PDFont = font ?: PDType0Font.load(doc, context.assets.open("Onest.ttf"), true).also { font = it }

    fun save(out: OutputStream) {
        applyForms()
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            val mods = session.existingOn(i).filter { it.modified }
            if (mods.isNotEmpty()) rewriteImages(page, mods)
            val edits = session.editsOn(i)
            if (edits.isNotEmpty()) drawEdits(page, edits)
        }
        doc.save(out)
    }

    private fun rewriteImages(page: PDPage, mods: List<ExistingImage>) {
        val byIndex = mods.associateBy { it.doIndex }
        val parser = PDFStreamParser(page)
        parser.parse()
        val tokens = parser.tokens
        val out = ArrayList<Any>(tokens.size + mods.size * 10)
        var doCount = 0
        for (t in tokens) {
            if (t is Operator && t.name == "Do") {
                val mod = byIndex[doCount++]
                if (mod != null) {
                    val nameToken = out.removeAt(out.size - 1) // операнд — имя картинки
                    if (!mod.deleted) {
                        val m = moveMatrix(mod, page)
                        out += Operator.getOperator("q")
                        m.forEach { out += COSFloat(it.toFloat()) }
                        out += Operator.getOperator("cm")
                        out += nameToken
                        out += t
                        out += Operator.getOperator("Q")
                    }
                    continue
                }
            }
            out += t
        }
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
        page.setContents(stream)
    }

    /** Матрица для cm, переносящая картинку из старой рамки в новую. */
    private fun moveMatrix(img: ExistingImage, page: PDPage): DoubleArray {
        val cb = page.cropBox
        fun pdfLeft(r: RectF) = cb.lowerLeftX + r.left.toDouble()
        fun pdfBottom(r: RectF) = cb.upperRightY - r.bottom.toDouble()
        val o = img.original; val n = img.rect
        val sx = n.width().toDouble() / max(o.width().toDouble(), 1e-6)
        val sy = n.height().toDouble() / max(o.height().toDouble(), 1e-6)
        val t = doubleArrayOf(sx, 0.0, 0.0, sy, pdfLeft(n) - pdfLeft(o) * sx, pdfBottom(n) - pdfBottom(o) * sy)
        // cm: CTM' = M × CTM, нужно CTM' = CTM × T  =>  M = CTM × T × CTM⁻¹
        return mul(mul(img.ctm, t), inv(img.ctm))
    }

    private fun drawEdits(page: PDPage, edits: List<Edit>) {
        val cb = page.cropBox
        fun px(x: Float) = cb.lowerLeftX + x
        fun py(y: Float) = cb.upperRightY - y

        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            for (e in edits) when (e) {
                is CoverEdit -> {
                    cs.setNonStrokingColor(r(e.color), g(e.color), b(e.color))
                    cs.addRect(px(e.rect.left), py(e.rect.bottom), e.rect.width(), e.rect.height())
                    cs.fill()
                }
                is InkEdit -> {
                    if (e.points.isEmpty()) continue
                    cs.saveGraphicsState()
                    if (e.marker) {
                        val gs = PDExtendedGraphicsState()
                        gs.setStrokingAlphaConstant(EditRenderer.MARKER_ALPHA)
                        cs.setGraphicsStateParameters(gs)
                    }
                    cs.setStrokingColor(r(e.color), g(e.color), b(e.color))
                    cs.setLineWidth(e.width)
                    cs.setLineCapStyle(1)
                    cs.setLineJoinStyle(1)
                    cs.moveTo(px(e.points[0].x), py(e.points[0].y))
                    if (e.points.size == 1) cs.lineTo(px(e.points[0].x) + 0.01f, py(e.points[0].y))
                    for (i in 1 until e.points.size) cs.lineTo(px(e.points[i].x), py(e.points[i].y))
                    cs.stroke()
                    cs.restoreGraphicsState()
                }
                is TextEdit -> {
                    val f = font()
                    cs.beginText()
                    cs.setFont(f, e.size)
                    cs.setNonStrokingColor(r(e.color), g(e.color), b(e.color))
                    e.lines.forEachIndexed { i, line ->
                        val baseline = e.y + i * e.size * EditRenderer.LINE_HEIGHT + e.size * EditRenderer.ascent
                        cs.setTextMatrix(Matrix.getTranslateInstance(px(e.x), py(baseline)))
                        cs.showText(safeText(f, line))
                    }
                    cs.endText()
                }
                is ImageEdit -> {
                    val x = images.getOrPut(e.bitmap) {
                        if (e.bitmap.hasAlpha()) LosslessFactory.createFromImage(doc, e.bitmap)
                        else JPEGFactory.createFromImage(doc, e.bitmap, 0.9f)
                    }
                    cs.drawImage(x, px(e.rect.left), py(e.rect.bottom), e.rect.width(), e.rect.height())
                }
                is ExistingImage -> {}
            }
        }
    }

    /** Символы, которых нет в шрифте (эмодзи и т.п.), заменяем на «?». */
    private fun safeText(f: PDFont, s: String): String {
        return try {
            f.encode(s); s
        } catch (_: Exception) {
            buildString {
                var i = 0
                while (i < s.length) {
                    val cp = s.codePointAt(i)
                    val ch = String(Character.toChars(cp))
                    append(try { f.encode(ch); ch } catch (_: Exception) { "?" })
                    i += Character.charCount(cp)
                }
            }
        }
    }

    private fun applyForms() {
        if (session.formValues.isEmpty()) return
        val form = doc.documentCatalog.acroForm ?: return
        var fontName: COSName? = null
        fun formFont(): COSName {
            fontName?.let { return it }
            val res = form.defaultResources ?: PDResources().also { form.defaultResources = it }
            val f = PDType0Font.load(doc, context.assets.open("Onest.ttf"), false)
            return res.add(f).also { fontName = it }
        }
        for ((name, value) in session.formValues) {
            val field = form.getField(name) ?: continue
            try {
                when (field) {
                    is PDTextField -> {
                        field.defaultAppearance = "/${formFont().name} 0 Tf 0 g"
                        field.value = value
                    }
                    is PDCheckBox -> if (value.isNotEmpty()) field.check() else field.unCheck()
                    is PDRadioButton -> field.value = value
                    is PDChoice -> field.setValue(value)
                }
            } catch (_: Exception) {
                form.setNeedAppearances(true)
            }
        }
    }

    private fun r(c: Int) = Color.red(c) / 255f
    private fun g(c: Int) = Color.green(c) / 255f
    private fun b(c: Int) = Color.blue(c) / 255f
}

// ---------------------------------------------------------------------------
// Формы
// ---------------------------------------------------------------------------

class FormField(
    val name: String,
    val label: String,
    val kind: Kind,
    val options: List<String>,
    val value: String
) {
    enum class Kind { TEXT, CHECKBOX, CHOICE }
}

fun readFormFields(doc: PDDocument): List<FormField> {
    val form = doc.documentCatalog.acroForm ?: return emptyList()
    val result = ArrayList<FormField>()
    for (f in form.fieldTree) {
        val name = f.fullyQualifiedName ?: continue
        val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: name
        when (f) {
            is PDTextField -> result += FormField(name, label, FormField.Kind.TEXT, emptyList(), f.value ?: "")
            is PDCheckBox -> result += FormField(name, label, FormField.Kind.CHECKBOX, emptyList(), if (f.isChecked) "1" else "")
            is PDRadioButton -> result += FormField(name, label, FormField.Kind.CHOICE, f.onValues.toList(), f.value ?: "")
            is PDChoice -> result += FormField(name, label, FormField.Kind.CHOICE, f.options, f.value.firstOrNull() ?: "")
        }
    }
    return result
}

/** Подгоняет картинку по размеру: не больше maxPt по большей стороне, центр в (cx, cy). */
fun placeBitmap(page: Int, bitmap: Bitmap, cx: Float, cy: Float, widthPt: Float): ImageEdit {
    val w = widthPt
    val h = w * bitmap.height / max(bitmap.width, 1)
    return ImageEdit(page, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), bitmap)
}

@Suppress("unused")
private fun clamp01(v: Float) = min(1f, max(0f, v))
