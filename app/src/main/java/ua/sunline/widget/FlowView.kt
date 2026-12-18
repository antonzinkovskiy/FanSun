package ua.sunline.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Energy flow: sun, grid, battery and house around the inverter. Moving
 * dots show which way energy goes. With system animations off, the dots
 * stay still in the middle of each line.
 */
class FlowView(context: Context) : View(context) {

    data class State(
        val pvW: Int?,
        val gridOn: Boolean?,
        val gridV: Double?,
        val batteryPercent: Int?,
        val batteryV: Double?,
        /** +1 charging, -1 discharging, 0 idle / unknown. */
        val batteryDir: Int,
        val loadW: Int?,
    )

    private var state = State(null, null, null, null, null, 0, null)
    private val d = resources.displayMetrics.density
    private var phase = 0.5f
    private val animator: ValueAnimator? =
        if (ValueAnimator.areAnimatorsEnabled()) ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
        } else null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 17 * d; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); color = Ui.TEXT }
    private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 12 * d; color = Ui.MUTED }
    private val inside = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 16 * d; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val icons = mapOf(
        "pv" to context.getDrawable(R.drawable.ic_sun)!!.mutate(),
        "grid" to context.getDrawable(R.drawable.ic_pylon)!!.mutate(),
        "load" to context.getDrawable(R.drawable.ic_home)!!.mutate(),
        "inv" to context.getDrawable(R.drawable.ic_inverter)!!.mutate(),
    )
    private val measure = PathMeasure()

    fun setState(s: State) {
        state = s
        contentDescription = buildString {
            append("Сонце ${Ui.power(s.pvW)}. ")
            append(if (s.gridOn == false) "Мережі немає. " else "Мережа ${s.gridV?.let { "%.0f V".format(it) } ?: ""}. ")
            append("АКБ ${s.batteryPercent ?: "—"}%. Будинок ${Ui.power(s.loadW)}.")
        }
        invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator?.start() }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (290 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val box = 52 * d
        val cx = w / 2
        val cy = h / 2
        val leftX = w * 0.2f
        val rightX = w * 0.8f
        val topY = 14 * d + box / 2
        val bottomY = h - 52 * d - box / 2
        val inv = 64 * d
        val off = 14 * d

        val s = state
        val pvActive = (s.pvW ?: 0) > 5
        val gridActive = s.gridOn == true
        val loadActive = (s.loadW ?: 0) > 5
        val batActive = s.batteryDir != 0

        // Lines: from a node's inner edge across, then up/down into the inverter.
        fun path(nx: Float, ny: Float, toX: Float, toY: Float): Path = Path().apply {
            val startX = if (nx < cx) nx + box / 2 else nx - box / 2
            moveTo(startX, ny)
            lineTo(toX, ny)
            lineTo(toX, toY)
        }
        val pvPath = path(leftX, topY, cx - off, cy - inv / 2)
        val gridPath = path(rightX, topY, cx + off, cy - inv / 2)
        val batPath = path(leftX, bottomY, cx - off, cy + inv / 2)
        val loadPath = path(rightX, bottomY, cx + off, cy + inv / 2)

        drawFlow(canvas, pvPath, Ui.PV, pvActive, forward = true)
        drawFlow(canvas, gridPath, if (s.gridOn == false) Ui.RED else Ui.GRID, gridActive, forward = true)
        drawFlow(canvas, batPath, Ui.BAT, batActive, forward = s.batteryDir < 0)
        drawFlow(canvas, loadPath, Ui.LOAD, loadActive, forward = false)

        // Inverter.
        fill.color = Ui.TEXT
        canvas.drawRoundRect(RectF(cx - inv / 2, cy - inv / 2, cx + inv / 2, cy + inv / 2), 18 * d, 18 * d, fill)
        drawIcon(canvas, "inv", cx, cy, 30 * d, Color.WHITE)

        // Nodes.
        node(canvas, leftX, topY, Ui.PV_BG, "pv", Ui.PV_DARK, Ui.power(s.pvW), "Сонце")
        val gridOff = s.gridOn == false
        node(
            canvas, rightX, topY, if (gridOff) Ui.RED_BG else Ui.GRID_BG, "grid", if (gridOff) Ui.RED_DARK else Ui.GRID_DARK,
            if (gridOff) "немає" else s.gridV?.let { "%.0f V".format(it) } ?: "—",
            if (gridOff) "Мережа" else if (s.gridOn == true) "Мережа є" else "Мережа",
        )
        // Battery: the charge inside the box.
        fill.color = Ui.BAT_BG
        canvas.drawRoundRect(RectF(leftX - box / 2, bottomY - box / 2, leftX + box / 2, bottomY + box / 2), 16 * d, 16 * d, fill)
        inside.color = Ui.BAT_DARK
        canvas.drawText(s.batteryPercent?.let { "$it%" } ?: "—", leftX, bottomY + 6 * d, inside)
        canvas.drawText(s.batteryV?.let { "%.1f V".format(it) } ?: "—", leftX, bottomY + box / 2 + 22 * d, value)
        canvas.drawText(
            when (s.batteryDir) { 1 -> "АКБ · заряд"; -1 -> "АКБ · розряд"; else -> "АКБ" },
            leftX, bottomY + box / 2 + 40 * d, caption,
        )
        node(canvas, rightX, bottomY, Ui.LOAD_BG, "load", Ui.LOAD_DARK, Ui.power(s.loadW), "Будинок")
    }

    private fun node(canvas: Canvas, x: Float, y: Float, bg: Int, icon: String, tint: Int, v: String, c: String) {
        val box = 52 * d
        fill.color = bg
        canvas.drawRoundRect(RectF(x - box / 2, y - box / 2, x + box / 2, y + box / 2), 16 * d, 16 * d, fill)
        drawIcon(canvas, icon, x, y, 28 * d, tint)
        canvas.drawText(v, x, y + box / 2 + 22 * d, value)
        canvas.drawText(c, x, y + box / 2 + 40 * d, caption)
    }

    private fun drawIcon(canvas: Canvas, key: String, x: Float, y: Float, size: Float, tint: Int) {
        val dr = icons[key] ?: return
        dr.setTint(tint)
        dr.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        dr.draw(canvas)
    }

    /** [forward] = energy moves from the path's start (the node) to the inverter. */
    private fun drawFlow(canvas: Canvas, p: Path, color: Int, active: Boolean, forward: Boolean) {
        line.color = if (active) color else Ui.LINE
        canvas.drawPath(p, line)
        if (!active) return
        measure.setPath(p, false)
        val len = measure.length
        val pos = FloatArray(2)
        fill.color = color
        for (k in 0..1) {
            var t = (phase + k * 0.5f) % 1f
            if (animator == null) t = 0.5f + k * 0f
            val at = if (forward) t else 1f - t
            measure.getPosTan(len * at, pos, null)
            canvas.drawCircle(pos[0], pos[1], 4.5f * d, fill)
            if (animator == null) break
        }
    }
}

/** The battery ring of the outage screen. */
class RingView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private var percent: Int? = null
    private var sub = ""
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 16 * d; color = Color.parseColor("#1E293B") }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 16 * d; strokeCap = Paint.Cap.ROUND }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 58 * d; color = Color.parseColor("#F1F5F9"); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 13 * d; color = Ui.NIGHT_MUTED }

    fun set(p: Int?, subText: String) {
        percent = p
        sub = subText
        contentDescription = "Заряд АКБ ${p ?: "невідомий"}%"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (230 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val r = 100 * d
        val cx = width / 2f
        val cy = height / 2f
        val rect = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, 0f, 360f, false, track)
        val p = (percent ?: 0).coerceIn(0, 100)
        arc.color = when {
            p <= 20 -> Color.parseColor("#F87171")
            p <= 40 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#22C55E")
        }
        if (p > 0) canvas.drawArc(rect, -90f, 360f * p / 100, false, arc)
        canvas.drawText(percent?.let { "$it%" } ?: "—", cx, cy + 18 * d, big)
        canvas.drawText(sub, cx, cy + 44 * d, small)
    }
}
