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

    const val REG_COUNT = 69              // registers 4501..4569, as the original app reads them

    fun parseHex(deviceData: String): List<Int> = deviceData.trim()
        .split('-', ' ', ':', '\n')
        .filter { it.isNotBlank() }
        .map { it.toInt(16) and 0xFF }

    fun parseRegisters(deviceData: String): Map<Int, Int> = parseRegisters(parseHex(deviceData))

    /**
     * [bytes] = a Modbus response frame (05 03 <len> <data...> <crc> <crc>).
     * Like the original app, data past the declared byte count is still read
     * (stored history frames sometimes carry a short count).
     */
    fun parseRegisters(bytes: List<Int>): Map<Int, Int> {
        require(bytes.size >= 5) { "Too few data bytes (${bytes.size})" }
        val declared = bytes[2]
        val available = bytes.size - 3
        val dataLen = minOf(available, maxOf(declared, available - 2))
        val regs = HashMap<Int, Int>()
        var i = 0
        while (2 * i + 1 < dataLen) {
            val lo = bytes[3 + 2 * i] and 0xFF
            val hi = bytes[3 + 2 * i + 1] and 0xFF
            regs[FIRST_REG + i] = (hi shl 8) or lo
            i++
        }
        return regs
    }

    /** True if [bytes] looks like an inverter data frame on the MQTT "up" topic. */
    fun isDataFrame(bytes: ByteArray): Boolean =
        bytes.size > 100 && bytes[0].toInt() == 5 && bytes[1].toInt() == 3

    /**
     * The inverter sometimes sends a shorter frame with only the first
     * registers. As in the original app, overlay it on the last full frame.
     */
    fun mergeFrame(previous: ByteArray?, frame: ByteArray): ByteArray {
        if (previous == null || previous.size < 5) return frame
        val prevCount = previous[2].toInt() and 0xFF
        val newCount = frame[2].toInt() and 0xFF
        if (newCount >= prevCount || frame.size >= previous.size) return frame
        val merged = previous.copyOf()
        // New data (without its CRC) replaces the start of the previous frame.
        System.arraycopy(frame, 0, merged, 0, frame.size - 2)
        merged[2] = previous[2]
        return merged
    }

    /**
     * The "action" the original app sends to wx/device/control to make the
     * inverter report registers 4501..4569 (Modbus "read holding registers"
     * from slave 5). Bytes joined with "-" in decimal, CRC as the app computes it.
     */
    fun readRequestAction(): String {
        val r = intArrayOf(5, 3, (FIRST_REG shr 8) and 0xFF, FIRST_REG and 0xFF, (REG_COUNT shr 8) and 0xFF, REG_COUNT and 0xFF)
        val words = intArrayOf((r[0] shl 8) or r[1], (r[2] shl 8) or r[3], (r[4] shl 8) or r[5])
        val crc = appCrc(words)
        return (r.toList() + listOf(crc and 0xFF, (crc shr 8) and 0xFF)).joinToString("-")
    }

    /** CRC exactly as the original app's JS computes it (over 16-bit words, poly 0xA003). */
    internal fun appCrc(words: IntArray): Int {
        var crc = 0xFFFF
        for (w in words) {
            crc = crc xor w
            repeat(8) {
                val lsb = crc and 1
                crc = crc shr 1
                if (lsb == 1) crc = crc xor 40963
            }
        }
        val lo = crc and 0xFF
        val hi = (crc shr 8) and 0xFF
        return (lo shl 8) or hi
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
