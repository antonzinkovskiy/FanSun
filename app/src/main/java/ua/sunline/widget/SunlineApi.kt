package ua.sunline.widget

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Client for the Sunline cloud API, the same one the original app uses
 * (a litemall-based backend). All calls are POST with a JSON body; the
 * response looks like {"errno":0,"errmsg":"...","data":{...}}.
 */
class SunlineApi(private val baseUrl: String) {

    class ApiException(val errno: Int, message: String) : IOException(message)

    data class Login(val token: String, val nickName: String)

    data class Device(
        val id: String,
        val name: String,
        val online: Boolean,
        val lastData: String?,
        val lastDataTime: String?,
    )

    /** [passwordMd5] = md5 hex of the password, as the original app sends it. */
    fun login(account: String, passwordMd5: String): Login {
        val body = JSONObject()
        body.put(accountField(account), account)
        body.put("password", passwordMd5)
        val data = post("wx/auth/login", body, token = null).getJSONObject("data")
        val token = data.getString("token")
        val nick = data.getJSONObject("userInfo").optString("nickName", account)
        return Login(token, nick)
    }

    /**
     * Creates a Sunline account, like the original app's sign-up screen:
     * {username, password: md5, email}. The original app rejects a username
     * that looks like an email and passwords shorter than 6 characters.
     */
    fun register(username: String, passwordMd5: String, email: String) {
        val body = JSONObject()
            .put("username", username)
            .put("password", passwordMd5)
            .put("email", email)
        post("wx/auth/register", body, token = null)
    }

    /** Deletes the Sunline account, as "Delete account" in the original app does. */
    fun unregister(login: Login) {
        post("wx/auth/unregister", JSONObject().put("userId", login.nickName), login.token)
    }

    /** Binds an inverter (its Wi-Fi module's device id) to the account. */
    fun bindDevice(login: Login, deviceId: String) {
        val body = JSONObject().put("userId", login.nickName).put("devId", deviceId)
        post("wx/device/bindDevice", body, login.token)
    }

    fun devices(login: Login): List<Device> {
        val body = JSONObject().put("userId", login.nickName)
        val data = post("wx/device/findBindDeviceList", body, login.token).getJSONObject("data")
        val list = data.optJSONArray("bindDeviceList") ?: JSONArray()
        val last = data.optJSONArray("bindDeviceLastData") ?: JSONArray()

        val lastById = HashMap<String, JSONObject>()
        for (i in 0 until last.length()) {
            val o = last.optJSONObject(i) ?: continue
            val id = o.optString("deviceId", o.optString("device_id"))
            if (id.isNotEmpty()) lastById[id] = o
        }
        val result = ArrayList<Device>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val id = o.optString("device_id", o.optString("deviceId"))
            if (id.isEmpty()) continue
            val name = firstNonEmpty(o, "device_name", "deviceName", "nickName", "name") ?: id
            val lastObj = lastById[id]
            result.add(
                Device(
                    id = id,
                    name = name,
                    online = o.optString("status") == "online",
                    lastData = lastObj?.optString("deviceData")?.takeIf { it.isNotEmpty() },
                    lastDataTime = lastObj?.let { firstNonEmpty(it, "dataTime", "updateTime", "addTime") },
                )
            )
        }
        return result
    }

    /** Asks the inverter (through the cloud) to report fresh data on MQTT "<devId>/up". */
    fun requestFreshData(login: Login, deviceId: String) {
        val body = JSONObject()
            .put("userId", login.nickName)
            .put("devId", deviceId)
            .put("action", InverterData.readRequestAction())
        post("wx/device/control", body, login.token)
    }

    /** Sends a raw Modbus command ("5-6-…", decimal bytes) to the inverter through the cloud. */
    fun control(login: Login, deviceId: String, action: String) {
        val body = JSONObject()
            .put("userId", login.nickName)
            .put("devId", deviceId)
            .put("action", action)
        post("wx/device/control", body, login.token)
    }

    data class HistoryPoint(val timeMillis: Long, val reading: Reading)

    /** Stored 5-minute records for one local calendar day, oldest first. */
    fun history(login: Login, deviceId: String, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<HistoryPoint> {
        val start = day.atStartOfDay(zone).withZoneSameInstant(SERVER_ZONE).toLocalDateTime()
        val end = day.atTime(23, 59, 59).atZone(zone).withZoneSameInstant(SERVER_ZONE).toLocalDateTime()
        val body = JSONObject()
            .put("userId", login.nickName)
            .put("devId", deviceId)
            .put("start_time", start.format(REQUEST_TIME))
            .put("end_time", end.format(REQUEST_TIME))
        val data = post("wx/device/findDevInfoListByTime", body, login.token).optJSONObject("data")
        val list = data?.optJSONArray("list") ?: JSONArray()
        val points = ArrayList<HistoryPoint>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val time = parseServerTime(o.optString("dataTime")) ?: continue
            val raw = o.optString("deviceData").takeIf { it.isNotEmpty() } ?: continue
            val reading = runCatching { InverterData.toReading(InverterData.parseRegisters(raw)) }.getOrNull() ?: continue
            points.add(HistoryPoint(time, reading))
        }
        points.sortBy { it.timeMillis }
        return points
    }

    private fun post(path: String, body: JSONObject, token: String?): JSONObject {
        val conn = URL(baseUrl.trimEnd('/') + "/" + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json")
            if (token != null) conn.setRequestProperty("X-Litemall-Token", token)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code")
            val json = JSONObject(text)
            val errno = json.optInt("errno", 0)
            if (errno != 0) throw ApiException(errno, json.optString("errmsg", "errno $errno"))
            return json
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val SERVER_1 = "http://47.99.135.189:8080/"
        const val SERVER_2 = "http://47.91.125.67:8080/"

        /** The backend stores and expects times in China time (UTC+8). */
        val SERVER_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
        private val REQUEST_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

        /** "2026-12-17 14:05:00" (or with 'T') in server time -> epoch millis. */
        fun parseServerTime(text: String?): Long? {
            if (text.isNullOrBlank() || text == "null") return null
            text.toLongOrNull()?.let { return if (it < 100_000_000_000L) it * 1000 else it }
            val t = text.trim().replace('T', ' ').substringBefore('.')
            return runCatching {
                LocalDateTime.parse(t, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    .atZone(SERVER_ZONE).toInstant().toEpochMilli()
            }.getOrNull()
        }

        /** errno the backend returns when the token is missing/expired. */
        const val ERRNO_NOT_LOGGED_IN = 501

        /** Returns an error text for the sign-up form, or null if it is valid. */
        fun validateRegistration(username: String, email: String, password: String, repeat: String): String? = when {
            username.isEmpty() -> "Введіть логін"
            Regex("^.+@.+\\..+$").matches(username) -> "Логін не може бути email-адресою"
            password.length < 6 -> "Пароль має бути не коротший за 6 символів"
            password != repeat -> "Паролі не збігаються"
            !Regex("^.+@.+\\..+$").matches(email) -> "Введіть правильний email"
            else -> null
        }

        fun md5(text: String): String =
            MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /** Same rule as the original app: mobile / email / username. */
        fun accountField(account: String): String = when {
            Regex("^1[0-9]{10}$").matches(account) -> "mobile"
            Regex("^(\\w)+(\\.\\w+)*@(\\w)+((\\.\\w+)+)$").matches(account) -> "email"
            else -> "username"
        }

        private fun firstNonEmpty(o: JSONObject, vararg keys: String): String? {
            for (k in keys) {
                val v = o.optString(k)
                if (v.isNotEmpty() && v != "null") return v
            }
            return null
        }
    }
}
