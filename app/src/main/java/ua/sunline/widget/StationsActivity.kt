package ua.sunline.widget

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.content.res.ColorStateList

/** Start screen: every station (account) at a glance. */
class StationsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var refreshing = false

    private val ticker = object : Runnable {
        override fun run() { render(); main.postDelayed(this, 5_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this, Ui.BG, darkBg = false)
        prefs = Prefs(this)
        content = Ui.vbox(this, 12)
        setContentView(Ui.screen(this, Ui.padded(this, content), Ui.bottomBar(this, 0, null)))
    }

    override fun onResume() {
        super.onResume()
        prefs = Prefs(this)
        render()
        main.postDelayed(ticker, 5_000)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
    }

    private fun refresh() {
        if (refreshing || !prefs.isConfigured) return
        refreshing = true
        render()
        LiveService.poke(this)
        Thread {
            Repository.refreshAll(this)
            SunlineWidget.render(this)
            runOnUiThread { refreshing = false; render() }
        }.start()
    }

    private fun render() {
        val c = this
        content.removeAllViews()
        val accounts = prefs.accounts

        // Header.
        content.addView(Ui.hbox(c, 8).apply {
            addView(Ui.vbox(c).apply {
                addView(Ui.text(c, "Мої станції", 26, bold = true))
                val newest = accounts.mapNotNull { prefs.snapshot(it.id)?.fetchedAt?.takeIf { t -> t > 0 } }.maxOrNull()
                val n = accounts.size
                val word = when { n % 10 == 1 && n % 100 != 11 -> "акаунт"; n % 10 in 2..4 && n % 100 !in 12..14 -> "акаунти"; else -> "акаунтів" }
                addView(Ui.text(c, buildString {
                    append("$n $word")
                    if (refreshing) append(" · оновлення…") else if (newest != null) append(" · оновлено ${Ui.time(newest)}")
                }, 14, Ui.MUTED))
            }, Ui.weight())
            if (accounts.isNotEmpty()) {
                addView(Ui.iconButton(c, R.drawable.ic_refresh, "Оновити", Ui.CARD, Ui.TEXT) { refresh() })
            }
            addView(Ui.iconButton(c, R.drawable.ic_plus, "Додати станцію", Ui.TEXT, Ui.CARD) { addStation() })
        })

        if (accounts.isEmpty()) {
            content.addView(welcome())
            return
        }

        val offline = accounts.filter { prefs.snapshot(it.id)?.gridOn == false }
        if (offline.isNotEmpty()) {
            content.addView(Ui.card(c, Ui.RED, padDp = 14, gapDp = 2).apply {
                val names = offline.joinToString(", ") { it.label }
                addView(Ui.text(c, if (offline.size == 1) "Немає світла: $names" else "Немає світла на ${offline.size} станціях", 16, Ui.CARD, bold = true))
                val a = offline.first()
                val since = prefs.gridState(a.id).since
                val s = prefs.snapshot(a.id)
                addView(Ui.text(c, buildString {
                    if (since > 0) append("з ${Ui.time(since)} · ")
                    append("АКБ ${s?.batteryPercent ?: "—"}% · вистачить ${InverterData.formatHours(s?.runtimeHours)}")
                }, 14, Ui.RED_BG))
                background = Ui.pressable(c, Ui.RED, 18)
                isClickable = true
                setOnClickListener { open(a) }
            })
        }

        for (a in accounts) content.addView(stationCard(a))
    }

    private fun stationCard(a: Account): View {
        val c = this
        val s = prefs.snapshot(a.id)
        return Ui.card(c, gapDp = 12).apply {
            background = Ui.pressable(c, Ui.CARD, 20)
            isClickable = true
            contentDescription = "${a.label}: ${Ui.gridLabel(s?.gridOn)}, АКБ ${s?.batteryPercent ?: "невідомо"}%"
            setOnClickListener { open(a) }

            addView(Ui.hbox(c, 8).apply {
                addView(Ui.vbox(c).apply {
                    addView(Ui.text(c, a.label, 18, bold = true))
                    addView(Ui.text(c, when {
                        !a.isConfigured -> "не налаштовано"
                        s == null -> "немає даних"
                        s.error != null -> "⚠ ${s.error}"
                        else -> "${if (s.isLive) "наживо" else "сервер"} · ${Ui.time(s.fetchedAt)}"
                    }, 13, if (s?.error != null) Ui.RED_DARK else Ui.MUTED).apply { maxLines = 2 })
                }, Ui.weight())
                val (bg, fg, dot) = Ui.gridColors(s?.gridOn)
                addView(Ui.chip(c, Ui.gridLabel(s?.gridOn), bg, fg, dot))
            })

            // Charge.
            addView(Ui.hbox(c, 12).apply {
                addView(Ui.text(c, s?.batteryPercent?.let { "$it%" } ?: "—", 34, Ui.batteryColor(s?.batteryPercent), bold = true))
                addView(ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = s?.batteryPercent ?: 0
                    progressTintList = ColorStateList.valueOf(Ui.batteryColor(s?.batteryPercent))
                    progressBackgroundTintList = ColorStateList.valueOf(Ui.LINE)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(0, Ui.dp(c, 10), 1f))
            })

            addView(Ui.hbox(c, 8).apply {
                addView(mini("Навантаження", Ui.power(s?.loadW), Ui.LOAD_BG, Ui.LOAD_DARK), Ui.weight())
                addView(mini("Сонце", Ui.power(s?.pvW), Ui.PV_BG, Ui.AMBER_TEXT), Ui.weight())
                addView(mini("Вистачить", InverterData.formatHours(s?.runtimeHours), Ui.BAT_BG, Ui.BAT_DARK), Ui.weight())
            })
        }
    }

    private fun mini(caption: String, value: String, bg: Int, fg: Int): View =
        Ui.card(this, bg, radiusDp = 14, padDp = 10, gapDp = 2).apply {
            addView(Ui.text(context, caption, 12, fg))
            addView(Ui.text(context, value, 16, Ui.TEXT, bold = true).apply { maxLines = 1 })
        }

    private fun welcome(): View {
        val c = this
        return Ui.card(c, padDp = 20, gapDp = 12).apply {
            addView(Ui.text(c, "Вітаємо у FanSun", 22, bold = true))
            addView(Ui.text(c, "Додайте свій акаунт Sunline, щоб бачити, чи є світло, заряд батареї й на скільки його вистачить. Можна додати кілька акаунтів.", 15, Ui.MUTED))
            addView(Ui.button(c, "Увійти в акаунт Sunline", Ui.GRID, Ui.CARD) { login() }, Ui.matchWidth())
            addView(Ui.button(c, "Зареєструвати новий акаунт", Ui.GRID_BG, Ui.GRID_DARK) { register() }, Ui.matchWidth())
            addView(Ui.text(c, "Неофіційний застосунок, не пов'язаний із Sunline Technology.", 12, Ui.MUTED))
        }
    }

    private fun addStation() {
        AlertDialog.Builder(this)
            .setTitle("Додати станцію")
            .setItems(arrayOf("Увійти в існуючий акаунт Sunline", "Зареєструвати новий акаунт")) { _, which ->
                if (which == 0) login() else register()
            }
            .show()
    }

    private fun login() = startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_NEW, true))
    private fun register() = startActivity(Intent(this, RegisterActivity::class.java))

    private fun open(a: Account) {
        prefs.selectedAccountId = a.id
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ACCOUNT, a.id))
    }
}
