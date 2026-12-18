package ua.sunline.widget

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Colors and small view builders shared by the app's screens. */
object Ui {
    val BG = Color.parseColor("#F3F5F9")
    val CARD = Color.WHITE
    val TEXT = Color.parseColor("#0F172A")
    val MUTED = Color.parseColor("#475569")
    val LINE = Color.parseColor("#E2E8F0")
    val PV = Color.parseColor("#F59E0B")
    val PV_DARK = Color.parseColor("#B45309")
    val PV_BG = Color.parseColor("#FEF3C7")
    val GRID = Color.parseColor("#2563EB")
    val GRID_DARK = Color.parseColor("#1D4ED8")
    val GRID_BG = Color.parseColor("#DBEAFE")
    val BAT = Color.parseColor("#16A34A")
    val BAT_DARK = Color.parseColor("#166534")
    val BAT_BG = Color.parseColor("#DCFCE7")
    val LOAD = Color.parseColor("#7C3AED")
    val LOAD_DARK = Color.parseColor("#6D28D9")
    val LOAD_BG = Color.parseColor("#EDE9FE")
    val RED = Color.parseColor("#DC2626")
    val RED_DARK = Color.parseColor("#B91C1C")
    val RED_BG = Color.parseColor("#FEE2E2")
    val AMBER_TEXT = Color.parseColor("#92400E")
    val NIGHT = Color.parseColor("#0B1020")
    val NIGHT_CARD = Color.parseColor("#141B2E")
    val NIGHT_MUTED = Color.parseColor("#94A3B8")

    fun dp(c: Context, v: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Number, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(c, radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(c, 1), strokeColor)
        }

    /** A rounded background with the touch ripple. */
    fun pressable(c: Context, color: Int, radiusDp: Number): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22000000")), rounded(c, color, radiusDp), rounded(c, Color.BLACK, radiusDp))

    fun text(c: Context, s: CharSequence, sizeSp: Number, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(c).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp.toFloat())
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

    fun vbox(c: Context, gapDp: Int = 0): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        if (gapDp > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(1, dp(c, gapDp)); setColor(Color.TRANSPARENT) }
        }
    }

    fun hbox(c: Context, gapDp: Int = 0): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (gapDp > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(dp(c, gapDp), 1); setColor(Color.TRANSPARENT) }
        }
    }

    fun card(c: Context, color: Int = CARD, radiusDp: Int = 20, padDp: Int = 16, gapDp: Int = 10): LinearLayout =
        vbox(c, gapDp).apply {
            background = rounded(c, color, radiusDp)
            val p = dp(c, padDp)
            setPadding(p, p, p, p)
        }

    fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    fun weight(w: Float = 1f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w)

    /** A small tile: caption over a value. */
    fun tile(c: Context, caption: String, value: String, valueColor: Int = TEXT): LinearLayout =
        card(c, padDp = 12, radiusDp = 16, gapDp = 2).apply {
            addView(text(c, caption, 12, MUTED))
            addView(text(c, value, 19, valueColor, bold = true))
        }

    /** A round icon button with a content description. */
    fun iconButton(c: Context, icon: Int, label: String, bg: Int, tint: Int, onClick: () -> Unit): ImageView =
        ImageView(c).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint)
            background = pressable(c, bg, 14)
            val p = dp(c, 11)
            setPadding(p, p, p, p)
            contentDescription = label
            layoutParams = LinearLayout.LayoutParams(dp(c, 44), dp(c, 44))
            setOnClickListener { onClick() }
        }

    /** A pill-shaped button. */
    fun button(c: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView =
        text(c, label, 15, fg, bold = true).apply {
            gravity = Gravity.CENTER
            background = pressable(c, bg, 14)
            minHeight = dp(c, 48)
            val p = dp(c, 14)
            setPadding(p, 0, p, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    /** A status chip: colored dot plus text. */
    fun chip(c: Context, label: String, bg: Int, fg: Int, dot: Int): LinearLayout = hbox(c, 6).apply {
        background = rounded(c, bg, 999)
        setPadding(dp(c, 10), dp(c, 5), dp(c, 10), dp(c, 5))
        addView(View(c).apply {
            background = rounded(c, dot, 999)
            layoutParams = LinearLayout.LayoutParams(dp(c, 8), dp(c, 8))
        })
        addView(text(c, label, 13, fg, bold = true))
    }

    /** Bottom navigation shared by the main screens. [active]: 0 stations, 1 charts, 2 settings. */
    fun bottomBar(a: Activity, active: Int, accountId: String?): LinearLayout = hbox(a).apply {
        setBackgroundColor(CARD)
        setPadding(dp(a, 8), dp(a, 4), dp(a, 8), dp(a, 4))
        val items = listOf(
            Triple(R.drawable.ic_list, "Станції", StationsActivity::class.java),
            Triple(R.drawable.ic_chart, "Графіки", ChartsActivity::class.java),
            Triple(R.drawable.ic_gear, "Налаштування", SettingsActivity::class.java),
        )
        for ((i, item) in items.withIndex()) {
            val (icon, label, cls) = item
            val color = if (i == active) GRID_DARK else MUTED
            addView(vbox(a).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(a, 52)
                background = pressable(a, CARD, 12)
                isClickable = true
                contentDescription = label
                addView(ImageView(a).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(color)
                    layoutParams = LinearLayout.LayoutParams(dp(a, 22), dp(a, 22)).apply { gravity = Gravity.CENTER_HORIZONTAL }
                })
                addView(text(a, label, 12, color, bold = i == active).apply { gravity = Gravity.CENTER })
                setOnClickListener {
                    if (i == active) return@setOnClickListener
                    val intent = android.content.Intent(a, cls)
                        .putExtra(MainActivity.EXTRA_ACCOUNT, accountId)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    a.startActivity(intent)
                }
            }, weight())
        }
    }

    /** Root of a screen: scrolling content plus an optional bottom bar. */
    fun screen(a: Activity, content: View, bottom: View?, bg: Int = BG): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
        fitsSystemWindows = true
        addView(android.widget.ScrollView(a).apply {
            isFillViewport = true
            addView(content)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (bottom != null) addView(bottom, matchWidth())
    }

    fun padded(c: Context, v: View, h: Int = 16, top: Int = 12, bottom: Int = 16): FrameLayout = FrameLayout(c).apply {
        setPadding(dp(c, h), dp(c, top), dp(c, h), dp(c, bottom))
        addView(v)
    }

    /** Status bar in the screen's color, with dark or light icons. */
    fun window(a: Activity, bg: Int, darkBg: Boolean) {
        @Suppress("DEPRECATION")
        a.window.statusBarColor = bg
        @Suppress("DEPRECATION")
        a.window.navigationBarColor = if (darkBg) bg else CARD
        @Suppress("DEPRECATION")
        a.window.decorView.systemUiVisibility = if (darkBg) 0
        else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    fun time(ms: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

    fun gridColors(gridOn: Boolean?): Triple<Int, Int, Int> = when (gridOn) {
        true -> Triple(BAT_BG, BAT_DARK, BAT)
        false -> Triple(RED_BG, Color.parseColor("#991B1B"), RED)
        null -> Triple(LINE, MUTED, MUTED)
    }

    fun gridLabel(gridOn: Boolean?): String = when (gridOn) {
        true -> "Світло є"
        false -> "Немає світла"
        null -> "Невідомо"
    }

    fun batteryColor(p: Int?): Int = when {
        p == null -> MUTED
        p <= 20 -> RED
        p <= 40 -> Color.parseColor("#D97706")
        else -> BAT
    }

    fun power(w: Int?): String = when {
        w == null -> "—"
        w >= 1000 -> "%.1f kW".format(w / 1000.0)
        else -> "$w W"
    }
}
