package ua.sunline.widget

import android.os.Handler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/**
 * Minimal MQTT 3.1.1 client over a WebSocket, like the mqtt.js client the
 * original app uses. All callbacks are posted to [handler].
 */
class MqttWsClient(
    private val url: String,
    private val clientId: String,
    private val username: String?,
    private val password: String?,
    private val keepAliveSec: Int,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onConnected()
        fun onMessage(topic: String, payload: ByteArray)
        fun onClosed(reason: String)
    }

    private val parser = MqttCodec.Parser()
    private var ws: WebSocket? = null
    private var closed = false
    private var nextPacketId = 1
    private var lastPong = 0L

    private val ping = object : Runnable {
        override fun run() {
            val socket = ws ?: return
            if (System.currentTimeMillis() - lastPong > keepAliveSec * 2500L) {
                fail("немає відповіді від брокера")
                return
            }
            socket.send(MqttCodec.pingreq().toByteString())
            handler.postDelayed(this, keepAliveSec * 1000L)
        }
    }

    fun connect() {
        val request = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(MqttCodec.connect(clientId, username, password, keepAliveSec).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val packets = try {
                    parser.feed(bytes.toByteArray())
                } catch (e: Exception) {
                    handler.post { fail("помилка протоколу") }
                    return
                }
                handler.post { packets.forEach { handle(webSocket, it) } }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                handler.post { fail("закрито ($code)") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                handler.post { fail(t.message ?: t.javaClass.simpleName) }
            }
        })
    }

    fun subscribe(topic: String) {
        val id = nextPacketId++
        if (nextPacketId > 0xFFFF) nextPacketId = 1
        ws?.send(MqttCodec.subscribe(id, topic).toByteString())
    }

    fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(ping)
        ws?.let {
            it.send(MqttCodec.disconnect().toByteString())
            it.close(1000, null)
        }
        ws = null
    }

    private fun handle(socket: WebSocket, p: MqttCodec.Packet) {
        if (closed) return
        lastPong = System.currentTimeMillis()
        when (p.type) {
            MqttCodec.CONNACK -> {
                val code = if (p.body.size >= 2) p.body[1].toInt() else -1
                if (code != 0) {
                    fail("брокер відмовив (код $code)")
                } else {
                    handler.removeCallbacks(ping)
                    handler.postDelayed(ping, keepAliveSec * 1000L)
                    listener.onConnected()
                }
            }
            MqttCodec.PUBLISH -> {
                val pub = MqttCodec.parsePublish(p)
                if (pub.qos == 1 && pub.packetId != null) socket.send(MqttCodec.puback(pub.packetId).toByteString())
                listener.onMessage(pub.topic, pub.payload)
            }
            else -> Unit // SUBACK, PINGRESP: nothing to do
        }
    }

    private fun fail(reason: String) {
        if (closed) return
        closed = true
        handler.removeCallbacks(ping)
        ws?.cancel()
        ws = null
        listener.onClosed(reason)
    }

    companion object {
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        fun brokerUrl(serverUrl: String): String {
            val host = serverUrl.substringAfter("://").substringBefore('/').substringBefore(':')
            return "ws://$host:8083/mqtt"
        }
    }
}
