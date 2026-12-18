package ua.sunline.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One Sunline cloud account and the inverter chosen in it. */
data class Account(
    val id: String,
    /** Name shown in the app, e.g. "Дім" or "Дача". */
    val label: String,
    val server: String = SunlineApi.SERVER_1,
    val account: String = "",
    /** md5 of the password (what the server expects), never the password itself. */
    val passwordMd5: String = "",
    val token: String = "",
    val nickName: String = "",
    val deviceId: String = "",
    val capacityKwh: Double = 5.12,
    val minSocPercent: Int = 10,
) {
    val isConfigured: Boolean get() = account.isNotEmpty() && passwordMd5.isNotEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("label", label).put("server", server)
        .put("account", account).put("password_md5", passwordMd5)
        .put("token", token).put("nick", nickName).put("device_id", deviceId)
        .put("capacity_kwh", capacityKwh).put("min_soc", minSocPercent)

    companion object {
        fun newId(): String = UUID.randomUUID().toString().take(8)

        fun fromJson(o: JSONObject) = Account(
            id = o.getString("id"),
            label = o.optString("label", "Інвертор"),
            server = o.optString("server", SunlineApi.SERVER_1),
            account = o.optString("account"),
            passwordMd5 = o.optString("password_md5"),
            token = o.optString("token"),
            nickName = o.optString("nick"),
            deviceId = o.optString("device_id"),
            capacityKwh = o.optDouble("capacity_kwh", 5.12),
            minSocPercent = o.optInt("min_soc", 10),
        )
    }
}

/** Accounts, app settings and the last fetched values, in private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("sunline", Context.MODE_PRIVATE)

    init {
        migrateSingleAccount()
    }

    // ---- accounts -----------------------------------------------------------

    val accounts: List<Account>
        get() {
            val arr = runCatching { JSONArray(sp.getString("accounts", "[]")) }.getOrDefault(JSONArray())
            return (0 until arr.length()).mapNotNull { runCatching { Account.fromJson(arr.getJSONObject(it)) }.getOrNull() }
        }

    private fun writeAccounts(list: List<Account>) {
        sp.edit().putString("accounts", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).commit()
    }

    val configuredAccounts: List<Account> get() = accounts.filter { it.isConfigured }

    /** The account with [id], or the first one if there is no such account. */
    fun account(id: String?): Account? = accounts.let { list -> list.firstOrNull { it.id == id } ?: list.firstOrNull() }

    /** Adds or replaces an account (matched by id). */
    fun saveAccount(a: Account) = synchronized(LOCK) {
        val list = accounts.toMutableList()
        val i = list.indexOfFirst { it.id == a.id }
        if (i >= 0) list[i] = a else list.add(a)
        writeAccounts(list)
    }

    /** Read-modify-write of one account; safe against concurrent token updates. */
    fun updateAccount(id: String, change: (Account) -> Account) = synchronized(LOCK) {
        val list = accounts.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) {
            list[i] = change(list[i])
            writeAccounts(list)
        }
    }

    fun removeAccount(id: String) = synchronized(LOCK) {
        writeAccounts(accounts.filter { it.id != id })
        sp.edit().remove("snapshot_$id").remove("grid_$id").apply()
    }

    /** True if there is at least one account with a login. */
    val isConfigured: Boolean get() = accounts.any { it.isConfigured }

    // ---- per-account data -------------------------------------------------

    fun snapshot(accountId: String): Snapshot? =
        sp.getString("snapshot_$accountId", null)?.let { runCatching { Snapshot.fromJson(JSONObject(it)) }.getOrNull() }

    fun setSnapshot(accountId: String, s: Snapshot?) {
        sp.edit().putString("snapshot_$accountId", s?.toJson()?.toString()).apply()
    }

    fun gridState(accountId: String): GridState =
        sp.getString("grid_$accountId", null)?.let { runCatching { GridState.fromJson(JSONObject(it)) }.getOrNull() }
            ?: GridState.EMPTY

    fun setGridState(accountId: String, s: GridState) {
        sp.edit().putString("grid_$accountId", s.toJson().toString()).apply()
    }

    // ---- widgets ------------------------------------------------------------

    /** Which account a home-screen widget shows (null = the first account). */
    fun widgetAccount(widgetId: Int): String? = sp.getString("widget_$widgetId", null)

    fun setWidgetAccount(widgetId: Int, accountId: String) {
        sp.edit().putString("widget_$widgetId", accountId).apply()
    }

    fun forgetWidget(widgetId: Int) {
        sp.edit().remove("widget_$widgetId").apply()
    }

    // ---- app settings -----------------------------------------------------

    /** Live mode: keep MQTT connections open in a foreground service. */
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

    /** Account shown on the main screen. */
    var selectedAccountId: String?
        get() = sp.getString("selected_account", null)
        set(v) = sp.edit().putString("selected_account", v).apply()

    /** Versions up to 0.6 kept one account in flat keys: turn it into the first account. */
    private fun migrateSingleAccount(): Unit = synchronized(LOCK) {
        if (sp.contains("accounts")) return
        val login = sp.getString("account", "") ?: ""
        if (login.isEmpty()) {
            writeAccounts(emptyList())
            return
        }
        val id = Account.newId()
        val a = Account(
            id = id,
            label = "Мій інвертор",
            server = sp.getString("server", SunlineApi.SERVER_1)!!,
            account = login,
            passwordMd5 = sp.getString("password_md5", "")!!,
            token = sp.getString("token", "")!!,
            nickName = sp.getString("nick", "")!!,
            deviceId = sp.getString("device_id", "")!!,
            capacityKwh = sp.getFloat("capacity_kwh", 5.12f).toDouble(),
            minSocPercent = sp.getInt("min_soc", 10),
        )
        val old = GridState(
            confirmed = sp.getInt("grid_confirmed", -1).let { if (it < 0) null else it == 1 },
            candidate = null, count = 0,
            since = sp.getLong("grid_since", 0L),
        )
        val e = sp.edit()
        sp.getString("snapshot", null)?.let { e.putString("snapshot_$id", it) }
        e.putString("grid_$id", old.toJson().toString())
        for (k in listOf("server", "account", "password_md5", "token", "nick", "device_id", "capacity_kwh",
            "min_soc", "snapshot", "grid_confirmed", "grid_candidate", "grid_count", "grid_since")) e.remove(k)
        e.putString("accounts", JSONArray().put(a.toJson()).toString())
        e.commit()
        Unit
    }

    companion object {
        private val LOCK = Any()
    }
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

        val EMPTY = Snapshot(null, null, null, null, false, null, 0L, null, "")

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
