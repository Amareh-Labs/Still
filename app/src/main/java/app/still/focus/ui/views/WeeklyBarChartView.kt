package app.still.focus.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import app.still.focus.R
import app.still.focus.data.DayTotal
import app.still.focus.util.TimeFormat

/**
 * Calm editorial 7-day capsule bar chart showing real daily usage rhythm.
 */
class WeeklyBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val baseLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.divider)
    }
    private val dayLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val valueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    private val rect = RectF()
    private var items: List<DayTotal> = emptyList()

    fun setDays(days: List<DayTotal>) {
        items = days
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (items.isEmpty()) return

        val dp = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()

        val labelSpace = 22f * dp
        val topSpace = 20f * dp
        val chartBottom = h - labelSpace
        val chartHeight = (chartBottom - topSpace).coerceAtLeast(16f * dp)

        baseLinePaint.strokeWidth = 1f * dp
        canvas.drawLine(0f, chartBottom, w, chartBottom, baseLinePaint)

        val maxMinutes = (items.maxOfOrNull { it.totalMinutes } ?: 0).coerceAtLeast(30)
        val slotW = w / items.size.toFloat()
        val barW = (slotW * 0.42f).coerceIn(10f * dp, 24f * dp)
        val radius = barW / 2f

        val todayColor = ContextCompat.getColor(context, R.color.accent)
        val pastColor = ContextCompat.getColor(context, R.color.divider)
        val emptyColor = ContextCompat.getColor(context, R.color.surface_muted)
        val inkPrimary = ContextCompat.getColor(context, R.color.ink_primary)
        val inkTertiary = ContextCompat.getColor(context, R.color.ink_tertiary)
        val inkSecondary = ContextCompat.getColor(context, R.color.ink_secondary)

        dayLabelPaint.textSize = 11f * dp
        valueLabelPaint.textSize = 10f * dp

        items.forEachIndexed { i, day ->
            val cx = slotW * i + (slotW / 2f)
            val fraction = (day.totalMinutes.toFloat() / maxMinutes.toFloat()).coerceIn(0f, 1f)
            val rawH = chartHeight * fraction
            val barH = if (day.totalMinutes == 0) 6f * dp else rawH.coerceAtLeast(8f * dp)

            val top = chartBottom - barH - (3f * dp)
            val bottom = chartBottom - (3f * dp)
            rect.set(cx - barW / 2f, top, cx + barW / 2f, bottom)

            barPaint.color = when {
                day.isToday -> todayColor
                day.totalMinutes > 0 -> pastColor
                else -> emptyColor
            }
            canvas.drawRoundRect(rect, radius, radius, barPaint)

            if (day.totalMinutes > 0) {
                valueLabelPaint.color = if (day.isToday) inkPrimary else inkSecondary
                canvas.drawText(
                    TimeFormat.minutesShort(day.totalMinutes),
                    cx,
                    top - (6f * dp),
                    valueLabelPaint
                )
            }

            dayLabelPaint.color = if (day.isToday) inkPrimary else inkTertiary
            canvas.drawText(
                day.dayShort,
                cx,
                h - (4f * dp),
                dayLabelPaint
            )
        }
    }
}
