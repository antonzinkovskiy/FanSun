import Foundation

/// Fetches fresh data from the cloud and turns it into a [Snapshot].
enum Repository {

    /// Refreshes every configured station.
    static func refreshAll(store: Store = .shared) async {
        await withTaskGroup(of: Void.self) { group in
            for s in store.configuredStations {
                group.addTask { _ = await refresh(s.id, store: store) }
            }
        }
    }

    /// Always stores and returns a snapshot; on error keeps the last values
    /// and only sets `error`.
    @discardableResult
    static func refresh(_ stationId: String, store: Store = .shared) async -> Snapshot {
        await refreshWithDevices(stationId, store: store).0
    }

    /// Like [refresh] but also returns the device list (for the settings screen).
    static func refreshWithDevices(_ stationId: String, store: Store = .shared) async -> (Snapshot, [SunlineAPI.Device]) {
        do {
            let (snap, devices) = try await fetch(stationId, store: store)
            store.setSnapshot(snap, for: stationId)
            GridNotifier.onReading(snap, stationId: stationId, store: store)
            return (snap, devices)
        } catch {
            var snap = store.snapshot(stationId) ?? .empty
            snap.error = error.localizedDescription
            store.setSnapshot(snap, for: stationId)
            return (snap, [])
        }
    }

    /// A logged-in API client for a station; logs in again if the token is gone.
    static func session(_ stationId: String, store: Store = .shared) async throws -> (SunlineAPI, SunlineAPI.Login, Station) {
        guard let s = store.station(stationId), s.id == stationId, s.isConfigured else {
            throw SunlineAPI.APIError(errno: -1, message: "Відкрийте застосунок і налаштуйте акаунт")
        }
        let api = SunlineAPI(baseURL: s.server)
        if !s.token.isEmpty && !s.nickName.isEmpty {
            return (api, SunlineAPI.Login(token: s.token, nickName: s.nickName), s)
        }
        return (api, try await relogin(api, s, store), s)
    }

    /// Runs `call`, logging in once more if the server says the token expired.
    static func withLogin<T>(_ stationId: String, store: Store = .shared,
                             _ call: (SunlineAPI, SunlineAPI.Login, Station) async throws -> T) async throws -> T {
        let (api, login, s) = try await session(stationId, store: store)
        do {
            return try await call(api, login, s)
        } catch let e as SunlineAPI.APIError where e.errno == SunlineAPI.errnoNotLoggedIn {
            return try await call(api, try await relogin(api, s, store), s)
        }
    }

    private static func fetch(_ stationId: String, store: Store) async throws -> (Snapshot, [SunlineAPI.Device]) {
        let (devices, s) = try await withLogin(stationId, store: store) { api, login, s in
            (try await api.devices(login), s)
        }
        guard let first = devices.first else {
            throw SunlineAPI.APIError(errno: -1, message: "Немає прив'язаних інверторів")
        }
        let device = devices.first(where: { $0.id == s.deviceId }) ?? first
        if s.deviceId != device.id { store.update(stationId) { $0.deviceId = device.id } }
        return (try buildSnapshot(device), devices)
    }

    /// History records of the station's inverter for one day.
    static func history(_ stationId: String, day: Date, store: Store = .shared) async throws -> [SunlineAPI.HistoryPoint] {
        var deviceId = store.station(stationId)?.deviceId ?? ""
        if deviceId.isEmpty {
            _ = try await fetch(stationId, store: store)
            deviceId = store.station(stationId)?.deviceId ?? ""
        }
        return try await withLogin(stationId, store: store) { api, login, _ in
            try await api.history(login, deviceId: deviceId, day: day)
        }
    }

    static func buildSnapshot(_ device: SunlineAPI.Device) throws -> Snapshot {
        guard let raw = device.lastData else {
            throw SunlineAPI.APIError(errno: -1, message: "Сервер не надіслав даних")
        }
        let r = InverterData.reading(from: try InverterData.parseRegisters(raw))

        func v(_ x: Double?) -> String { x.map { String(format: "%.1f V", $0) } ?? "?" }
        func n(_ x: Int?) -> String { x.map(String.init) ?? "?" }
        var debug = "Пристрій: \(device.name) (\(device.id))\n"
        debug += "Статус: \(device.online ? "онлайн" : "офлайн")\n"
        if let t = device.lastDataTime { debug += "Час даних: \(t)\n" }
        debug += "Мережа: \(v(r.acVoltage)), статус входу \(Reading.acInputStatusName(r.acInputStatus))\n"
        debug += "АКБ: \(n(r.batteryPercent))% / \(v(r.batteryVoltage))\n"
        debug += "Навантаження: \(n(r.loadW)) W\n"
        debug += "Сонце: \(n(r.pvW)) W\n"
        debug += "Режим (4501): \(n(r.workState)), біти (4553): \(r.statusBits.map { String(format: "0x%04X", $0) } ?? "?")"

        return Snapshot(
            gridOn: r.gridOn,
            batteryPercent: r.batteryPercent,
            loadW: r.loadW,
            pvW: r.pvW,
            gridVoltage: r.acVoltage,
            batteryVoltage: r.batteryVoltage,
            online: device.online,
            dataTime: device.lastDataTime,
            fetchedAt: Date(),
            error: nil,
            debug: debug,
            raw: raw
        )
    }

    private static func relogin(_ api: SunlineAPI, _ s: Station, _ store: Store) async throws -> SunlineAPI.Login {
        let login = try await api.login(account: s.account, passwordMd5: s.passwordMd5)
        store.update(s.id) {
            $0.token = login.token
            $0.nickName = login.nickName
        }
        return login
    }
}
