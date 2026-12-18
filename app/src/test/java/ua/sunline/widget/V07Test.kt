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
