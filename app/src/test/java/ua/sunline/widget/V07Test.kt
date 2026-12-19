package ua.sunline.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class V07Test {
    @Test
    fun registrationValidation() {
        assertEquals("Введіть логін", SunlineApi.validateRegistration("", "a@b.cc", "123456", "123456"))
        assertEquals("Логін не може бути email-адресою", SunlineApi.validateRegistration("me@x.com", "a@b.cc", "123456", "123456"))
        assertNotNull(SunlineApi.validateRegistration("anton", "a@b.cc", "12345", "12345"))
        assertEquals("Паролі не збігаються", SunlineApi.validateRegistration("anton", "a@b.cc", "123456", "123457"))
        assertEquals("Введіть правильний email", SunlineApi.validateRegistration("anton", "nope", "123456", "123456"))
        assertNull(SunlineApi.validateRegistration("anton", "a@b.cc", "123456", "123456"))
    }

    @Test
    fun gridEvents() {
        val m = 60_000L
        val pts = listOf(
            Triple(0L, true, 90), Triple(5 * m, true, 90), Triple(10 * m, null, null),
            Triple(15 * m, false, 88), Triple(20 * m, false, 80), Triple(80 * m, true, 60),
        )
        val e = HistoryStats.events(pts)
        assertEquals(2, e.size)
        assertEquals(false, e[0].gridOn)
        assertEquals(15 * m, e[0].timeMs)
        assertNull(e[0].previousMs) // the "on" period started before the data
        assertEquals(true, e[1].gridOn)
        assertEquals(65 * m, e[1].previousMs)
        assertEquals(60, e[1].batteryPercent)
    }

    @Test
    fun energy() {
        val m = 60_000L
        // 1000 W for 6 × 5 min = 30 min → 500 Wh; a long gap counts only 10 min.
        val v = (0..6).map { it * 5 * m to 1000.0 } + listOf(120 * m to 0.0)
        assertEquals(500.0 + 1000.0 * 10 / 60, HistoryStats.energyWh(v), 0.01)
    }

    @Test
    fun historyEncodeDecode() {
        val r = Reading(gridOn = false, acVoltage = 0.0, batteryPercent = 77, batteryVoltage = 52.3, loadW = 410, pvW = null, workState = null, statusBits = null)
        val back = HistoryStore.decode(HistoryStore.encode(listOf(SunlineApi.HistoryPoint(123L, r))))
        assertEquals(1, back.size)
        assertEquals(123L, back[0].timeMillis)
        assertEquals(r, back[0].reading)
    }
}

class InverterSettingsTest {
    @Test
    fun commandsMatchOriginalApp() {
        // Reference strings computed by running the original app's JS.
        assertEquals("5-3-19-137-0-33-110-227", InverterSettings.readAction())
        assertEquals("5-6-19-138-0-0-190-91", InverterSettings.writeAction(5002, 0))
        assertEquals("5-6-19-138-0-1-190-91", InverterSettings.writeAction(5002, 1))
        assertEquals("5-6-19-163-2-52-190-91", InverterSettings.writeAction(5027, 564))
        assertEquals("5-6-19-153-0-3-190-91", InverterSettings.writeAction(5017, 3))
    }

    @Test
    fun parseSettingsFrame() {
        val b = ByteArray(3 + 66 + 2)
        b[0] = 5; b[1] = 3; b[2] = 66
        // 5027 (index 26) = 564 = 0x0234, low byte first.
        b[3 + 52] = 0x34; b[4 + 52] = 0x02
        b[3 + 16] = 2 // 5009 (index 8)
        assertEquals(true, InverterSettings.isSettingsFrame(b))
        val v = InverterSettings.parse(b)
        assertEquals(564, v[5027])
        assertEquals(2, v[5009])
        assertEquals(0, v[5001])
        assertEquals(true, InverterSettings.writeResult(byteArrayOf(5, 6, 19, -118, 0, 1, 1, 1)))
        assertEquals(false, InverterSettings.writeResult(byteArrayOf(5, -122, 2, 0, 0)))
    }

    @Test
    fun optionsDependOnBattery() {
        val s48 = InverterSettings.all(InverterSettings.Model(batteryCode = 2)).first { it.reg == 5027 }
        assertEquals("56.4 V", s48.valueLabel(564))
        val k = s48.kind as InverterSettings.Kind.Range
        assertEquals(480, k.min); assertEquals(610, k.max)
        val out110 = InverterSettings.all(InverterSettings.Model(nominalOutputV = 120)).first { it.reg == 5023 }
        assertEquals("110 V", out110.valueLabel(110))
        assertEquals(30, InverterSettings.all(InverterSettings.Model()).size)
    }
}
