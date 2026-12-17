package ua.sunline.widget

/**
 * Decoding of the inverter's "deviceData" string.
 *
 * The Sunline server returns the inverter's Modbus response frame as hex bytes
 * separated by "-":  05-03-8A-<data bytes...>-<crc>-<crc>
 *   byte 0 = slave address (5), byte 1 = function (3), byte 2 = data byte count,
 *   then 2 bytes per register starting at register 4501.
 * As in the original app's JS, each register is read low byte first:
 *   value = b[3 + 2i] | (b[3 + 2i + 1] << 8).
 */
object InverterData {
    const val FIRST_REG = 4501

    const val REG_WORK_STATE = 4501       // 3 = inverter (battery), 4 = line (grid) ...
    const val REG_AC_INPUT_VOLTAGE = 4502 // x0.1 V
    const val REG_PV_POWER = 4505         // W
    const val REG_BATTERY_VOLTAGE = 4506  // x0.1 V
    const val REG_BATTERY_PERCENT = 4507  // %
    const val REG_OUTPUT_ACTIVE_POWER = 4513 // W
    const val REG_STATUS_BITS = 4553      // bit fields, see [toReading]
    const val REG_PV2_POWER = 4563        // W, only on models with a 2nd PV input

    fun parseRegisters(deviceData: String): Map<Int, Int> {
        val bytes = deviceData.trim()
            .split('-', ' ', ':')
            .filter { it.isNotBlank() }
            .map { it.toInt(16) and 0xFF }
        require(bytes.size >= 5) { "Too few data bytes (${bytes.size})" }
        val declared = bytes[2]
        val available = bytes.size - 3
        val dataLen = minOf(declared, available)
        val regs = HashMap<Int, Int>()
        var i = 0
        while (2 * i + 1 < dataLen) {
            val lo = bytes[3 + 2 * i]
            val hi = bytes[3 + 2 * i + 1]
            regs[FIRST_REG + i] = (hi shl 8) or lo
            i++
        }
        return regs
    }

    fun toReading(regs: Map<Int, Int>): Reading {
        val acVoltage = regs[REG_AC_INPUT_VOLTAGE]?.let { it / 10.0 }
        val statusBits = regs[REG_STATUS_BITS]
        // AC input status is bits 4-5: 0 = abnormal / no grid, 1 = feedback,
        // 2 = grid supplying, 3 = grid OK. The status wins over the voltage,
        // because some inverters report a residual input voltage without grid.
        val acBits = statusBits?.let { (it shr 4) and 3 }
        val gridOn: Boolean? = when {
            acBits == 0 -> false
            acVoltage != null -> acVoltage >= 90.0
            acBits != null -> true
            else -> null
        }
        return Reading(
            gridOn = gridOn,
            acVoltage = acVoltage,
            batteryPercent = regs[REG_BATTERY_PERCENT],
            batteryVoltage = regs[REG_BATTERY_VOLTAGE]?.let { it / 10.0 },
            loadW = regs[REG_OUTPUT_ACTIVE_POWER],
            pvW = regs[REG_PV_POWER]?.let { it + (regs[REG_PV2_POWER] ?: 0) },
            workState = regs[REG_WORK_STATE],
            statusBits = statusBits,
            acInputStatus = acBits,
        )
    }

    /**
     * Hours the battery can carry the current load:
     * (capacity × (SOC − min SOC)) / load.
     */
    fun runtimeHours(capacityKwh: Double, socPercent: Int?, minSocPercent: Int, loadW: Int?): Double? {
        if (socPercent == null || loadW == null || capacityKwh <= 0.0) return null
        if (loadW < 5) return Double.POSITIVE_INFINITY
        val usable = (socPercent - minSocPercent).coerceAtLeast(0) / 100.0
        return capacityKwh * 1000.0 * usable / loadW
    }

    fun formatHours(h: Double?): String = when {
        h == null || h.isNaN() -> "—"
        h.isInfinite() -> "∞"
        h >= 99 -> "99+ год"
        else -> {
            val totalMin = Math.round(h * 60).toInt()
            val hh = totalMin / 60
            val mm = totalMin % 60
            if (hh == 0) "$mm хв" else "${hh} г ${"%02d".format(mm)} хв"
        }
    }
}

data class Reading(
    val gridOn: Boolean?,
    val acVoltage: Double?,
    val batteryPercent: Int?,
    val batteryVoltage: Double?,
    val loadW: Int?,
    /** PV1 + PV2 power, W. */
    val pvW: Int?,
    val workState: Int?,
    val statusBits: Int?,
    /** Bits 4-5 of register 4553, see [toReading]. */
    val acInputStatus: Int? = null,
)

fun acInputStatusName(v: Int?): String = when (v) {
    0 -> "0 (немає / аварія)"
    1 -> "1 (приймає енергію)"
    2 -> "2 (живить)"
    3 -> "3 (OK)"
    else -> "?"
}
