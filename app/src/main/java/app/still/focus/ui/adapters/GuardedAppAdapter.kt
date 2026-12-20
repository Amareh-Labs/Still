package app.still.focus.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import app.still.focus.R
import app.still.focus.data.GuardedAppItem
import app.still.focus.databinding.ItemGuardedAppBinding
import app.still.focus.util.AppIconCache
import app.still.focus.util.TimeFormat

class GuardedAppAdapter(
    private val onItemClick: (GuardedAppItem) -> Unit
) : RecyclerView.Adapter<GuardedAppAdapter.VH>() {

    private var items: List<GuardedAppItem> = emptyList()

    fun submitList(list: List<GuardedAppItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemGuardedAppBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], onItemClick)
    }

    class VH(private val b: ItemGuardedAppBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: GuardedAppItem, onItemClick: (GuardedAppItem) -> Unit) {
            val ctx = b.root.context
            b.txtAppName.text = item.rule.appName
            b.imgAppIcon.setImageDrawable(AppIconCache.getIcon(ctx, item.rule.packageName))

            val limitMs = item.rule.dailyLimitMs.coerceAtLeast(1L)
            val fraction = (item.usedMs.toFloat() / limitMs.toFloat()).coerceIn(0f, 1f)

            b.txtUsageText.text = "${TimeFormat.msShort(item.usedMs)} of ${TimeFormat.minutesShort(item.rule.dailyLimitMin)}"
            b.imgStrictLock.visibility = if (item.rule.strictLock) View.VISIBLE else View.GONE

            when {
                item.isPassActive -> {
                    b.txtStatusPill.text = "5m pass"
                    b.txtStatusPill.setBackgroundResource(R.drawable.bg_pill_pass)
                    b.txtStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.pass))
                    b.txtRemainingText.text = "${TimeFormat.msCompactCountdown(item.passRemainingMs)} left"
                    b.txtRemainingText.setTextColor(ContextCompat.getColor(ctx, R.color.pass))
                    b.ruleProgress.setProgress(1f - (item.passRemainingMs.toFloat() / 300_000f), R.color.pass)
                }
                item.isLocked -> {
                    b.txtStatusPill.text = "Locked"
                    b.txtStatusPill.setBackgroundResource(R.drawable.bg_pill_lock)
                    b.txtStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.lock))
                    b.txtRemainingText.text = "Back tomorrow"
                    b.txtRemainingText.setTextColor(ContextCompat.getColor(ctx, R.color.lock))
                    b.ruleProgress.setProgress(1f, R.color.lock)
                }
                fraction >= 0.8f -> {
                    b.txtStatusPill.text = "Almost up"
                    b.txtStatusPill.setBackgroundResource(R.drawable.bg_pill_warn)
                    b.txtStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
                    b.txtRemainingText.text = "${TimeFormat.msShort(item.remainingMs)} left"
                    b.txtRemainingText.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
                    b.ruleProgress.setProgress(fraction, R.color.warn)
                }
                else -> {
                    b.txtStatusPill.text = "Active"
                    b.txtStatusPill.setBackgroundResource(R.drawable.bg_pill_sage)
                    b.txtStatusPill.setTextColor(ContextCompat.getColor(ctx, R.color.accent))
                    b.txtRemainingText.text = "${TimeFormat.msShort(item.remainingMs)} left"
                    b.txtRemainingText.setTextColor(ContextCompat.getColor(ctx, R.color.ink_primary))
                    b.ruleProgress.setProgress(fraction, R.color.accent)
                }
            }

            // Show subtle pending note if a strict rule relaxation/removal is queued for tomorrow
            val note = when {
                item.rule.pendingDelete -> "Queued to remove tomorrow"
                item.rule.pendingLimitMin != null -> "Changing to ${TimeFormat.minutesShort(item.rule.pendingLimitMin)} tomorrow"
                item.emergencyPassUsed && item.isLocked -> "5-min pass already used today"
                else -> null
            }
            if (note != null) {
                b.txtMetaFooter.visibility = View.VISIBLE
                b.txtMetaFooter.text = note
            } else {
                b.txtMetaFooter.visibility = View.GONE
            }

            b.root.setOnClickListener { onItemClick(item) }
        }
    }
}
