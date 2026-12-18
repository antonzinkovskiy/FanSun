package ua.sunline.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 4×1 widget. [SunlineWidget2x2] shares all logic, only the layout differs. */
open class SunlineWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context)
        schedulePeriodic(context)
        refreshNow(context)
    }

    override fun onEnabled(context: Context) {
        schedulePeriodic(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = Prefs(context)
        appWidgetIds.forEach { prefs.forgetWidget(it) }
    }

    override fun onDisabled(context: Context) {
        // Called when the last widget of *this* kind is removed; stop the
        // background refresh only if no widget of any kind is left.
        if (allWidgets(context).all { it.second.isEmpty() }) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            render(context, refreshing = true)
            LiveService.poke(context)
            refreshNow(context)
        }
    }

    companion object {
        const val ACTION_REFRESH = "ua.sunline.widget.REFRESH"
        private const val PERIODIC_WORK = "sunline-periodic"
        private const val ONESHOT_WORK = "sunline-now"

        private val netConstraint = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedulePeriodic(context: Context) {
            // 15 minutes is the shortest interval Android allows for background work.
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(netConstraint).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun refreshNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>().setConstraints(netConstraint).build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONESHOT_WORK, ExistingWorkPolicy.REPLACE, req)
        }

        /** Widget kinds and their layouts; both layouts use the same view ids. */
        private val KINDS = listOf(
            SunlineWidget::class.java to R.layout.widget_sunline,
            SunlineWidget2x2::class.java to R.layout.widget_sunline_2x2,
            SunlineWidget4x2::class.java to R.layout.widget_sunline_4x2,
        )

        private fun allWidgets(context: Context): List<Pair<Int, IntArray>> {
            val manager = AppWidgetManager.getInstance(context)
            return KINDS.map { (cls, layout) -> layout to manager.getAppWidgetIds(ComponentName(context, cls)) }
        }

        fun render(context: Context, refreshing: Boolean = false) {
            val manager = AppWidgetManager.getInstance(context)
            val prefs = Prefs(context)
            val accounts = prefs.accounts
            for ((layout, ids) in allWidgets(context)) {
                for (id in ids) {
                    val account = prefs.account(prefs.widgetAccount(id))
                    manager.updateAppWidget(id, buildViews(context, prefs, accounts.size, account, refreshing, layout))
                }
            }
        }

        private fun buildViews(
            context: Context, prefs: Prefs, accountCount: Int, account: Account?, refreshing: Boolean, layout: Int,
        ): RemoteViews {
            val v = RemoteViews(context.packageName, layout)
            val s = account?.let { prefs.snapshot(it.id) }

            // 1. Grid indicator
            when (s?.gridOn) {
                true -> v.setImageViewResource(R.id.grid_icon, R.drawable.ic_grid_on)
                false -> v.setImageViewResource(R.id.grid_icon, R.drawable.ic_grid_off)
                null -> v.setImageViewResource(R.id.grid_icon, R.drawable.ic_grid_unknown)
            }
            v.setTextViewText(
                R.id.grid_label,
                when (s?.gridOn) { true -> "є світло"; false -> "нема"; null -> "?" }
            )

            // 2. Battery %
            val bat = s?.batteryPercent
            v.setTextViewText(R.id.battery_value, bat?.let { "$it%" } ?: "—")
            v.setTextColor(
                R.id.battery_value,
                when {
                    bat == null -> Color.WHITE
                    bat <= 20 -> Color.parseColor("#FF6B6B")
                    bat <= 40 -> Color.parseColor("#FFC857")
                    else -> Color.parseColor("#7CE38B")
                }
            )

            // 3. Load W
            v.setTextViewText(R.id.load_value, s?.loadW?.let { "$it W" } ?: "—")

            // Extra views that exist only in the 4×2 layout (RemoteViews skips
            // actions for ids a layout does not have).
            v.setProgressBar(R.id.battery_bar, 100, (bat ?: 0).coerceIn(0, 100), false)
            v.setTextViewText(R.id.battery_sub, s?.batteryVoltage?.let { "АКБ · %.1f V".format(it) } ?: "АКБ")
            v.setTextViewText(R.id.grid_sub, s?.gridVoltage?.let { "%.0f V".format(it) } ?: "")
            v.setTextViewText(R.id.pv_value, s?.pvW?.let { formatPower(it) } ?: "—")

            // 4. Runtime
            v.setTextViewText(R.id.runtime_value, InverterData.formatHours(s?.runtimeHours))

            // Footer: time / status / error
            val status = when {
                refreshing -> "оновлення…"
                account == null || !account.isConfigured -> "натисніть, щоб налаштувати"
                s == null -> "немає даних"
                s.error != null -> "⚠ ${s.error}"
                !s.online -> "інвертор офлайн · ${time(s.fetchedAt)}"
                s.isLive -> "● наживо ${time(s.fetchedAt)}"
                else -> "оновлено ${time(s.fetchedAt)}"
            }
            // With several inverters, say which one this widget shows.
            val footer = if (accountCount > 1 && account != null) "${account.label} · $status" else status
            v.setTextViewText(R.id.footer, footer)
            v.setViewVisibility(R.id.footer, View.VISIBLE)

            // Tap = refresh (or open settings if not configured yet)
            val tap = if (account != null && account.isConfigured) {
                PendingIntent.getBroadcast(
                    context, 0,
                    Intent(context, SunlineWidget::class.java).setAction(ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else settingsIntent(context, account?.id)
            v.setOnClickPendingIntent(R.id.widget_root, tap)
            v.setOnClickPendingIntent(R.id.settings_button, settingsIntent(context, account?.id))
            return v
        }

        /** Opens the main screen on [accountId] (or the settings if nothing is set up yet). */
        private fun settingsIntent(context: Context, accountId: String?) = PendingIntent.getActivity(
            context, 1 + (accountId?.hashCode()?.and(0xFFFF) ?: 0),
            Intent(context, if (Prefs(context).isConfigured) MainActivity::class.java else StationsActivity::class.java)
                .putExtra(MainActivity.EXTRA_ACCOUNT, accountId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun formatPower(w: Int): String =
            if (w >= 1000) "%.1f kW".format(w / 1000.0) else "$w W"

        private fun time(ms: Long): String =
            if (ms == 0L) "—" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    }
}

/** 2×2 widget: same data and behaviour as [SunlineWidget], square layout. */
class SunlineWidget2x2 : SunlineWidget()

/** 4×2 widget: big battery tile plus grid, load, runtime and solar. */
class SunlineWidget4x2 : SunlineWidget()

class RefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        Repository.refreshAll(applicationContext)
        SunlineWidget.render(applicationContext)
        return Result.success()
    }
}
