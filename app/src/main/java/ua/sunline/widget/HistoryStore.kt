package ua.sunline.widget

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.time.LocalDate

/**
 * Day history per account. Past days never change, so they are kept in
 * files; today is kept in memory for a few minutes. This makes the month
 * calendar cheap after the first look.
 */
object HistoryStore {
    private const val TODAY_TTL_MS = 3 * 60_000L
    private val todayCache = HashMap<String, Pair<Long, List<SunlineApi.HistoryPoint>>>()

    /** Blocking. */
    fun day(context: Context, accountId: String, day: LocalDate): List<SunlineApi.HistoryPoint> {
        val today = LocalDate.now()
        val key = "$accountId/$day"
        if (day == today) {
            synchronized(todayCache) {
                todayCache[key]?.let { (at, pts) -> if (System.currentTimeMillis() - at < TODAY_TTL_MS) return pts }
            }
        } else {
            file(context, accountId, day).takeIf { it.exists() }?.let { f ->
                runCatching { return decode(f.readText()) }
            }
        }
        val prefs = Prefs(context)
        val points = Repository.withLogin(prefs, accountId) { api, login ->
            val id = Repository.currentDevice(prefs, accountId, Repository.devices(prefs, accountId)).id
            api.history(login, id, day)
        }
        if (day == today) {
            synchronized(todayCache) { todayCache[key] = System.currentTimeMillis() to points }
        } else if (day < today) {
            runCatching {
                val f = file(context, accountId, day)
                f.parentFile?.mkdirs()
                f.writeText(encode(points))
            }
        }
        return points
    }

    /** Only what is cached; never touches the network. */
    fun cached(context: Context, accountId: String, day: LocalDate): List<SunlineApi.HistoryPoint>? {
        if (day == LocalDate.now()) synchronized(todayCache) { return todayCache["$accountId/$day"]?.second }
        val f = file(context, accountId, day)
        return if (f.exists()) runCatching { decode(f.readText()) }.getOrNull() else null
    }

    fun forget(context: Context, accountId: String) {
        File(context.filesDir, "history/$accountId").deleteRecursively()
        synchronized(todayCache) { todayCache.keys.removeAll { it.startsWith("$accountId/") } }
    }

    private fun file(context: Context, accountId: String, day: LocalDate) =
        File(context.filesDir, "history/$accountId/$day.json")

    // [time, grid (-1/0/1), soc, load, pv, acV*10, batV*10] per point, -1 = none
    internal fun encode(points: List<SunlineApi.HistoryPoint>): String {
        val arr = JSONArray()
        for (p in points) {
            val r = p.reading
            arr.put(JSONArray().apply {
                put(p.timeMillis)
                put(when (r.gridOn) { true -> 1; false -> 0; null -> -1 })
                put(r.batteryPercent ?: -1)
                put(r.loadW ?: -1)
                put(r.pvW ?: -1)
                put(r.acVoltage?.let { Math.round(it * 10) } ?: -1)
                put(r.batteryVoltage?.let { Math.round(it * 10) } ?: -1)
            })
        }
        return arr.toString()
    }

    internal fun decode(text: String): List<SunlineApi.HistoryPoint> {
        val arr = JSONArray(text)
        return (0 until arr.length()).map { i ->
            val a = arr.getJSONArray(i)
            fun int(k: Int) = a.getLong(k).toInt().takeIf { it >= 0 }
            SunlineApi.HistoryPoint(
                a.getLong(0),
                Reading(
                    gridOn = when (a.getInt(1)) { 1 -> true; 0 -> false; else -> null },
                    acVoltage = int(5)?.let { it / 10.0 },
                    batteryPercent = int(2),
                    batteryVoltage = int(6)?.let { it / 10.0 },
                    loadW = int(3),
                    pvW = int(4),
                    workState = null,
                    statusBits = null,
                ),
            )
        }
    }
}
