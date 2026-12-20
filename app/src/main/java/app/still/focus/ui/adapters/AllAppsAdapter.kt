package app.still.focus.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import app.still.focus.R
import app.still.focus.data.InstalledAppInfo
import app.still.focus.databinding.ItemAllAppBinding
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat

class AllAppsAdapter(
    private val onAppClick: (InstalledAppInfo) -> Unit
) : RecyclerView.Adapter<AllAppsAdapter.VH>() {

    private var items: List<InstalledAppInfo> = emptyList()

    fun submitList(list: List<InstalledAppInfo>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAllAppBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], onAppClick)
    }

    class VH(private val b: ItemAllAppBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(app: InstalledAppInfo, onAppClick: (InstalledAppInfo) -> Unit) {
            val ctx = b.root.context
            b.txtAppName.text = app.appName
            b.imgAppIcon.setImageDrawable(AppIconCache.getIcon(ctx, app.packageName))

            val usedLabel = if (app.todayUsedMs > 60_000L) {
                "${app.category.label} · ${TimeFormat.msShort(app.todayUsedMs)} today"
            } else {
                app.category.label
            }
            b.txtAppSub.text = usedLabel

            val rule = app.rule
            if (rule != null) {
                b.txtRuleBadge.text = "${TimeFormat.minutesShort(rule.dailyLimitMin)}/day"
                b.txtRuleBadge.setBackgroundResource(R.drawable.bg_pill_sage)
                b.txtRuleBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
            } else {
                b.txtRuleBadge.text = "Set limit"
                b.txtRuleBadge.setBackgroundResource(R.drawable.bg_muted_box)
                b.txtRuleBadge.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }

            b.root.setOnClickListener { onAppClick(app) }
        }
    }
}
