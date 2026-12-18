package ua.sunline.widget

import android.content.Context
import org.json.JSONObject

/** App settings and the last fetched values, in private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("sunline", Context.MODE_PRIVATE)

    var server: String
        get() = sp.getString("server", SunlineApi.SERVER_1)!!
        set(v) = sp.edit().putString("server", v).apply()

    var account: String
        get() = sp.getString("account", "")!!
        set(v) = sp.edit().putString("account", v).apply()

    /** md5 of the password (what the server expects), never the password itself. */
    var passwordMd5: String
        get() = sp.getString("password_md5", "")!!
        set(v) = sp.edit().putString("password_md5", v).apply()

    var token: String
        get() = sp.getString("token", "")!!
        set(v) = sp.edit().putString("token", v).apply()

    var nickName: String
        get() = sp.getString("nick", "")!!
        set(v) = sp.edit().putString("nick", v).apply()

    var deviceId: String
        get() = sp.getString("device_id", "")!!
        set(v) = sp.edit().putString("device_id", v).apply()

    var capacityKwh: Double
        get() = sp.getFloat("capacity_kwh", 5.12f).toDouble()
        set(v) = sp.edit().putFloat("capacity_kwh", v.toFloat()).apply()

    var minSocPercent: Int
        get() = sp.getInt("min_soc", 10)
        set(v) = sp.edit().putInt("min_soc", v).apply()

    /** Live mode: keep an MQTT connection open in a foreground service. */
    var liveEnabled: Boolean
        get() = sp.getBoolean("live", false)
        set(v) = sp.edit().putBoolean("live", v).apply()

    /** Notify when the grid goes off / comes back. */
    var gridNotify: Boolean
        get() = sp.getBoolean("grid_notify", true)
        set(v) = sp.edit().putBoolean("grid_notify", v).apply()

    /** In live mode: ask the inverter for data if it has been silent this long. */
    var pollMinutes: Int
        get() = sp.getInt("poll_min", 3)
        set(v) = sp.edit().putInt("poll_min", v).apply()

    /** Debounced grid state, see [GridNotifier]. */
    var gridState: GridState
        get() = GridState(
            confirmed = sp.getInt("grid_confirmed", -1).let { if (it < 0) null else it == 1 },
            candidate = sp.getInt("grid_candidate", -1).let { if (it < 0) null else it == 1 },
            count = sp.getInt("grid_count", 0),
            since = sp.getLong("grid_since", 0L),
        )
        set(v) = sp.edit()
            .putInt("grid_confirmed", v.confirmed?.let { if (it) 1 else 0 } ?: -1)
            .putInt("grid_candidate", v.candidate?.let { if (it) 1 else 0 } ?: -1)
            .putInt("grid_count", v.count)
            .putLong("grid_since", v.since)
            .apply()

    val isConfigured: Boolean get() = account.isNotEmpty() && passwordMd5.isNotEmpty()

    var snapshot: Snapshot?
        get() = sp.getString("snapshot", null)?.let { runCatching { Snapshot.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = sp.edit().putString("snapshot", v?.toJson()?.toString()).apply()
}

/** What the widget shows. */
data class Snapshot(
    val gridOn: Boolean?,
    val batteryPercent: Int?,
    val loadW: Int?,
    val runtimeHours: Double?,
    val online: Boolean,
    val dataTime: String?,
    val fetchedAt: Long,
    val error: String?,
    val debug: String,
    // Extra values used by the 4×2 widget.
    val pvW: Int? = null,
    val gridVoltage: Double? = null,
    val batteryVoltage: Double? = null,
    /** Where the values came from: [SOURCE_SERVER] or [SOURCE_LIVE]. */
    val source: String = SOURCE_SERVER,
) {
    val isLive: Boolean get() = source == SOURCE_LIVE

    fun toJson(): JSONObject = JSONObject().apply {
        put("gridOn", gridOn ?: JSONObject.NULL)
        put("bat", batteryPercent ?: JSONObject.NULL)
        put("load", loadW ?: JSONObject.NULL)
        put("hours", runtimeHours?.let { if (it.isInfinite()) -1.0 else it } ?: JSONObject.NULL)
        put("online", online)
        put("dataTime", dataTime ?: JSONObject.NULL)
        put("fetchedAt", fetchedAt)
        put("error", error ?: JSONObject.NULL)
        put("debug", debug)
        put("pv", pvW ?: JSONObject.NULL)
        put("gridV", gridVoltage ?: JSONObject.NULL)
        put("batV", batteryVoltage ?: JSONObject.NULL)
        put("source", source)
    }

    companion object {
        const val SOURCE_SERVER = "сервер"
        const val SOURCE_LIVE = "MQTT наживо"

        fun fromJson(o: JSONObject) = Snapshot(
            gridOn = if (o.isNull("gridOn")) null else o.getBoolean("gridOn"),
            batteryPercent = if (o.isNull("bat")) null else o.getInt("bat"),
            loadW = if (o.isNull("load")) null else o.getInt("load"),
            runtimeHours = if (o.isNull("hours")) null else o.getDouble("hours").let { if (it < 0) Double.POSITIVE_INFINITY else it },
            online = o.optBoolean("online"),
            dataTime = if (o.isNull("dataTime")) null else o.getString("dataTime"),
            fetchedAt = o.optLong("fetchedAt"),
            error = if (o.isNull("error")) null else o.getString("error"),
            debug = o.optString("debug"),
            pvW = if (o.isNull("pv") || !o.has("pv")) null else o.getInt("pv"),
            gridVoltage = if (o.isNull("gridV") || !o.has("gridV")) null else o.getDouble("gridV"),
            batteryVoltage = if (o.isNull("batV") || !o.has("batV")) null else o.getDouble("batV"),
            source = o.optString("source", SOURCE_SERVER),
        )
    }
}
