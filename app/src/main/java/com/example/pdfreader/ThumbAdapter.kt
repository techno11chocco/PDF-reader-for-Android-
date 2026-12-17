package com.example.pdfreader

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Миниатюры страниц для боковой панели. */
class ThumbAdapter(
    private val doc: PdfDocument,
    private val scope: CoroutineScope,
    private val thumbWidthPx: Int,
    private val onPick: (Int) -> Unit
) : RecyclerView.Adapter<ThumbAdapter.Holder>() {

    var current = 0
        set(v) {
            if (v == field) return
            val old = field
            field = v
            notifyItemChanged(old)
            notifyItemChanged(v)
        }

    class Holder(val root: LinearLayout, val image: ImageView, val label: TextView) : RecyclerView.ViewHolder(root) {
        var job: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c: Context = parent.context
        val d = c.resources.displayMetrics.density
        val image = ImageView(c).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
        }
        val label = TextView(c).apply {
            gravity = Gravity.CENTER
            textSize = 12f
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(image)
            addView(label)
        }
        return Holder(root, image, label)
    }

    override fun getItemCount() = doc.pageCount

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val c = holder.root.context
        val d = c.resources.displayMetrics.density
        val (w, h) = doc.pageSizes[position]
        holder.image.layoutParams = LinearLayout.LayoutParams(thumbWidthPx, (thumbWidthPx.toLong() * h / w).toInt())
        val selected = position == current
        holder.image.background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(((if (selected) 2.5f else 0.75f) * d).toInt().coerceAtLeast(1),
                if (selected) c.accentColor else c.getColor(R.color.hairline))
            cornerRadius = 3 * d
        }
        holder.label.text = (position + 1).toString()
        holder.label.setTextColor(if (selected) c.accentColor else c.getColor(R.color.muted))
        holder.root.setOnClickListener { onPick(position) }

        holder.job?.cancel()
        val cached = doc.cachedThumb(position)
        if (cached != null) { holder.image.setImageBitmap(cached); return }
        holder.image.setImageDrawable(null)
        holder.job = scope.launch {
            val bmp = doc.renderThumb(position, thumbWidthPx) ?: return@launch
            if (holder.bindingAdapterPosition == position) holder.image.setImageBitmap(bmp)
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.job?.cancel()
        holder.image.setImageDrawable(null)
    }
}
