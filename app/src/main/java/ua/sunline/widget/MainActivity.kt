package ua.sunline.widget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One station: the energy flows, or the outage screen while there is no
 * grid, then the day's figures and a chart.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())
    private var accountId: String? = null

    private var day: LocalDate = LocalDate.now()
    private var history: List<SunlineApi.HistoryPoint> = emptyList()
    private var historyDay: LocalDate? = null
    private var today: List<SunlineApi.HistoryPoint> = emptyList()
    private var loading = false
    private var metric = 0

    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private var builtOutage: Boolean? = null

    // Views updated in place.
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private var flow: FlowView? = null
    private var ring: RingView? = null
    private var banner: TextView? = null
    private var runtimeBig: TextView? = null
    private var until: TextView? = null
    private val tileValues = arrayOfNulls<TextView>(4)
    private lateinit var liveHint: TextView

    // The chart card is kept across rebuilds.
    private lateinit var chartCard: LinearLayout
    private lateinit var chart: ChartView
    private lateinit var dayLabel: TextView
    private lateinit var summary: TextView
    private lateinit var chips: LinearLayout

    private val ticker = object : Runnable {
        override fun run() { render(); main.postDelayed(this, 5_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        accountId = intent?.getStringExtra(EXTRA_ACCOUNT) ?: prefs.selectedAccountId
        content = Ui.vbox(this, 12)
        buildChartCard()
        root = Ui.screen(this, Ui.padded(this, content), Ui.bottomBar(this, 0, accountId)) as LinearLayout
        setContentView(root)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_ACCOUNT)?.let {
            if (it != accountId) {
                accountId = it
                historyDay = null
                history = emptyList()
                today = emptyList()
                day = LocalDate.now()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        prefs = Prefs(this)
        if (prefs.accounts.none { it.id == accountId }) accountId = prefs.account(null)?.id
        if (accountId == null) {
            startActivity(Intent(this, StationsActivity::class.java))
            finish()
            return
        }
        prefs.selectedAccountId = accountId
        builtOutage = null
        render()
        main.postDelayed(ticker, 5_000)
        refresh()
        loadHistory()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
    }

    private fun account(): Account? = prefs.accounts.firstOrNull { it.id == accountId }
    private fun snapshot(): Snapshot? = accountId?.let { prefs.snapshot(it) }

    private fun refresh() {
        val id = accountId ?: return
        subtitle.text = "оновлення…"
        LiveService.poke(this)
        Thread {
            Repository.refresh(this, id)
            SunlineWidget.render(this)
            runOnUiThread { render() }
        }.start()
    }

    // ---- layout ----

    private fun render() {
        val s = snapshot()
        val outage = s?.gridOn == false
        if (builtOutage != outage) build(outage)
        update(s)
    }

    private fun build(outage: Boolean) {
        builtOutage = outage
        val c = this
        val bg = if (outage) Ui.NIGHT else Ui.BG
        Ui.window(this, bg, darkBg = outage)
        root.setBackgroundColor(bg)
        content.removeAllViews()
        flow = null; ring = null; banner = null; runtimeBig = null; until = null

        val fg = if (outage) Ui.CARD else Ui.TEXT
        val muted = if (outage) Ui.NIGHT_MUTED else Ui.MUTED
        val btnBg = if (outage) Ui.NIGHT_CARD else Ui.CARD

        // Header.
        content.addView(Ui.hbox(c, 10).apply {
            addView(Ui.iconButton(c, R.drawable.ic_back, "До списку станцій", btnBg, fg) { toStations() })
            addView(Ui.vbox(c).apply {
                title = Ui.text(c, "", 20, fg, bold = true).apply { maxLines = 1 }
                subtitle = Ui.text(c, "", 13, muted).apply { maxLines = 2 }
                addView(title); addView(subtitle)
            }, Ui.weight())
            addView(Ui.iconButton(c, R.drawable.ic_gear, "Налаштування інвертора", btnBg, fg) {
                startActivity(Intent(c, InverterSettingsActivity::class.java).putExtra(EXTRA_ACCOUNT, accountId))
            })
            addView(Ui.iconButton(c, R.drawable.ic_refresh, "Оновити", btnBg, fg) { refresh() })
        })

        if (outage) {
            banner = Ui.text(c, "", 17, Ui.CARD, bold = true).apply {
                background = Ui.rounded(c, Ui.RED, 16)
                setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14))
            }
            content.addView(banner, Ui.matchWidth())
            content.addView(Ui.card(c, Ui.NIGHT_CARD, gapDp = 4).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                ring = RingView(c)
                addView(ring, Ui.matchWidth())
                addView(Ui.text(c, "вистачить на", 15, Ui.NIGHT_MUTED).apply { gravity = Gravity.CENTER }, Ui.matchWidth())
                runtimeBig = Ui.text(c, "", 40, Ui.CARD, bold = true).apply { gravity = Gravity.CENTER }
                addView(runtimeBig, Ui.matchWidth())
                until = Ui.text(c, "", 15, Ui.NIGHT_MUTED).apply { gravity = Gravity.CENTER }
                addView(until, Ui.matchWidth())
            }, Ui.matchWidth())
        } else {
            content.addView(Ui.card(c, gapDp = 0).apply {
                flow = FlowView(c)
                addView(flow, Ui.matchWidth())
            }, Ui.matchWidth())
        }

        // Tiles, 2 × 2.
        // In an outage the hero already shows the runtime: show the load instead.
        val captions = listOf(if (outage) "Навантаження" else "Вистачить АКБ", "Без світла сьогодні", "Сонце за день", "Спожито за день")
        val tileBg = if (outage) Ui.NIGHT_CARD else Ui.CARD
        for (row in 0..1) {
            content.addView(Ui.hbox(c, 12).apply {
                for (col in 0..1) {
                    val i = row * 2 + col
                    addView(Ui.card(c, tileBg, radiusDp = 16, padDp = 14, gapDp = 2).apply {
                        addView(Ui.text(c, captions[i], 13, muted))
                        tileValues[i] = Ui.text(c, "—", 20, fg, bold = true).apply { maxLines = 1 }
                        addView(tileValues[i])
                    }, Ui.weight())
                }
            }, Ui.matchWidth())
        }

        (chartCard.parent as? ViewGroup)?.removeView(chartCard)
        content.addView(chartCard, Ui.matchWidth())

        liveHint = Ui.text(c, "", 13, muted)
        content.addView(liveHint)
    }

    private fun update(s: Snapshot?) {
        val a = account()
        title.text = a?.label ?: ""
        val since = a?.let { prefs.gridState(it.id).since } ?: 0L
        subtitle.text = when {
            s == null -> "немає даних"
            s.error != null -> "⚠ ${s.error}"
            else -> "${if (s.isLive) "наживо" else "сервер"} · ${Ui.time(s.fetchedAt)}"
        }

        flow?.setState(
            FlowView.State(
                pvW = s?.pvW, gridOn = s?.gridOn, gridV = s?.gridVoltage,
                batteryPercent = s?.batteryPercent, batteryV = s?.batteryVoltage,
                batteryDir = batteryDirection(s), loadW = s?.loadW,
            )
        )
        banner?.text = if (since > 0) "Світла немає з ${Ui.time(since)}" else "Світла немає"
        ring?.set(s?.batteryPercent, "заряд АКБ")
        runtimeBig?.text = InverterData.formatHours(s?.runtimeHours)
        until?.text = run {
            val h = s?.runtimeHours
            val min = a?.minSocPercent ?: 10
            if (h == null || h.isInfinite()) "до $min%"
            else "до $min% · приблизно до ${Ui.time(System.currentTimeMillis() + (h * 3_600_000).toLong())}"
        }

        tileValues[0]?.text = if (builtOutage == true) Ui.power(s?.loadW) else InverterData.formatHours(s?.runtimeHours)
        val now = System.currentTimeMillis()
        val known = today.isNotEmpty()
        val out = HistoryStats.outages(today.map { it.timeMillis to it.reading.gridOn }, until = now)
        tileValues[1]?.text = if (!known) "—" else if (out.count == 0) "0 год" else InverterData.formatHours(out.totalMs / 3_600_000.0)
        tileValues[2]?.text = if (!known) "—" else kwh(HistoryStats.energyWh(today.map { it.timeMillis to it.reading.pvW?.toDouble() }))
        tileValues[3]?.text = if (!known) "—" else kwh(HistoryStats.energyWh(today.map { it.timeMillis to it.reading.loadW?.toDouble() }))

        liveHint.text = when {
            prefs.liveEnabled && LiveService.running -> "● Режим наживо: дані й сповіщення приходять одразу."
            prefs.liveEnabled -> "Режим наживо увімкнено, але сервіс не запущено. Відкрийте налаштування й збережіть."
            else -> "Дані оновлюються кожні 15 хв. Для миттєвих сповіщень увімкніть режим наживо в налаштуваннях."
        }
    }

    private fun kwh(wh: Double) = "%.1f кВт·год".format(wh / 1000)

    // ---- chart ----

    private fun buildChartCard() {
        val c = this
        chartCard = Ui.card(c, gapDp = 10)
        chartCard.addView(Ui.hbox(c, 6).apply {
            addView(Ui.text(c, "Графік", 17, bold = true), Ui.weight())
            addView(navButton("‹", "Попередній день") { day = day.minusDays(1); loadHistory() })
            dayLabel = Ui.text(c, "", 14, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER; minWidth = Ui.dp(c, 90) }
            addView(dayLabel)
            addView(navButton("›", "Наступний день") { if (day < LocalDate.now()) { day = day.plusDays(1); loadHistory() } })
        })
        chips = Ui.hbox(c, 6)
        chartCard.addView(android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })
        chart = ChartView(c)
        chartCard.addView(chart, Ui.matchWidth())
        summary = Ui.text(c, "", 14, Ui.MUTED)
        chartCard.addView(summary)
        chartCard.addView(Ui.text(c, "Хронологія дня та календар відключень  →", 15, Ui.GRID_DARK, bold = true).apply {
            minHeight = Ui.dp(c, 44)
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = Ui.pressable(c, Ui.CARD, 10)
            setOnClickListener {
                startActivity(
                    Intent(c, ChartsActivity::class.java)
                        .putExtra(EXTRA_ACCOUNT, accountId)
                        .putExtra(ChartsActivity.EXTRA_DAY, day.toString())
                )
            }
        }, Ui.matchWidth())
        fillChips()
    }

    private fun navButton(label: String, description: String, onClick: () -> Unit): TextView =
        Ui.text(this, label, 22, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = Ui.pressable(context, Ui.BG, 12)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 44), Ui.dp(context, 44))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun fillChips() {
        chips.removeAllViews()
        METRICS.forEachIndexed { i, m ->
            val on = i == metric
            chips.addView(Ui.text(this, m.label, 14, if (on) Ui.CARD else Ui.TEXT, bold = on).apply {
                background = Ui.pressable(context, if (on) Ui.TEXT else Ui.BG, 999)
                setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
                minHeight = Ui.dp(context, 40)
                gravity = Gravity.CENTER
                isClickable = true
                isSelected = on
                setOnClickListener { metric = i; fillChips(); drawChart() }
            })
        }
    }

    private fun loadHistory() {
        dayLabel.text = dayName(day)
        if (loading) return
        val acc = accountId ?: return
        loading = true
        val requested = day
        summary.text = "Завантаження…"
        Thread {
            val result = runCatching { HistoryStore.day(this, acc, requested) }
            val todayPoints = if (requested == LocalDate.now()) result.getOrNull()
            else runCatching { HistoryStore.day(this, acc, LocalDate.now()) }.getOrNull()
            runOnUiThread {
                loading = false
                if (acc != accountId || requested != day) { loadHistory(); return@runOnUiThread }
                if (todayPoints != null) today = todayPoints
                result.onSuccess { history = it; historyDay = requested; drawChart() }
                    .onFailure {
                        history = emptyList(); historyDay = requested; drawChart()
                        summary.text = "Не вдалося завантажити: ${it.message}"
                    }
                render()
            }
        }.start()
    }

    private fun drawChart() {
        val d = historyDay ?: return
        val dayStart = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val gridPoints = history.map { it.timeMillis to it.reading.gridOn }
        val m = METRICS[metric]
        val values = history.map { it.timeMillis to m.value(it.reading) }
        chart.setData(dayStart, values, HistoryStats.segments(gridPoints, until = now), m.unit, m.max, m.color)
        chart.contentDescription = "Графік: ${m.label}, ${dayName(d)}"

        val out = HistoryStats.outages(gridPoints, until = now)
        summary.text = if (history.isEmpty()) "Немає записів за цей день" else buildString {
            append(if (out.count == 0) "Без відключень" else "Без світла: ${InverterData.formatHours(out.totalMs / 3_600_000.0)} (${out.count} раз(и))")
            val nums = values.mapNotNull { it.second }
            if (nums.isNotEmpty()) {
                append("\nМін ${fmt(nums.min(), m.unit)} · макс ${fmt(nums.max(), m.unit)}")
                if (m.unit == "W") append(" · ≈ ${kwh(HistoryStats.energyWh(values))}")
            }
        }
    }

    private fun fmt(v: Double, unit: String) = if (unit == "%") "%.0f%%".format(v) else "%.0f %s".format(v, unit)

    private fun toStations() {
        startActivity(Intent(this, StationsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = toStations()

    data class Metric(val label: String, val unit: String, val max: Double?, val color: Int, val value: (Reading) -> Double?)

    companion object {
        const val EXTRA_ACCOUNT = "account_id"

        val METRICS = listOf(
            Metric("Заряд", "%", 100.0, Ui.BAT) { it.batteryPercent?.toDouble() },
            Metric("Навантаження", "W", null, Ui.LOAD) { it.loadW?.toDouble() },
            Metric("Сонце", "W", null, Ui.PV) { it.pvW?.toDouble() },
            Metric("Мережа", "V", 260.0, Ui.GRID) { it.acVoltage },
        )

        fun dayName(d: LocalDate): String = when (d) {
            LocalDate.now() -> "Сьогодні"
            LocalDate.now().minusDays(1) -> "Вчора"
            else -> d.format(DateTimeFormatter.ofPattern("d MMM", Locale("uk")))
        }

        /** +1 charging, -1 discharging, 0 unknown/idle, guessed from the flows. */
        fun batteryDirection(s: Snapshot?): Int {
            if (s == null) return 0
            val pv = s.pvW ?: 0
            val load = s.loadW ?: 0
            val soc = s.batteryPercent ?: return 0
            return when {
                s.gridOn == false && load > pv + 20 -> -1
                soc >= 100 -> 0
                pv > load + 20 -> 1
                s.gridOn == true -> 1
                else -> 0
            }
        }
    }
}
