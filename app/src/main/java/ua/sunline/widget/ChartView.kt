package ua.sunline.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.ceil
import kotlin.math.max

/**
 * A day chart: one value over 00:00–24:00, with a band underneath that is
 * green while the grid was on and red while it was off.
 */
class ChartView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var dayStart = 0L
    private var points: List<Pair<Long, Double?>> = emptyList()
    private var segments: List<HistoryStats.Segment> = emptyList()
    private var unit = ""
    private var fixedMax: Double? = null
    private var lineColor = Color.parseColor("#2E7DD7")

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val axis = Paint().apply { color = Color.parseColor("#22000000"); strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#888888"); textSize = 11f * density }
    private val band = Paint()
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#999999"); textSize = 14f * density; textAlign = Paint.Align.CENTER }

    fun setData(
        dayStart: Long,
        points: List<Pair<Long, Double?>>,
        segments: List<HistoryStats.Segment>,
        unit: String,
        fixedMax: Double?,
        color: Int,
    ) {
        this.dayStart = dayStart
        this.points = points
        this.segments = segments
        this.unit = unit
        this.fixedMax = fixedMax
        this.lineColor = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize((220 * density).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val left = 40 * density
        val right = width - 8 * density
        val top = 8 * density
        val bandH = 8 * density
        val bottom = height - 18 * density - bandH - 4 * density
        val day = 24 * 3_600_000.0
        fun x(t: Long) = (left + (right - left) * ((t - dayStart) / day)).toFloat()

        val values = points.mapNotNull { it.second }
        if (values.isEmpty()) {
            canvas.drawText("Немає даних за цей день", width / 2f, height / 2f, empty)
        }
        val maxV = fixedMax ?: niceMax(values.maxOrNull() ?: 1.0)
        fun y(v: Double) = (bottom - (bottom - top) * (v / maxV)).toFloat()

        // Horizontal grid lines with labels.
        for (i in 0..4) {
            val v = maxV * i / 4
            val yy = y(v)
            canvas.drawLine(left, yy, right, yy, axis)
            canvas.drawText(formatValue(v), 2 * density, yy + 4 * density, label)
        }
        // Hour labels.
        label.textAlign = Paint.Align.CENTER
        for (h in 0..24 step 6) {
            val xx = (left + (right - left) * h / 24.0).toFloat()
            canvas.drawLine(xx, top, xx, bottom, axis)
            label.textAlign = if (h == 24) Paint.Align.RIGHT else Paint.Align.CENTER
            canvas.drawText(if (h == 24) "24:00" else "%02d:00".format(h), if (h == 24) right else xx, height - 4 * density, label)
        }
        label.textAlign = Paint.Align.LEFT

        // Value line and the area under it; gaps in the data break the line.
        if (values.isNotEmpty()) {
            val path = Path()
            val area = Path()
            var open = false
            var lastT = 0L
            var startX = 0f
            var lastX = 0f
            fun closeArea() {
                if (!open) return
                area.lineTo(lastX, bottom); area.lineTo(startX, bottom); area.close()
            }
            for ((t, v) in points) {
                if (v == null) continue
                val xx = x(t); val yy = y(v.coerceIn(0.0, maxV))
                if (!open || t - lastT > HistoryStats.MAX_STEP_MS * 2) {
                    closeArea()
                    path.moveTo(xx, yy); area.moveTo(xx, yy); startX = xx; open = true
                } else {
                    path.lineTo(xx, yy); area.lineTo(xx, yy)
                }
                lastT = t; lastX = xx
            }
            closeArea()
            fill.color = (lineColor and 0x00FFFFFF) or 0x33000000
            canvas.drawPath(area, fill)
            line.color = lineColor
            canvas.drawPath(path, line)
        }

        // Grid band.
        val bandTop = bottom + 4 * density
        for (s in segments) {
            band.color = when (s.gridOn) {
                true -> Color.parseColor("#4CAF50")
                false -> Color.parseColor("#E53935")
                null -> Color.parseColor("#BDBDBD")
            }
            canvas.drawRect(x(s.startMs), bandTop, max(x(s.endMs), x(s.startMs) + 1), bandTop + bandH, band)
        }
    }

    private fun formatValue(v: Double): String = when {
        unit == "W" && v >= 1000 -> "%.1fk".format(v / 1000)
        else -> "%.0f".format(v)
    }

    private fun niceMax(v: Double): Double {
        if (v <= 0) return 1.0
        val steps = doubleArrayOf(10.0, 20.0, 50.0, 100.0, 200.0, 250.0, 500.0, 1000.0, 2000.0, 2500.0, 5000.0, 10000.0)
        for (s in steps) if (v <= s) return s
        return ceil(v / 5000) * 5000
    }
}
