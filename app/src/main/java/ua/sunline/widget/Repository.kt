package ua.sunline.widget

import android.content.Context

/** Talks to the cloud and turns readings into [Snapshot]s. */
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
        // A live (MQTT) reading is fresher than the server's stored copy: keep it.
        val keepLive = previous != null && previous.isLive &&
            System.currentTimeMillis() - previous.fetchedAt < 5 * 60_000
        if (!keepLive) prefs.snapshot = snap
        if (snap.error == null && !keepLive) GridNotifier.onReading(context, snap.gridOn, snap.batteryPercent)
        return if (keepLive) previous!! else snap
    }

    /**
     * Runs [block] with a valid login, logging in again once if the stored
     * token has expired.
     */
    fun <T> withLogin(prefs: Prefs, block: (SunlineApi, SunlineApi.Login) -> T): T {
        if (!prefs.isConfigured) throw IllegalStateException("Відкрийте налаштування")
        val api = SunlineApi(prefs.server)
        val login = if (prefs.token.isNotEmpty() && prefs.nickName.isNotEmpty())
            SunlineApi.Login(prefs.token, prefs.nickName) else relogin(api, prefs)
        return try {
            block(api, login)
        } catch (e: SunlineApi.ApiException) {
            if (e.errno != SunlineApi.ERRNO_NOT_LOGGED_IN) throw e
            block(api, relogin(api, prefs))
        }
    }

    fun devices(prefs: Prefs): List<SunlineApi.Device> = withLogin(prefs) { api, login -> api.devices(login) }

    /** The selected device (or the first one), remembering the choice. */
    fun currentDevice(prefs: Prefs, devices: List<SunlineApi.Device>): SunlineApi.Device {
        if (devices.isEmpty()) throw IllegalStateException("Немає прив'язаних інверторів")
        val device = devices.firstOrNull { it.id == prefs.deviceId } ?: devices.first()
        if (prefs.deviceId != device.id) prefs.deviceId = device.id
        return device
    }

    private fun fetch(prefs: Prefs): Snapshot {
        val device = currentDevice(prefs, devices(prefs))
        val raw = device.lastData ?: throw IllegalStateException("Сервер не надіслав даних")
        val reading = InverterData.toReading(InverterData.parseRegisters(raw))
        return buildSnapshot(
            prefs, reading,
            online = device.online,
            dataTimeMillis = SunlineApi.parseServerTime(device.lastDataTime),
            deviceLine = "${device.name} (${device.id})",
            source = Snapshot.SOURCE_SERVER,
        )
    }

    fun buildSnapshot(
        prefs: Prefs,
        reading: Reading,
        online: Boolean,
        dataTimeMillis: Long?,
        deviceLine: String,
        source: String,
    ): Snapshot {
        val hours = InverterData.runtimeHours(
            prefs.capacityKwh, reading.batteryPercent, prefs.minSocPercent, reading.loadW
        )
        val debug = buildString {
            append("Пристрій: $deviceLine\n")
            append("Статус: ${if (online) "онлайн" else "офлайн"} · джерело: $source\n")
            dataTimeMillis?.let { append("Час даних: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))}\n") }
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
            online = online,
            dataTime = dataTimeMillis?.toString(),
            fetchedAt = System.currentTimeMillis(),
            error = null,
            debug = debug,
            pvW = reading.pvW,
            gridVoltage = reading.acVoltage,
            batteryVoltage = reading.batteryVoltage,
            source = source,
        )
    }

    private fun relogin(api: SunlineApi, prefs: Prefs): SunlineApi.Login {
        val login = api.login(prefs.account, prefs.passwordMd5)
        prefs.token = login.token
        prefs.nickName = login.nickName
        return login
    }
}
