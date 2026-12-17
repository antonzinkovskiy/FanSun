package ua.sunline.widget

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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

        /** errno the backend returns when the token is missing/expired. */
        const val ERRNO_NOT_LOGGED_IN = 501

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
