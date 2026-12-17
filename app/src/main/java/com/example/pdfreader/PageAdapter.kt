package com.example.pdfreader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min

/** Страница в списке: картинка + несохранённые правки поверх неё. */
class PageView(context: Context) : androidx.appcompat.widget.AppCompatImageView(context) {
    var pageIndex = 0
    var pageWidthPt = 1f
    var session: EditSession? = null
    var links: List<PdfLink> = emptyList()
    /** Совпадения поиска на этой странице и текущее (оно ярче). */
    var hits: List<RectF> = emptyList()
    var currentHit: List<RectF> = emptyList()
    private val hitPaint = android.graphics.Paint().apply { color = android.graphics.Color.argb(90, 255, 214, 0) }
    private val currentPaint = android.graphics.Paint().apply { color = android.graphics.Color.argb(130, 255, 120, 0) }
    private val linkPaint = android.graphics.Paint().apply { color = android.graphics.Color.argb(28, 33, 150, 243) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (links.isNotEmpty()) {
            // лёгкая подсветка мест, по которым можно нажать
            canvas.save()
            val k = width / pageWidthPt
            canvas.scale(k, k)
            for (l in links) canvas.drawRect(l.rect, linkPaint)
            canvas.restore()
        }
        if (hits.isNotEmpty() || currentHit.isNotEmpty()) {
            canvas.save()
            val k = width / pageWidthPt
            canvas.scale(k, k)
            for (r in hits) canvas.drawRect(r, hitPaint)
            for (r in currentHit) canvas.drawRect(r, currentPaint)
            canvas.restore()
        }
        val s = session ?: return
        if (s.edits.none { it.page == pageIndex } && s.existingOn(pageIndex).none { it.modified }) return
        canvas.save()
        val k = width / pageWidthPt
        canvas.scale(k, k)
        EditRenderer.draw(canvas, s, pageIndex)
        canvas.restore()
    }
}

class PageAdapter(
    private val doc: PdfDocument,
    private val scope: CoroutineScope,
    private val session: () -> EditSession?,
    private val links: () -> List<List<PdfLink>>? = { null },
    private val search: () -> SearchState? = { null }
) : RecyclerView.Adapter<PageAdapter.Holder>() {

    // Ширину берём у самого списка в момент показа страниц,
    // а не заранее — раньше из-за этого при открытии из Telegram был серый экран
    private var recycler: RecyclerView? = null
    private var pageWidth = 0
    private var renderWidth = 0

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { recycler = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { recycler = null }

    private fun ensureWidth(fallback: Int) {
        if (pageWidth > 0) return
        val w = recycler?.width ?: 0
        pageWidth = if (w > 0) w else fallback
        // Рендерим с запасом по разрешению, чтобы текст оставался читаемым при зуме
        renderWidth = min((pageWidth * 1.5f).toInt(), 2048)
    }

    class Holder(val image: PageView) : RecyclerView.ViewHolder(image) {
        var job: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val iv = PageView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(Color.WHITE)
        }
        return Holder(iv)
    }

    override fun getItemCount() = doc.pageCount

    override fun onBindViewHolder(holder: Holder, position: Int) {
        ensureWidth(holder.image.resources.displayMetrics.widthPixels)
        val (w, h) = doc.pageSizes[position]
        val lp = holder.image.layoutParams
        lp.height = (pageWidth.toLong() * h / w).toInt()
        holder.image.layoutParams = lp
        holder.image.pageIndex = position
        holder.image.pageWidthPt = w.toFloat()
        holder.image.session = session()
        holder.image.links = links()?.getOrNull(position).orEmpty()
        val st = search()
        val cur = st?.hits?.getOrNull(st.index)?.takeIf { it.page == position }
        holder.image.currentHit = cur?.rects.orEmpty()
        holder.image.hits = st?.hits.orEmpty().filter { it.page == position && it !== cur }.flatMap { it.rects }

        holder.job?.cancel()
        val cached = doc.cached(position)
        if (cached != null) {
            holder.image.setImageBitmap(cached)
            return
        }
        holder.image.setImageDrawable(null)
        holder.job = scope.launch {
            val bmp = doc.render(position, renderWidth) ?: return@launch
            if (holder.bindingAdapterPosition == position) holder.image.setImageBitmap(bmp)
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.job?.cancel()
        holder.image.setImageDrawable(null)
    }
}

class PageGap(private val gap: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        if (parent.getChildAdapterPosition(view) > 0) outRect.top = gap
    }
}

/** Состояние поиска: все совпадения и номер текущего. */
class SearchState(val hits: List<SearchHit>, var index: Int)
