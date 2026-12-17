package ua.sunline.widget

import android.content.Context

/** Fetches fresh data from the cloud and turns it into a [Snapshot]. */
object Repository {

    /** Blocking; call off the main thread. Always stores and returns a snapshot. */
    fun refresh(context: Context): Snapshot {
        val prefs = Prefs(context)
        val previous = prefs.snapshot
        val snap = try {
            fetch(prefs)
        } catch (e: Exception) {
            // Keep the last known values on screen, just mark the error.
            (previous ?: Snapshot(null, null, null, null, false, null, 0L, null, ""))
                .copy(error = e.message ?: e.javaClass.simpleName)
        }
        prefs.snapshot = snap
        return snap
    }

    private fun fetch(prefs: Prefs): Snapshot {
        if (!prefs.isConfigured) throw IllegalStateException("Відкрийте налаштування")
        val api = SunlineApi(prefs.server)

        var login = if (prefs.token.isNotEmpty() && prefs.nickName.isNotEmpty())
            SunlineApi.Login(prefs.token, prefs.nickName) else relogin(api, prefs)

        val devices = try {
            api.devices(login)
        } catch (e: SunlineApi.ApiException) {
            if (e.errno != SunlineApi.ERRNO_NOT_LOGGED_IN) throw e
            login = relogin(api, prefs)
            api.devices(login)
        }
        if (devices.isEmpty()) throw IllegalStateException("Немає прив'язаних інверторів")

        val device = devices.firstOrNull { it.id == prefs.deviceId } ?: devices.first()
        if (prefs.deviceId != device.id) prefs.deviceId = device.id
        return buildSnapshot(prefs, device)
    }

    fun buildSnapshot(prefs: Prefs, device: SunlineApi.Device): Snapshot {
        val raw = device.lastData ?: throw IllegalStateException("Сервер не надіслав даних")
        val reading = InverterData.toReading(InverterData.parseRegisters(raw))
        val hours = InverterData.runtimeHours(
            prefs.capacityKwh, reading.batteryPercent, prefs.minSocPercent, reading.loadW
        )
        val debug = buildString {
            append("Пристрій: ${device.name} (${device.id})\n")
            append("Статус: ${if (device.online) "онлайн" else "офлайн"}\n")
            device.lastDataTime?.let { append("Час даних: $it\n") }
            append("Мережа: ${reading.acVoltage?.let { "%.1f V".format(it) } ?: "?"}, статус входу ${acInputStatusName(reading.acInputStatus)}\n")
            append("АКБ: ${reading.batteryPercent ?: "?"}% / ${reading.batteryVoltage?.let { "%.1f V".format(it) } ?: "?"}\n")
            append("Навантаження: ${reading.loadW ?: "?"} W\n")
            append("Сонце: ${reading.pvW ?: "?"} W\n")
            append("Режим (4501): ${reading.workState ?: "?"}, біти (4553): ${reading.statusBits?.let { "0x%04X".format(it) } ?: "?"}")
        }
        return Snapshot(
            gridOn = reading.gridOn,
            batteryPercent = reading.batteryPercent,
            loadW = reading.loadW,
            runtimeHours = hours,
            online = device.online,
            dataTime = device.lastDataTime,
            fetchedAt = System.currentTimeMillis(),
            error = null,
            debug = debug,
            pvW = reading.pvW,
            gridVoltage = reading.acVoltage,
            batteryVoltage = reading.batteryVoltage,
        )
    }

    private fun relogin(api: SunlineApi, prefs: Prefs): SunlineApi.Login {
        val login = api.login(prefs.account, prefs.passwordMd5)
        prefs.token = login.token
        prefs.nickName = login.nickName
        return login
    }
}
