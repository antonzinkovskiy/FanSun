package ua.sunline.widget

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Day timeline (charge, grid band, outage events) and a month calendar of outage hours. */
class ChartsActivity : Activity() {

    private lateinit var prefs: Prefs
    private var accountId: String? = null
    private var day: LocalDate = LocalDate.now()
    private var month: YearMonth = YearMonth.now()

    private lateinit var content: LinearLayout
    private lateinit var accounts: LinearLayout
    private lateinit var dayLabel: TextView
    private lateinit var chart: ChartView
    private lateinit var dayInfo: TextView
    private lateinit var events: LinearLayout
    private lateinit var monthLabel: TextView
    private lateinit var calendar: LinearLayout
    private lateinit var monthInfo: TextView

    /** Outage hours per day of [month]; null = not loaded yet, -1 = failed. */
    private val monthHours = HashMap<LocalDate, Double>()
    private var generation = 0
    private var dayGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this, Ui.BG, darkBg = false)
        prefs = Prefs(this)
        readIntent(intent)
        content = Ui.vbox(this, 12)
        build()
        setContentView(Ui.screen(this, Ui.padded(this, content), Ui.bottomBar(this, 1, accountId)))
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(i: android.content.Intent?) {
        i?.getStringExtra(MainActivity.EXTRA_ACCOUNT)?.let { accountId = it }
        i?.getStringExtra(EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { day = it; month = YearMonth.from(it) }
    }

    override fun onResume() {
        super.onResume()
        prefs = Prefs(this)
        accountId = prefs.account(accountId ?: prefs.selectedAccountId)?.id
        fillAccounts()
        loadDay()
        loadMonth()
    }

    override fun onPause() {
        super.onPause()
        generation++ // stop loading the month
    }

    private fun build() {
        val c = this
        content.addView(Ui.text(c, "Графіки", 26, bold = true))
        accounts = Ui.hbox(c, 6)
        content.addView(android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(accounts)
        })

        // Day.
        content.addView(Ui.card(c, gapDp = 10).apply {
            addView(Ui.hbox(c, 6).apply {
                addView(Ui.text(c, "Хронологія дня", 17, bold = true), Ui.weight())
                addView(nav("‹", "Попередній день") { setDay(day.minusDays(1)) })
                dayLabel = Ui.text(c, "", 14, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER; minWidth = Ui.dp(c, 90) }
                addView(dayLabel)
                addView(nav("›", "Наступний день") { if (day < LocalDate.now()) setDay(day.plusDays(1)) })
            })
            addView(Ui.text(c, "Заряд АКБ; смуга внизу: зелена — світло є, червона — немає", 13, Ui.MUTED))
            chart = ChartView(c)
            addView(chart, Ui.matchWidth())
            dayInfo = Ui.text(c, "", 14, Ui.MUTED)
            addView(dayInfo)
            events = Ui.vbox(c, 8)
            addView(events, Ui.matchWidth())
        }, Ui.matchWidth())

        // Month.
        content.addView(Ui.card(c, gapDp = 10).apply {
            addView(Ui.hbox(c, 6).apply {
                addView(Ui.text(c, "За місяць", 17, bold = true), Ui.weight())
                addView(nav("‹", "Попередній місяць") { month = month.minusMonths(1); loadMonth() })
                monthLabel = Ui.text(c, "", 14, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER; minWidth = Ui.dp(c, 90) }
                addView(monthLabel)
                addView(nav("›", "Наступний місяць") { if (month < YearMonth.now()) { month = month.plusMonths(1); loadMonth() } })
            })
            calendar = Ui.vbox(c, 4)
            addView(calendar, Ui.matchWidth())
            monthInfo = Ui.text(c, "", 14, Ui.MUTED)
            addView(monthInfo)
            addView(Ui.text(c, "Години без світла за день. Торкніться дня, щоб побачити його хронологію.", 12, Ui.MUTED))
        }, Ui.matchWidth())
    }

    private fun nav(label: String, description: String, onClick: () -> Unit): TextView =
        Ui.text(this, label, 22, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = Ui.pressable(context, Ui.BG, 12)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 44), Ui.dp(context, 44))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun fillAccounts() {
        accounts.removeAllViews()
        val list = prefs.accounts
        (accounts.parent as View).visibility = if (list.size > 1) View.VISIBLE else View.GONE
        for (a in list) {
            val on = a.id == accountId
            accounts.addView(Ui.text(this, a.label, 14, if (on) Ui.CARD else Ui.TEXT, bold = on).apply {
                background = Ui.pressable(context, if (on) Ui.TEXT else Ui.CARD, 999)
                setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
                minHeight = Ui.dp(context, 40)
                gravity = Gravity.CENTER
                isClickable = true
                isSelected = on
                setOnClickListener {
                    if (a.id == accountId) return@setOnClickListener
                    accountId = a.id
                    prefs.selectedAccountId = a.id
                    fillAccounts(); loadDay(); loadMonth()
                }
            })
        }
    }

    private fun setDay(d: LocalDate) {
        day = d
        loadDay()
        if (YearMonth.from(d) != month) { month = YearMonth.from(d); loadMonth() } else drawCalendar()
    }

    // ---- day ----

    private fun loadDay() {
        dayLabel.text = MainActivity.dayName(day)
        val acc = accountId ?: return
        val g = ++dayGeneration
        val requested = day
        dayInfo.text = "Завантаження…"
        events.removeAllViews()
        Thread {
            val r = runCatching { HistoryStore.day(this, acc, requested) }
            runOnUiThread {
                if (g != dayGeneration) return@runOnUiThread
                r.onSuccess { showDay(requested, it) }.onFailure { dayInfo.text = "Помилка: ${it.message}" }
            }
        }.start()
    }

    private fun showDay(d: LocalDate, points: List<SunlineApi.HistoryPoint>) {
        val dayStart = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val grid = points.map { it.timeMillis to it.reading.gridOn }
        chart.setData(dayStart, points.map { it.timeMillis to it.reading.batteryPercent?.toDouble() }, HistoryStats.segments(grid, until = now), "%", 100.0, Ui.BAT)
        chart.contentDescription = "Заряд АКБ за ${MainActivity.dayName(d)}"
        if (d == LocalDate.now() || d.isBefore(LocalDate.now())) {
            val out = HistoryStats.outages(grid, until = now)
            monthHours[d] = out.totalMs / 3_600_000.0
            if (YearMonth.from(d) == month) drawCalendar()
        }

        val out = HistoryStats.outages(grid, until = now)
        dayInfo.text = when {
            points.isEmpty() -> "Немає записів за цей день"
            out.count == 0 -> "Без відключень"
            else -> "Без світла: ${InverterData.formatHours(out.totalMs / 3_600_000.0)} · ${out.count} раз(и)"
        }

        events.removeAllViews()
        val list = HistoryStats.events(points.map { Triple(it.timeMillis, it.reading.gridOn, it.reading.batteryPercent) })
        for (e in list) events.addView(eventRow(e))
    }

    private fun eventRow(e: HistoryStats.Event): View {
        val c = this
        val (bg, fg, dot) = Ui.gridColors(e.gridOn)
        return Ui.hbox(c, 12).apply {
            background = Ui.rounded(c, bg, 14)
            setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 10))
            addView(Ui.text(c, Ui.time(e.timeMs), 16, Ui.TEXT, bold = true))
            addView(Ui.vbox(c).apply {
                addView(Ui.text(c, if (e.gridOn) "Світло з'явилося" else "Світло зникло", 15, fg, bold = true))
                addView(Ui.text(c, buildString {
                    append("АКБ ${e.batteryPercent?.let { "$it%" } ?: "—"}")
                    e.previousMs?.let {
                        append(if (e.gridOn) " · без світла " else " · світло було ")
                        append(InverterData.formatHours(it / 3_600_000.0))
                    }
                }, 13, Ui.MUTED))
            }, Ui.weight())
            addView(View(c).apply { background = Ui.rounded(c, dot, 999) }, LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10)))
        }
    }

    // ---- month ----

    private fun loadMonth() {
        monthLabel.text = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale("uk")).replaceFirstChar { it.uppercase() } +
            if (month.year != LocalDate.now().year) " ${month.year}" else ""
        val acc = accountId ?: return
        val g = ++generation
        val m = month
        monthHours.clear()
        val today = LocalDate.now()
        // Cached days first, without the network.
        for (dd in 1..m.lengthOfMonth()) {
            val d = m.atDay(dd)
            if (d.isAfter(today)) break
            HistoryStore.cached(this, acc, d)?.let { monthHours[d] = hours(d, it) }
        }
        drawCalendar()
        val have = monthHours.keys.toSet()
        Thread {
            for (dd in 1..m.lengthOfMonth()) {
                if (g != generation) return@Thread
                val d = m.atDay(dd)
                if (d.isAfter(today)) break
                if (d in have && d != today) continue
                val h = runCatching { hours(d, HistoryStore.day(this, acc, d)) }.getOrDefault(-1.0)
                runOnUiThread { if (g == generation) { monthHours[d] = h; drawCalendar() } }
            }
        }.start()
    }

    private fun hours(d: LocalDate, points: List<SunlineApi.HistoryPoint>): Double =
        if (points.isEmpty()) -2.0
        else HistoryStats.outages(points.map { it.timeMillis to it.reading.gridOn }, until = System.currentTimeMillis()).totalMs / 3_600_000.0

    private fun drawCalendar() {
        val c = this
        calendar.removeAllViews()
        calendar.addView(Ui.hbox(c).apply {
            for (n in listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Нд")) {
                addView(Ui.text(c, n, 12, Ui.MUTED).apply { gravity = Gravity.CENTER }, Ui.weight())
            }
        }, Ui.matchWidth())
        val first = month.atDay(1)
        val offset = first.dayOfWeek.value - 1
        val days = month.lengthOfMonth()
        val today = LocalDate.now()
        var cell = 0
        var row: LinearLayout? = null
        val total = ((offset + days + 6) / 7) * 7
        while (cell < total) {
            if (cell % 7 == 0) {
                row = Ui.hbox(c, 4)
                calendar.addView(row, Ui.matchWidth())
            }
            val dayNum = cell - offset + 1
            if (dayNum in 1..days) {
                val d = month.atDay(dayNum)
                row!!.addView(dayCell(d, monthHours[d], d.isAfter(today)), LinearLayout.LayoutParams(0, Ui.dp(c, 52), 1f))
            } else {
                row!!.addView(View(c), LinearLayout.LayoutParams(0, Ui.dp(c, 52), 1f))
            }
            cell++
        }
        val known = monthHours.filterKeys { YearMonth.from(it) == month }.values.filter { it >= 0 }
        val loadedAll = (1..days).map { month.atDay(it) }.filter { !it.isAfter(today) }.all { monthHours.containsKey(it) }
        monthInfo.text = buildString {
            val withOut = known.count { it > 0.01 }
            append("Без світла за місяць: ${InverterData.formatHours(known.sum())} · днів з відключеннями: $withOut")
            if (!loadedAll) append(" · завантаження…")
        }
    }

    private fun dayCell(d: LocalDate, h: Double?, future: Boolean): View {
        val c = this
        val selected = d == day
        val bg = when {
            future || h == null || h < 0 -> Ui.BG
            h < 0.01 -> Ui.BAT_BG
            h < 2 -> Color.parseColor("#FECACA")
            h < 6 -> Color.parseColor("#F87171")
            else -> Ui.RED
        }
        val strong = h != null && h >= 2
        val fg = if (strong) Ui.CARD else Ui.TEXT
        return Ui.vbox(c).apply {
            gravity = Gravity.CENTER
            background = if (selected) Ui.rounded(c, bg, 10, Ui.TEXT) else Ui.pressable(c, bg, 10)
            if (selected) (background as android.graphics.drawable.GradientDrawable).setStroke(Ui.dp(c, 2), Ui.TEXT)
            addView(Ui.text(c, d.dayOfMonth.toString(), 14, fg, bold = selected).apply { gravity = Gravity.CENTER })
            addView(Ui.text(c, when {
                future -> ""
                h == null -> "…"
                h == -1.0 -> "?"
                h < 0 -> "—"
                h < 0.01 -> "0"
                else -> "%.1f".format(h)
            }, 11, if (strong) Ui.CARD else Ui.MUTED).apply { gravity = Gravity.CENTER })
            contentDescription = when {
                future -> "${d.dayOfMonth}"
                h == null -> "${d.dayOfMonth}: завантаження"
                h == -1.0 -> "${d.dayOfMonth}: не вдалося завантажити"
                h < 0 -> "${d.dayOfMonth}: немає даних"
                else -> "${d.dayOfMonth}: без світла ${InverterData.formatHours(h)}"
            }
            if (!future) {
                isClickable = true
                setOnClickListener { setDay(d) }
            }
        }
    }

    companion object {
        const val EXTRA_DAY = "day"
    }
}
