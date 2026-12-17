package ua.sunline.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InverterDataTest {

    /** Builds a frame like the server's deviceData: 05-03-<len>-<lo hi ...>-<crc>-<crc>. */
    private fun frame(values: Map<Int, Int>, regs: Int = 69): String {
        val bytes = mutableListOf(5, 3, regs * 2)
        for (i in 0 until regs) {
            val v = values[InverterData.FIRST_REG + i] ?: 0
            bytes += v and 0xFF
            bytes += (v shr 8) and 0xFF
        }
        bytes += listOf(0xAB, 0xCD)
        return bytes.joinToString("-") { "%02X".format(it) }
    }

    @Test
    fun parsesGridBatteryAndLoad() {
        val data = frame(
            mapOf(
                4501 to 4,       // line mode
                4502 to 2305,    // 230.5 V
                4506 to 528,     // 52.8 V
                4507 to 78,      // 78 %
                4513 to 640,     // 640 W
                4553 to ((3 shl 4) or 2),
            )
        )
        val r = InverterData.toReading(InverterData.parseRegisters(data))
        assertEquals(true, r.gridOn)
        assertEquals(230.5, r.acVoltage!!, 0.01)
        assertEquals(78, r.batteryPercent)
        assertEquals(640, r.loadW)
        assertEquals(52.8, r.batteryVoltage!!, 0.01)
    }

    @Test
    fun noGridWhenVoltageZero() {
        val r = InverterData.toReading(InverterData.parseRegisters(frame(mapOf(4502 to 0, 4507 to 50))))
        assertEquals(false, r.gridOn)
    }

    @Test
    fun noGridWhenStatusSaysAbnormalEvenWithVoltage() {
        // Residual voltage on the input, but AC input status (bits 4-5) = 0.
        val r = InverterData.toReading(InverterData.parseRegisters(frame(mapOf(4502 to 1200, 4553 to 2))))
        assertEquals(false, r.gridOn)
        assertEquals(0, r.acInputStatus)
    }

    @Test
    fun gridOnWhenStatusOk() {
        val r = InverterData.toReading(InverterData.parseRegisters(frame(mapOf(4502 to 2300, 4553 to (3 shl 4)))))
        assertEquals(true, r.gridOn)
    }

    @Test
    fun largeValuesUseHighByte() {
        val r = InverterData.toReading(InverterData.parseRegisters(frame(mapOf(4513 to 3456))))
        assertEquals(3456, r.loadW)
    }

    @Test
    fun pvPowerSumsBothInputs() {
        val r = InverterData.toReading(InverterData.parseRegisters(frame(mapOf(4505 to 1200, 4563 to 300))))
        assertEquals(1500, r.pvW)
    }

    @Test
    fun runtime() {
        // 5 kWh, 60 % -> 10 % reserve = 50 % usable = 2500 Wh / 500 W = 5 h
        assertEquals(5.0, InverterData.runtimeHours(5.0, 60, 10, 500)!!, 0.001)
        assertTrue(InverterData.runtimeHours(5.0, 60, 10, 0)!!.isInfinite())
        assertEquals("5 г 00 хв", InverterData.formatHours(5.0))
        assertEquals("45 хв", InverterData.formatHours(0.75))
    }
}
