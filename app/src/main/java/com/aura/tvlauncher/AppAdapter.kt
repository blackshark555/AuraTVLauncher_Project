package com.aura.tvlauncher

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView

class AppAdapter(
    private var realItems: List<AppItem>,
    private val onClick: (AppItem) -> Unit,
    private val onLongClick: (AppItem) -> Unit,
    private val onFocused: (AppItem, Int) -> Unit
) : RecyclerView.Adapter<AppAdapter.VH>() {

    var accentColor: Int = Color.parseColor("#38BDF8")
    var glassFill: Int = Color.parseColor("#35142847")

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val pinDot: View = view.findViewById(R.id.pinDot)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return VH(v)
    }

    // أسطوانة دائرية لا نهائية تلف للخلف بسلاسة عند وجود تطبيقات
    override fun getItemCount(): Int {
        return if (realItems.size > 1) Int.MAX_VALUE else realItems.size
    }

    fun realCount(): Int = realItems.size

    fun middlePosition(): Int {
        if (realItems.isEmpty()) return 0
        val mid = Int.MAX_VALUE / 2
        return mid - (mid % realItems.size)
    }

    private fun makeGlassCard(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (focused) 44f else 38f
            val bgAlpha = if (focused) 0x80 else 0x45
            val baseR = Color.red(glassFill)
            val baseG = Color.green(glassFill)
            val baseB = Color.blue(glassFill)
            setColor(Color.argb(bgAlpha, baseR, baseG, baseB))
            val strokeColor = if (focused) accentColor else Color.argb(0x55, 255, 255, 255)
            setStroke(if (focused) 4 else 2, strokeColor)
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        if (realItems.isEmpty()) return
        val item = realItems[position % realItems.size]
        holder.icon.setImageDrawable(item.icon)
        holder.pinDot.visibility = if (item.isPinned) View.VISIBLE else View.GONE
        holder.itemView.background = makeGlassCard(holder.itemView.hasFocus())
        holder.itemView.alpha = if (holder.itemView.hasFocus()) 1.0f else 0.78f

        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.itemView.setOnFocusChangeListener { view, hasFocus ->
            view.background = makeGlassCard(hasFocus)
            val scale = if (hasFocus) 1.16f else 0.92f
            val alpha = if (hasFocus) 1.0f else 0.74f
            view.animate().scaleX(scale).scaleY(scale).alpha(alpha).setDuration(130).start()
            view.elevation = if (hasFocus) 14f else 0f
            if (hasFocus) {
                onFocused(item, holder.bindingAdapterPosition)
            }
        }
    }

    fun updateData(newItems: List<AppItem>) {
        realItems = newItems
        notifyDataSetChanged()
    }

    fun updateThemeColors(newAccent: Int, newGlassFill: Int) {
        accentColor = newAccent
        glassFill = newGlassFill
        notifyDataSetChanged()
    }
}
