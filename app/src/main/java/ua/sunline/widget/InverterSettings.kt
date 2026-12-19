package ua.sunline.widget

/**
 * The inverter's own settings (registers 5001..5033), as the original
 * Sunline app's "Param Setting" screen shows and changes them.
 *
 * Reading: the app asks for the 33 registers through wx/device/control and
 * the inverter answers on MQTT "<devId>/up" with a frame [5, 3, 66, data…, crc],
 * each value low byte first. Writing: [5, 6, reg (2 bytes), value (2 bytes),
 * 190, 91]. The last two bytes are what the original app always sends (its
 * checksum is computed over an empty array), so they are copied as they are.
 * The inverter answers a write with an 8-byte frame [5, 6, …] (done) or a
 * 5-byte frame [5, 0x86, …] (refused).
 */
object InverterSettings {
    const val FIRST_REG = 5001
    const val COUNT = 33

    enum class Group(val title: String) {
        AC_INPUT("Мережа (вхід AC)"),
        AC_OUTPUT("Вихід AC"),
        BATTERY("Батарея"),
        BASIC("Основні"),
    }

    data class Option(val label: String, val value: Int)

    sealed class Kind {
        /** Pick one of [options]. */
        data class Choice(val options: List<Option>) : Kind()
        /** A number: raw values [min]..[max] by [step]; shown as raw × [scale] + [unit]. */
        data class Range(val min: Int, val max: Int, val step: Int, val scale: Double, val unit: String) : Kind() {
            fun label(raw: Int): String = if (scale == 1.0) "$raw $unit" else "%.1f %s".format(raw * scale, unit)
            val values: List<Int> get() = (min..max step step).toList()
        }
        /** A one-off command (clear, restore defaults); sends [value]. */
        data class Action(val value: Int, val confirm: String) : Kind()
        /** The original app has no values for this battery voltage. */
        object Unsupported : Kind()
    }

    data class Setting(val reg: Int, val title: String, val group: Group, val kind: Kind, val hint: String? = null) {
        fun valueLabel(raw: Int?): String = when {
            raw == null -> "—"
            kind is Kind.Choice -> kind.options.firstOrNull { it.value == raw }?.label ?: "значення $raw"
            kind is Kind.Range -> kind.label(raw)
            kind is Kind.Action -> ""
            else -> "значення $raw"
        }
    }

    /**
     * What the inverter is, from registers 4520 (battery: 1 = 24 V, 2 = 48 V,
     * 3 = 12 V, 4 = 36 V, 5 = 60 V) and 4526 (nominal output voltage, V).
     * Some options depend on these, as in the original app.
     */
    data class Model(val batteryCode: Int = 1, val nominalOutputV: Int = 230) {
        val batteryLabel: String get() = when (batteryCode) {
            0 -> "без батареї"; 1 -> "24 V"; 2 -> "48 V"; 3 -> "12 V"; 4 -> "36 V"
            5 -> "60 V"; 6 -> "72 V"; 7 -> "96 V"; else -> "код $batteryCode"
        }

        companion object {
            fun from(regs: Map<Int, Int>) = Model(
                batteryCode = regs[4520]?.takeIf { it in 1..7 } ?: 1,
                nominalOutputV = regs[4526]?.takeIf { it > 0 } ?: 230,
            )
        }
    }

    private fun onOff() = listOf(Option("Вимкнено", 0), Option("Увімкнено", 1))
    private fun enable() = listOf(Option("Вимкнено", 0), Option("Увімкнено", 1))
    private fun volts(vararg tenths: Int) = tenths.map { Option(if (it == 0) "Батарея повністю заряджена" else "%.1f V".format(it / 10.0), it) }
    private fun amps(vararg a: Int) = a.map { Option("$it A", it) }

    fun all(m: Model): List<Setting> {
        val b = m.batteryCode
        fun range(r12: IntRange?, r24: IntRange?, r48: IntRange?, r60: IntRange?): Kind {
            val r = when (b) { 1 -> r24; 2 -> r48; 3 -> r12; 5 -> r60; else -> null } ?: return Kind.Unsupported
            return Kind.Range(r.first, r.last, 1, 0.1, "V")
        }
        val comebackUtility: Kind = when (b) {
            1 -> Kind.Choice(volts(210, 215, 220, 225, 230, 235, 240, 245, 250, 255))
            2 -> Kind.Choice(volts(420, 430, 440, 450, 460, 470, 480, 490, 500, 510))
            3 -> Kind.Choice(volts(105, 108, 110, 113, 115, 118, 120, 123, 125, 128, 130, 133, 135, 138))
            5 -> Kind.Choice(volts(525, 537, 550, 563, 575, 588, 600, 613, 625, 638))
            else -> Kind.Unsupported
        }
        val comebackBattery: Kind = when (b) {
            1 -> Kind.Choice(volts(0, 240, 245, 250, 255, 260, 265, 270, 275, 280, 285, 290))
            2 -> Kind.Choice(volts(0, 480, 490, 500, 510, 520, 530, 540, 550, 560, 570, 580))
            3 -> Kind.Choice(volts(0, 120, 123, 125, 128, 130, 133, 138, 140, 143, 145, 148, 150))
            4 -> Kind.Choice(volts(0, 360, 368, 375, 383, 390, 398, 405, 413, 420, 428, 435))
            5 -> Kind.Choice(volts(0, 600, 613, 625, 638, 650, 663, 675, 688, 700, 713, 725))
            else -> Kind.Unsupported
        }
        val outputVolts = if (m.nominalOutputV < 200) listOf(100, 110, 120) else listOf(220, 230, 240)
        return listOf(
            Setting(5019, "Діапазон вхідної напруги", Group.AC_INPUT, Kind.Choice(listOf(
                Option("Побутові прилади (APL, ширший)", 0), Option("UPS (вужчий, швидше перемикання)", 1),
            ))),

            Setting(5018, "Пріоритет джерела для навантаження", Group.AC_OUTPUT, Kind.Choice(listOf(
                Option("Мережа першою (UTI)", 0), Option("Сонце першим (SOL)", 1), Option("SBU: сонце → батарея → мережа", 2),
            ))),
            Setting(5021, "Вихідна частота", Group.AC_OUTPUT, Kind.Choice(listOf(Option("50 Гц", 0), Option("60 Гц", 1)))),
            Setting(5023, "Вихідна напруга", Group.AC_OUTPUT, Kind.Choice(outputVolts.map { Option("$it V", it) })),

            Setting(5017, "Пріоритет джерела заряду", Group.BATTERY, Kind.Choice(listOf(
                Option("Мережа", 0), Option("Сонце", 1), Option("Мережа й сонце", 2), Option("Лише сонце", 3),
            ))),
            Setting(5020, "Тип батареї", Group.BATTERY, Kind.Choice(listOf(
                Option("AGM", 0), Option("Наливна (Flooded)", 1), Option("Користувацька (User)", 2), Option("Літієва", 3),
            ))),
            Setting(5022, "Макс. загальний струм заряду", Group.BATTERY, Kind.Choice(amps(2, *(5..150 step 5).toList().toIntArray()))),
            Setting(5024, "Макс. струм заряду від мережі", Group.BATTERY, Kind.Choice(amps(2, *(5..120 step 5).toList().toIntArray()))),
            Setting(5025, "Повернення на мережу при напрузі АКБ", Group.BATTERY, comebackUtility, "у режимі SBU"),
            Setting(5026, "Повернення на батарею при напрузі АКБ", Group.BATTERY, comebackBattery, "у режимі SBU"),
            Setting(5027, "Напруга заряду C.V. (bulk)", Group.BATTERY, range(120..155, 250..315, 480..610, 625..800)),
            Setting(5028, "Напруга підтримувального заряду (float)", Group.BATTERY, range(120..155, 250..315, 480..610, 625..800)),
            Setting(5029, "Напруга відключення при розряді", Group.BATTERY, range(102..130, 200..240, 400..480, 500..600)),
            Setting(5011, "Вирівнювання (еквалізація) батареї", Group.BATTERY, Kind.Choice(enable())),
            Setting(5012, "Запустити вирівнювання зараз", Group.BATTERY, Kind.Choice(enable())),
            Setting(5030, "Напруга вирівнювання", Group.BATTERY, range(120..160, 250..315, 480..610, 600..800)),
            Setting(5031, "Час вирівнювання", Group.BATTERY, Kind.Range(5, 900, 5, 1.0, "хв")),
            Setting(5032, "Тайм-аут вирівнювання", Group.BATTERY, Kind.Range(5, 900, 5, 1.0, "хв")),
            Setting(5033, "Інтервал вирівнювання", Group.BATTERY, Kind.Range(0, 90, 1, 1.0, "дн")),

            Setting(5002, "Звуковий сигнал", Group.BASIC, Kind.Choice(onOff())),
            Setting(5004, "Підсвітка LCD", Group.BASIC, Kind.Choice(onOff())),
            Setting(5005, "Автоперезапуск після перевантаження", Group.BASIC, Kind.Choice(enable())),
            Setting(5006, "Автоперезапуск після перегріву", Group.BASIC, Kind.Choice(enable())),
            Setting(5007, "Сигнал, коли зникає основне джерело", Group.BASIC, Kind.Choice(enable())),
            Setting(5008, "Автоповернення на головний екран LCD", Group.BASIC, Kind.Choice(enable())),
            Setting(5009, "Перехід на байпас при перевантаженні", Group.BASIC, Kind.Choice(enable())),
            Setting(5010, "Запис кодів помилок", Group.BASIC, Kind.Choice(enable())),
            Setting(5013, "Віддалене ввімкнення / вимкнення", Group.BASIC, Kind.Choice(listOf(Option("Вимкнено", 0), Option("Увімкнено", 1))), "вимкнення зупиняє живлення будинку"),
            Setting(5001, "Очистити історію виробітку сонця", Group.BASIC, Kind.Action(1, "Інвертор видалить накопичену статистику виробітку сонячної енергії. Повернути її не можна.")),
            Setting(5016, "Скинути до заводських налаштувань", Group.BASIC, Kind.Action(1, "Усі налаштування інвертора, зокрема батареї, повернуться до заводських. Після цього перевірте тип батареї та напруги.")),
        )
    }

    /** Settings that need an extra warning before they are changed. */
    fun warning(s: Setting, value: Int): String? = when {
        s.reg == 5013 && value == 0 -> "Інвертор вимкнеться і перестане живити будинок, доки його не ввімкнуть знову (тут або кнопкою на інверторі)."
        s.reg == 5020 -> "Неправильний тип батареї може її пошкодити. Перевірте, яка у вас батарея."
        s.group == Group.BATTERY && s.kind is Kind.Range && s.reg in 5027..5030 ->
            "Неправильна напруга може пошкодити батарею. Звіртеся з паспортом батареї."
        s.reg == 5021 || s.reg == 5023 -> "Змінюйте лише якщо знаєте, що ваші прилади розраховані на це значення."
        else -> null
    }

    fun readAction(): String {
        val r = intArrayOf(5, 3, FIRST_REG shr 8 and 0xFF, FIRST_REG and 0xFF, COUNT shr 8 and 0xFF, COUNT and 0xFF)
        val crc = InverterData.appCrc(intArrayOf(r[0] shl 8 or r[1], r[2] shl 8 or r[3], r[4] shl 8 or r[5]))
        return (r.toList() + listOf(crc and 0xFF, crc shr 8 and 0xFF)).joinToString("-")
    }

    fun writeAction(reg: Int, value: Int): String =
        listOf(5, 6, reg shr 8 and 0xFF, reg and 0xFF, value shr 8 and 0xFF, value and 0xFF, 190, 91).joinToString("-")

    fun isSettingsFrame(b: ByteArray): Boolean =
        b.size >= 3 + 2 * COUNT && b[0].toInt() == 5 && b[1].toInt() == 3 && (b[2].toInt() and 0xFF) == 2 * COUNT

    /** Register → value from a settings frame. */
    fun parse(b: ByteArray): Map<Int, Int> = (0 until COUNT).associate { i ->
        val lo = b[3 + 2 * i].toInt() and 0xFF
        val hi = b[4 + 2 * i].toInt() and 0xFF
        FIRST_REG + i to (hi shl 8 or lo)
    }

    /** true = the write was accepted, false = refused, null = not an answer to a write. */
    fun writeResult(b: ByteArray): Boolean? = when {
        b.size == 8 && b[0].toInt() == 5 && b[1].toInt() == 6 -> true
        b.size == 5 && (b[1].toInt() and 0xFF) == 134 -> false
        else -> null
    }
}
