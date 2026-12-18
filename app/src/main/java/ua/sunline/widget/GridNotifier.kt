package ua.sunline.widget

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Debounced grid state. [confirmed] is what the user was last told;
 * [candidate] is a different value seen [count] times in a row.
 */
data class GridState(
    val confirmed: Boolean?,
    val candidate: Boolean?,
    val count: Int,
    /** When [confirmed] last changed (epoch ms), 0 if unknown. */
    val since: Long,
) {
    companion object {
        val EMPTY = GridState(null, null, 0, 0L)

        /**
         * Feeds one reading. Returns the new state and whether the grid state
         * changed (= a notification is due). The very first value is taken
         * without notifying; a change needs [required] agreeing readings.
         */
        fun step(state: GridState, reading: Boolean?, now: Long, required: Int): Pair<GridState, Boolean> {
            if (reading == null) return state to false
            if (state.confirmed == null) return GridState(reading, null, 0, now) to false
            if (reading == state.confirmed) return state.copy(candidate = null, count = 0) to false
            val count = if (state.candidate == reading) state.count + 1 else 1
            return if (count >= required) {
                GridState(reading, null, 0, now) to true
            } else {
                state.copy(candidate = reading, count = count) to false
            }
        }
    }
}

object GridNotifier {
    const val CHANNEL_GRID = "grid"
    const val CHANNEL_LIVE = "live"
    private const val NOTIFY_GRID_ID = 2

    /**
     * Call with every new reading. [required] = how many agreeing readings
     * confirm a change (live frames come often, so 2; a server poll, 1).
     * Returns true if the reading is a not-yet-confirmed change, so the
     * caller may ask for a confirming reading soon.
     */
    @Synchronized
    fun onReading(context: Context, gridOn: Boolean?, batteryPercent: Int?, required: Int = 1): Boolean {
        val prefs = Prefs(context)
        val old = prefs.gridState
        val now = System.currentTimeMillis()
        val (state, changed) = GridState.step(old, gridOn, now, required)
        if (state != old) prefs.gridState = state
        if (changed && prefs.gridNotify) {
            notifyChange(context, state.confirmed == true, batteryPercent, prefs, durationMs = if (old.since > 0) now - old.since else null)
        }
        return state.candidate != null
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_GRID, "Світло зникло / з'явилося", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Сповіщення, коли в мережі зникає або з'являється напруга"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, "Режим наживо", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Постійне сповіщення, поки застосунок слухає інвертор"
                setShowBadge(false)
            }
        )
    }

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notifyChange(context: Context, gridOn: Boolean, batteryPercent: Int?, prefs: Prefs, durationMs: Long?) {
        if (!canNotify(context)) return
        ensureChannels(context)
        val title = if (gridOn) "💡 Світло з'явилося" else "🔌 Світло зникло"
        val text = buildString {
            if (durationMs != null && durationMs > 60_000) {
                append(if (gridOn) "Не було " else "Було ")
                append(InverterData.formatHours(durationMs / 3_600_000.0))
            }
            if (batteryPercent != null) {
                if (isNotEmpty()) append(" · ")
                append("АКБ $batteryPercent%")
                if (!gridOn) {
                    val load = prefs.snapshot?.loadW
                    val h = InverterData.runtimeHours(prefs.capacityKwh, batteryPercent, prefs.minSocPercent, load)
                    if (h != null) append(", вистачить на ${InverterData.formatHours(h)}")
                }
            }
        }
        val n = builder(context, CHANNEL_GRID)
            .setSmallIcon(if (gridOn) R.drawable.ic_grid_on else R.drawable.ic_grid_off)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFY_GRID_ID, n)
    }

    @Suppress("DEPRECATION")
    fun builder(context: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, channel)
        else Notification.Builder(context)

    fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 10,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
