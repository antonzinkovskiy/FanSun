package ua.sunline.widget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLogicTest {

    @Test
    fun readRequestMatchesOriginalApp() {
        // Verified against the original app's JS.
        assertEquals("5-3-17-149-0-69-10-103", InverterData.readRequestAction())
    }

    @Test
    fun mergesShortFrameOverFullOne() {
        val full = byteArrayOf(5, 3, 8, 1, 0, 2, 0, 3, 0, 4, 0, 0x11, 0x22)
        val short = byteArrayOf(5, 3, 4, 9, 0, 8, 0, 0x33, 0x44)
        val merged = InverterData.mergeFrame(full, short)
        assertArrayEquals(byteArrayOf(5, 3, 8, 9, 0, 8, 0, 3, 0, 4, 0, 0x11, 0x22), merged)
        val regs = InverterData.parseRegisters(merged.map { it.toInt() and 0xFF })
        assertEquals(9, regs[4501])
        assertEquals(4, regs[4504])
        // A full frame replaces the cache.
        assertArrayEquals(full, InverterData.mergeFrame(short, full))
    }

    @Test
    fun parsesServerTimeAsChinaTime() {
        // 2026-12-17 14:05:00 UTC+8 = 06:05:00 UTC
        assertEquals(1797487500000L, SunlineApi.parseServerTime("2026-12-17 14:05:00"))
        assertEquals(1797487500000L, SunlineApi.parseServerTime("2026-12-17T14:05:00.000"))
        assertEquals(1797487500000L, SunlineApi.parseServerTime("1797487500"))
        assertNull(SunlineApi.parseServerTime(""))
        assertNull(SunlineApi.parseServerTime("null"))
    }

    @Test
    fun gridDebounce() {
        var s = GridState.EMPTY
        var r = GridState.step(s, true, 1000, 2)
        assertFalse("first value never notifies", r.second)
        s = r.first
        assertEquals(true, s.confirmed)

        r = GridState.step(s, false, 2000, 2)
        assertFalse(r.second); assertEquals(false, r.first.candidate); s = r.first
        // A blip back to "on" cancels the candidate.
        r = GridState.step(s, true, 3000, 2); assertFalse(r.second); assertNull(r.first.candidate); s = r.first
        r = GridState.step(s, false, 4000, 2); assertFalse(r.second); s = r.first
        r = GridState.step(s, null, 4500, 2); assertFalse(r.second); s = r.first
        r = GridState.step(s, false, 5000, 2)
        assertTrue(r.second)
        assertEquals(false, r.first.confirmed)
        assertEquals(5000L, r.first.since)

        // required = 1 (server polls): change notifies at once.
        r = GridState.step(r.first, true, 6000, 1)
        assertTrue(r.second)
    }

    @Test
    fun mqttPacketsRoundTrip() {
        val connect = MqttCodec.connect("mqttjs_ab", "admin", "public", 120)
        assertEquals(0x10, connect[0].toInt() and 0xFF)
        assertEquals(connect.size - 2, connect[1].toInt())
        assertEquals(0xC2, connect[2 + 7].toInt() and 0xFF) // connect flags after "MQTT" + level

        assertArrayEquals(byteArrayOf(0x7F), MqttCodec.encodeLength(127))
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x01), MqttCodec.encodeLength(128))
        assertArrayEquals(byteArrayOf(0xC1.toByte(), 0x02), MqttCodec.encodeLength(321))

        // A PUBLISH (QoS 1) of 200 bytes, split across two messages, plus a PINGRESP.
        val topic = "ABC123/up".toByteArray()
        val payload = ByteArray(200) { it.toByte() }
        val body = byteArrayOf(0, topic.size.toByte()) + topic + byteArrayOf(0, 7) + payload
        val stream = byteArrayOf(0x32) + MqttCodec.encodeLength(body.size) + body + byteArrayOf(0xD0.toByte(), 0)
        val parser = MqttCodec.Parser()
        assertTrue(parser.feed(stream.copyOfRange(0, 50)).isEmpty())
        val packets = parser.feed(stream.copyOfRange(50, stream.size))
        assertEquals(2, packets.size)
        val pub = MqttCodec.parsePublish(packets[0])
        assertEquals("ABC123/up", pub.topic)
        assertEquals(1, pub.qos)
        assertEquals(7, pub.packetId)
        assertArrayEquals(payload, pub.payload)
        assertEquals(MqttCodec.PINGRESP, packets[1].type)
    }

    @Test
    fun outagesFromHistory() {
        val m = 60_000L
        // on 0..10, off 10..30 (5-min points), on after; then a 1-hour gap.
        val pts = listOf(
            0L to true, 5 * m to true, 10 * m to false, 15 * m to false, 20 * m to false, 25 * m to false,
            30 * m to true, 35 * m to true, 100 * m to false, 105 * m to true,
        )
        val out = HistoryStats.outages(pts)
        assertEquals(2, out.count)
        assertEquals(25 * m, out.totalMs) // 10..30 plus 100..105
        val segs = HistoryStats.segments(pts)
        assertEquals(false, segs[1].gridOn)
        assertEquals(10 * m, segs[1].startMs)
        assertEquals(30 * m, segs[1].endMs)
        assertNotNull(segs.last())
    }
}

class AccountJsonTest {
    @Test
    fun accountRoundTrip() {
        val a = Account(id = "ab12", label = "Дача", account = "u", passwordMd5 = "x", deviceId = "D1", capacityKwh = 10.24, minSocPercent = 20)
        assertEquals(a, Account.fromJson(org.json.JSONObject(a.toJson().toString())))
    }

    @Test
    fun gridStateRoundTrip() {
        val g = GridState(confirmed = false, candidate = true, count = 1, since = 123L)
        assertEquals(g, GridState.fromJson(org.json.JSONObject(g.toJson().toString())))
        assertEquals(GridState.EMPTY, GridState.fromJson(org.json.JSONObject(GridState.EMPTY.toJson().toString())))
    }
}
