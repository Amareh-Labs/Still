package app.still.focus.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import app.still.focus.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Analog-inspired daily allowance ring with subtle dial ticks and smooth sweep animation.
 */
class DailyRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.surface_muted)
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.divider)
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.accent)
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("serif", Typeface.NORMAL)
        color = ContextCompat.getColor(context, R.color.ink_primary)
        fontFeatureSettings = "tnum"
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = ContextCompat.getColor(context, R.color.ink_tertiary)
        letterSpacing = 0.08f
    }

    private val arcRect = RectF()
    private var targetFraction = 0f
    private var currentFraction = 0f
    private var centerText = "0m"
    private var subLabel = "USED"
    private var animator: ValueAnimator? = null

    fun setData(fraction: Float, valueText: String, caption: String, colorRes: Int) {
        val clamped = fraction.coerceIn(0f, 1f)
        centerText = valueText
        subLabel = caption.uppercase()
        progressPaint.color = ContextCompat.getColor(context, colorRes)

        if (clamped == targetFraction) {
            invalidate()
            return
        }
        targetFraction = clamped
        animator?.cancel()
        animator = ValueAnimator.ofFloat(currentFraction, targetFraction).apply {
            duration = 520L
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener {
                currentFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dp = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        val cx = w / 2f
        val cy = h / 2f

        val strokeW = 9f * dp
        trackPaint.strokeWidth = strokeW
        progressPaint.strokeWidth = strokeW
        tickPaint.strokeWidth = 1.4f * dp

        val radius = (size / 2f) - strokeW - (4f * dp)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // Subtle inner dial ticks (12 hours, understated Dieter Rams touch)
        val innerR = radius - strokeW * 1.1f
        val innerLen = 4f * dp
        for (i in 0 until 12) {
            val angle = Math.toRadians((i * 30.0) - 90.0)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            canvas.drawLine(
                cx + (innerR - innerLen) * cosA,
                cy + (innerR - innerLen) * sinA,
                cx + innerR * cosA,
                cy + innerR * sinA,
                tickPaint
            )
        }

        // Background track
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        // Active sweep
        if (currentFraction > 0.002f) {
            val sweep = 360f * currentFraction
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint)
        }

        // Center serif numeral + tracked micro caption
        valuePaint.textSize = (size * 0.20f).coerceIn(18f * dp, 30f * dp)
        labelPaint.textSize = (size * 0.068f).coerceIn(8.5f * dp, 10.5f * dp)

        val valMetrics = valuePaint.fontMetrics
        val valBaseline = cy - ((valMetrics.ascent + valMetrics.descent) / 2f) - (4f * dp)
        canvas.drawText(centerText, cx, valBaseline, valuePaint)
        canvas.drawText(subLabel, cx, valBaseline + (15f * dp), labelPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
