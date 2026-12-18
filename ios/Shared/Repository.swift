import Foundation

/// Fetches fresh data from the cloud and turns it into a [Snapshot].
enum Repository {

    /// Always stores and returns a snapshot; on error keeps the last values
    /// and only sets `error`.
    @discardableResult
    static func refresh(store: Store = .shared) async -> Snapshot {
        do {
            let (snap, _) = try await fetch(store: store)
            store.snapshot = snap
            GridNotifier.onReading(snap, store: store)
            return snap
        } catch {
            var snap = store.snapshot ?? .empty
            snap.error = error.localizedDescription
            store.snapshot = snap
            return snap
        }
    }

    /// Like [refresh] but also returns the device list (for the settings screen).
    static func refreshWithDevices(store: Store = .shared) async -> (Snapshot, [SunlineAPI.Device]) {
        do {
            let (snap, devices) = try await fetch(store: store)
            store.snapshot = snap
            GridNotifier.onReading(snap, store: store)
            return (snap, devices)
        } catch {
            var snap = store.snapshot ?? .empty
            snap.error = error.localizedDescription
            store.snapshot = snap
            return (snap, [])
        }
    }

    private static func fetch(store: Store) async throws -> (Snapshot, [SunlineAPI.Device]) {
        guard store.isConfigured else {
            throw SunlineAPI.APIError(errno: -1, message: "Відкрийте застосунок і налаштуйте акаунт")
        }
        let api = SunlineAPI(baseURL: store.server)

        var login: SunlineAPI.Login
        if !store.token.isEmpty && !store.nickName.isEmpty {
            login = SunlineAPI.Login(token: store.token, nickName: store.nickName)
        } else {
            login = try await relogin(api, store)
        }

        let devices: [SunlineAPI.Device]
        do {
            devices = try await api.devices(login)
        } catch let e as SunlineAPI.APIError where e.errno == SunlineAPI.errnoNotLoggedIn {
            login = try await relogin(api, store)
            devices = try await api.devices(login)
        }
        guard let first = devices.first else {
            throw SunlineAPI.APIError(errno: -1, message: "Немає прив'язаних інверторів")
        }
        let device = devices.first(where: { $0.id == store.deviceId }) ?? first
        if store.deviceId != device.id { store.deviceId = device.id }
        return (try buildSnapshot(device), devices)
    }

    /// History records of the selected inverter for one day.
    static func history(day: Date, store: Store = .shared) async throws -> [SunlineAPI.HistoryPoint] {
        guard store.isConfigured else {
            throw SunlineAPI.APIError(errno: -1, message: "Налаштуйте акаунт")
        }
        let api = SunlineAPI(baseURL: store.server)
        var login: SunlineAPI.Login
        if store.token.isEmpty || store.nickName.isEmpty {
            login = try await relogin(api, store)
        } else {
            login = SunlineAPI.Login(token: store.token, nickName: store.nickName)
        }
        if store.deviceId.isEmpty { _ = try await fetch(store: store) }
        do {
            return try await api.history(login, deviceId: store.deviceId, day: day)
        } catch let e as SunlineAPI.APIError where e.errno == SunlineAPI.errnoNotLoggedIn {
            login = try await relogin(api, store)
            return try await api.history(login, deviceId: store.deviceId, day: day)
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
            debug: debug
        )
    }

    private static func relogin(_ api: SunlineAPI, _ store: Store) async throws -> SunlineAPI.Login {
        let login = try await api.login(account: store.account, passwordMd5: store.passwordMd5)
        store.token = login.token
        store.nickName = login.nickName
        return login
    }
}
