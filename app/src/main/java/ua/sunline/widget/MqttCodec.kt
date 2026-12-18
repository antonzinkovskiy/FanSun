package ua.sunline.widget

import java.io.ByteArrayOutputStream

/** The few MQTT 3.1.1 packets the live mode needs, encoded/decoded by hand. */
object MqttCodec {
    const val CONNECT = 1
    const val CONNACK = 2
    const val PUBLISH = 3
    const val PUBACK = 4
    const val SUBSCRIBE = 8
    const val SUBACK = 9
    const val PINGREQ = 12
    const val PINGRESP = 13
    const val DISCONNECT = 14

    class Packet(val type: Int, val flags: Int, val body: ByteArray)

    class Publish(val topic: String, val payload: ByteArray, val qos: Int, val packetId: Int?)

    fun connect(clientId: String, username: String?, password: String?, keepAliveSec: Int): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(str("MQTT"))
        body.write(4) // protocol level 3.1.1
        var flags = 0x02 // clean session
        if (username != null) flags = flags or 0x80
        if (password != null) flags = flags or 0x40
        body.write(flags)
        body.write((keepAliveSec shr 8) and 0xFF)
        body.write(keepAliveSec and 0xFF)
        body.write(str(clientId))
        if (username != null) body.write(str(username))
        if (password != null) body.write(str(password))
        return packet(CONNECT shl 4, body.toByteArray())
    }

    fun subscribe(packetId: Int, topic: String, qos: Int = 0): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        body.write(str(topic))
        body.write(qos)
        return packet((SUBSCRIBE shl 4) or 0x02, body.toByteArray())
    }

    fun puback(packetId: Int): ByteArray =
        byteArrayOf((PUBACK shl 4).toByte(), 2, (packetId shr 8).toByte(), packetId.toByte())

    fun pingreq(): ByteArray = byteArrayOf((PINGREQ shl 4).toByte(), 0)

    fun disconnect(): ByteArray = byteArrayOf((DISCONNECT shl 4).toByte(), 0)

    fun parsePublish(p: Packet): Publish {
        val b = p.body
        val topicLen = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
        val topic = String(b, 2, topicLen, Charsets.UTF_8)
        var pos = 2 + topicLen
        val qos = (p.flags shr 1) and 3
        var id: Int? = null
        if (qos > 0) {
            id = ((b[pos].toInt() and 0xFF) shl 8) or (b[pos + 1].toInt() and 0xFF)
            pos += 2
        }
        return Publish(topic, b.copyOfRange(pos, b.size), qos, id)
    }

    fun encodeLength(length: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var x = length
        do {
            var digit = x % 128
            x /= 128
            if (x > 0) digit = digit or 0x80
            out.write(digit)
        } while (x > 0)
        return out.toByteArray()
    }

    private fun packet(header: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(encodeLength(body.size))
        out.write(body)
        return out.toByteArray()
    }

    private fun str(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf((bytes.size shr 8).toByte(), bytes.size.toByte()) + bytes
    }

    /** Splits a byte stream (WebSocket messages may split or join packets) into packets. */
    class Parser {
        private var buf = ByteArray(0)

        fun feed(data: ByteArray): List<Packet> {
            buf += data
            val result = ArrayList<Packet>()
            while (true) {
                if (buf.size < 2) break
                var multiplier = 1
                var length = 0
                var pos = 1
                var complete = false
                while (pos < buf.size && pos <= 4) {
                    val d = buf[pos].toInt() and 0xFF
                    length += (d and 0x7F) * multiplier
                    multiplier *= 128
                    pos++
                    if (d and 0x80 == 0) { complete = true; break }
                }
                if (!complete) {
                    if (pos > 4) throw IllegalStateException("Bad MQTT length")
                    break
                }
                if (buf.size < pos + length) break
                val h = buf[0].toInt() and 0xFF
                result.add(Packet(h shr 4, h and 0x0F, buf.copyOfRange(pos, pos + length)))
                buf = buf.copyOfRange(pos + length, buf.size)
            }
            return result
        }
    }
}
