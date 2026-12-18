package ua.sunline.widget

import android.content.Context

/** Talks to the cloud and turns readings into [Snapshot]s, per account. */
object Repository {

    /** Refreshes every configured account. Blocking; call off the main thread. */
    fun refreshAll(context: Context) {
        for (a in Prefs(context).configuredAccounts) refresh(context, a.id)
    }

    /** Blocking. Always stores and returns a snapshot for [accountId]. */
    fun refresh(context: Context, accountId: String): Snapshot {
        val prefs = Prefs(context)
        val previous = prefs.snapshot(accountId)
        val snap = try {
            fetch(prefs, accountId)
        } catch (e: Exception) {
            // Keep the last known values on screen, just mark the error.
            (previous ?: Snapshot.EMPTY).copy(error = e.message ?: e.javaClass.simpleName)
        }
        // A live (MQTT) reading is fresher than the server's stored copy: keep it.
        val keepLive = previous != null && previous.isLive &&
            System.currentTimeMillis() - previous.fetchedAt < 5 * 60_000
        if (keepLive) return previous!!
        prefs.setSnapshot(accountId, snap)
        if (snap.error == null) GridNotifier.onReading(context, accountId, snap.gridOn, snap.batteryPercent)
        return snap
    }

    /**
     * Runs [block] with a valid login of [accountId], logging in again once
     * if the stored token has expired.
     */
    fun <T> withLogin(prefs: Prefs, accountId: String, block: (SunlineApi, SunlineApi.Login) -> T): T {
        val a = prefs.accounts.firstOrNull { it.id == accountId } ?: throw IllegalStateException("Акаунт не знайдено")
        if (!a.isConfigured) throw IllegalStateException("Відкрийте налаштування")
        val api = SunlineApi(a.server)
        val login = if (a.token.isNotEmpty() && a.nickName.isNotEmpty())
            SunlineApi.Login(a.token, a.nickName) else relogin(api, prefs, a)
        return try {
            block(api, login)
        } catch (e: SunlineApi.ApiException) {
            if (e.errno != SunlineApi.ERRNO_NOT_LOGGED_IN) throw e
            block(api, relogin(api, prefs, a))
        }
    }

    fun devices(prefs: Prefs, accountId: String): List<SunlineApi.Device> =
        withLogin(prefs, accountId) { api, login -> api.devices(login) }

    /** The account's selected device (or its first one), remembering the choice. */
    fun currentDevice(prefs: Prefs, accountId: String, devices: List<SunlineApi.Device>): SunlineApi.Device {
        if (devices.isEmpty()) throw IllegalStateException("Немає прив'язаних інверторів")
        val chosen = prefs.accounts.firstOrNull { it.id == accountId }?.deviceId
        val device = devices.firstOrNull { it.id == chosen } ?: devices.first()
        if (chosen != device.id) prefs.updateAccount(accountId) { it.copy(deviceId = device.id) }
        return device
    }

    private fun fetch(prefs: Prefs, accountId: String): Snapshot {
        val device = currentDevice(prefs, accountId, devices(prefs, accountId))
        val raw = device.lastData ?: throw IllegalStateException("Сервер не надіслав даних")
        val reading = InverterData.toReading(InverterData.parseRegisters(raw))
        return buildSnapshot(
            prefs.account(accountId)!!, reading,
            online = device.online,
            dataTimeMillis = SunlineApi.parseServerTime(device.lastDataTime),
            deviceLine = "${device.name} (${device.id})",
            source = Snapshot.SOURCE_SERVER,
        )
    }

    fun buildSnapshot(
        account: Account,
        reading: Reading,
        online: Boolean,
        dataTimeMillis: Long?,
        deviceLine: String,
        source: String,
    ): Snapshot {
        val hours = InverterData.runtimeHours(
            account.capacityKwh, reading.batteryPercent, account.minSocPercent, reading.loadW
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

    private fun relogin(api: SunlineApi, prefs: Prefs, a: Account): SunlineApi.Login {
        val login = api.login(a.account, a.passwordMd5)
        prefs.updateAccount(a.id) { it.copy(token = login.token, nickName = login.nickName) }
        return login
    }
}
