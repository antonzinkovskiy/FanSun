package ua.sunline.widget

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** Status and daily charts. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private var day: LocalDate = LocalDate.now()
    private var history: List<SunlineApi.HistoryPoint> = emptyList()
    private var historyDay: LocalDate? = null
    private var loading = false

    private lateinit var chart: ChartView
    private lateinit var summary: TextView
    private lateinit var dayLabel: TextView
    private lateinit var metric: RadioGroup

    private val ticker = object : Runnable {
        override fun run() {
            showStatus()
            main.postDelayed(this, 5_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.isConfigured) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        setContentView(R.layout.activity_main)
        chart = findViewById(R.id.chart)
        summary = findViewById(R.id.chart_summary)
        dayLabel = findViewById(R.id.day_label)
        metric = findViewById(R.id.metric)

        findViewById<Button>(R.id.refresh).setOnClickListener { refresh() }
        findViewById<Button>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.day_prev).setOnClickListener { day = day.minusDays(1); loadHistory() }
        findViewById<Button>(R.id.day_next).setOnClickListener {
            if (day < LocalDate.now()) { day = day.plusDays(1); loadHistory() }
        }
        metric.setOnCheckedChangeListener { _, _ -> drawChart() }
    }

    override fun onResume() {
        super.onResume()
        prefs = Prefs(this)
        showStatus()
        main.post(ticker)
        if (prefs.isConfigured) {
            refresh()
            loadHistory()
        }
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
    }

    private fun refresh() {
        if (!prefs.isConfigured) return
        findViewById<TextView>(R.id.status_time).text = "оновлення…"
        LiveService.poke(this)
        Thread {
            Repository.refresh(this)
            SunlineWidget.render(this)
            runOnUiThread { showStatus() }
        }.start()
    }

    private fun showStatus() {
        val s = prefs.snapshot
        findViewById<ImageView>(R.id.status_icon).setImageResource(
            when (s?.gridOn) {
                true -> R.drawable.ic_grid_on
                false -> R.drawable.ic_grid_off
                null -> R.drawable.ic_grid_unknown
            }
        )
        findViewById<TextView>(R.id.status_grid).text = when (s?.gridOn) {
            true -> "Світло є"
            false -> "Світла немає"
            null -> "Невідомо"
        }
        val bat = findViewById<TextView>(R.id.status_battery)
        bat.text = s?.batteryPercent?.let { "$it%" } ?: "—"
        bat.setTextColor(
            when {
                s?.batteryPercent == null -> Color.WHITE
                s.batteryPercent <= 20 -> Color.parseColor("#FF6B6B")
                s.batteryPercent <= 40 -> Color.parseColor("#FFC857")
                else -> Color.parseColor("#7CE38B")
            }
        )
        findViewById<TextView>(R.id.status_details).text = if (s == null) "" else buildString {
            append("Навантаження: ${s.loadW?.let { "$it W" } ?: "—"}\n")
            append("Вистачить на: ${InverterData.formatHours(s.runtimeHours)}\n")
            append("Сонце: ${s.pvW?.let { "$it W" } ?: "—"}")
            s.gridVoltage?.let { append(" · мережа %.0f V".format(it)) }
            s.batteryVoltage?.let { append(" · АКБ %.1f V".format(it)) }
        }
        val since = prefs.gridState.since
        findViewById<TextView>(R.id.status_time).text = when {
            s == null -> if (prefs.isConfigured) "немає даних" else "відкрийте налаштування"
            s.error != null -> "⚠ ${s.error}"
            else -> buildString {
                append("${s.source} · ${time(s.fetchedAt)}")
                if (since > 0 && s.gridOn != null) {
                    append(" · ${if (s.gridOn) "світло є" else "світла немає"} з ${time(since)}")
                }
            }
        }
        findViewById<TextView>(R.id.live_hint).text = when {
            prefs.liveEnabled && LiveService.running -> "● Режим наживо увімкнено: сповіщення приходять одразу."
            prefs.liveEnabled -> "Режим наживо увімкнено, але сервіс не запущено. Відкрийте налаштування й збережіть."
            else -> "Оновлення кожні 15 хв. Для миттєвих сповіщень увімкніть режим наживо в налаштуваннях."
        }
    }

    private fun loadHistory() {
        dayLabel.text = when (day) {
            LocalDate.now() -> "Сьогодні"
            LocalDate.now().minusDays(1) -> "Вчора"
            else -> day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("uk")))
        }
        if (loading || !prefs.isConfigured) return
        loading = true
        val requested = day
        summary.text = "Завантаження…"
        Thread {
            val result = runCatching {
                Repository.withLogin(prefs) { api, login ->
                    val id = Repository.currentDevice(prefs, Repository.devices(prefs)).id
                    api.history(login, id, requested)
                }
            }
            runOnUiThread {
                loading = false
                result.onSuccess { history = it; historyDay = requested; drawChart() }
                    .onFailure { summary.text = "Помилка: ${it.message}" }
                if (requested != day) loadHistory()
            }
        }.start()
    }

    private fun drawChart() {
        val d = historyDay ?: return
        val zone = ZoneId.systemDefault()
        val dayStart = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val gridPoints = history.map { it.timeMillis to it.reading.gridOn }
        val segments = HistoryStats.segments(gridPoints, until = now)
        val (values, unit, max, color) = when (metric.checkedRadioButtonId) {
            R.id.metric_load -> Quad(history.map { it.timeMillis to it.reading.loadW?.toDouble() }, "W", null, Color.parseColor("#E07A1F"))
            R.id.metric_pv -> Quad(history.map { it.timeMillis to it.reading.pvW?.toDouble() }, "W", null, Color.parseColor("#E0B000"))
            R.id.metric_grid -> Quad(history.map { it.timeMillis to it.reading.acVoltage }, "V", 260.0, Color.parseColor("#7B57C9"))
            else -> Quad(history.map { it.timeMillis to it.reading.batteryPercent?.toDouble() }, "%", 100.0, Color.parseColor("#2E9E4F"))
        }
        chart.setData(dayStart, values, segments, unit, max, color)

        val out = HistoryStats.outages(gridPoints, until = now)
        summary.text = if (history.isEmpty()) "Немає записів за цей день" else buildString {
            if (out.count == 0) append("Без відключень")
            else append("Без світла: ${InverterData.formatHours(out.totalMs / 3_600_000.0)} (${out.count} раз(и))")
            val nums = values.mapNotNull { it.second }
            if (nums.isNotEmpty()) {
                append("\nМін ${fmt(nums.min(), unit)} · макс ${fmt(nums.max(), unit)}")
                if (unit == "W") {
                    // Energy over the day: each 5-minute record × its power.
                    val wh = energyWh(values)
                    append(" · ≈ %.1f кВт·год".format(wh / 1000))
                }
            }
        }
    }

    private fun energyWh(values: List<Pair<Long, Double?>>): Double {
        var wh = 0.0
        for (i in 0 until values.size - 1) {
            val (t, v) = values[i]
            val dt = minOf(values[i + 1].first - t, HistoryStats.MAX_STEP_MS)
            if (v != null) wh += v * dt / 3_600_000.0
        }
        return wh
    }

    private fun fmt(v: Double, unit: String) = if (unit == "%") "%.0f%%".format(v) else "%.0f %s".format(v, unit)

    private data class Quad(val values: List<Pair<Long, Double?>>, val unit: String, val max: Double?, val color: Int)

    private fun time(ms: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
}
