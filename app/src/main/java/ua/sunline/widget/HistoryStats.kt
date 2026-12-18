package ua.sunline.widget

/** Outage figures for a day of history points. */
object HistoryStats {
    /** A point stands for the time until the next one, but no longer than this. */
    const val MAX_STEP_MS = 10 * 60_000L

    data class Outages(val totalMs: Long, val count: Int)

    data class Segment(val startMs: Long, val endMs: Long, val gridOn: Boolean?)

    /** Consecutive runs of the same grid state; gaps in the data end a run. */
    fun segments(points: List<Pair<Long, Boolean?>>, until: Long = Long.MAX_VALUE): List<Segment> {
        val result = ArrayList<Segment>()
        for ((i, p) in points.withIndex()) {
            val next = points.getOrNull(i + 1)?.first ?: minOf(until, p.first + MAX_STEP_MS)
            val end = minOf(next, p.first + MAX_STEP_MS)
            val last = result.lastOrNull()
            if (last != null && last.gridOn == p.second && last.endMs == p.first) {
                result[result.size - 1] = last.copy(endMs = end)
            } else {
                result.add(Segment(p.first, end, p.second))
            }
        }
        return result
    }

    fun outages(points: List<Pair<Long, Boolean?>>, until: Long = Long.MAX_VALUE): Outages {
        var total = 0L
        var count = 0
        var prevOn: Boolean? = null
        for (s in segments(points, until)) {
            if (s.gridOn == false) {
                total += s.endMs - s.startMs
                if (prevOn != false) count++
            }
            prevOn = s.gridOn ?: prevOn
        }
        return Outages(total, count)
    }

    /** Energy in Wh from power samples, each standing for up to [MAX_STEP_MS]. */
    fun energyWh(values: List<Pair<Long, Double?>>): Double {
        var wh = 0.0
        for (i in 0 until values.size - 1) {
            val (t, v) = values[i]
            val dt = minOf(values[i + 1].first - t, MAX_STEP_MS)
            if (v != null && v > 0) wh += v * dt / 3_600_000.0
        }
        return wh
    }

    /** A change of the grid state during the day. */
    data class Event(
        val timeMs: Long,
        val gridOn: Boolean,
        val batteryPercent: Int?,
        /** How long the previous state lasted, if it started within the data. */
        val previousMs: Long?,
    )

    /** Grid off/on changes, in order. Short gaps without data do not count as a change. */
    fun events(points: List<Triple<Long, Boolean?, Int?>>): List<Event> {
        val result = ArrayList<Event>()
        var state: Boolean? = null
        var since: Long? = null
        for ((t, on, soc) in points) {
            if (on == null) continue
            if (state == null) { state = on; continue }
            if (on != state) {
                result.add(Event(t, on, soc, since?.let { t - it }))
                state = on
                since = t
            }
        }
        return result
    }
}
