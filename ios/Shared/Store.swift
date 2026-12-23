import Foundation

/// What the app and the widget show for a station: the last fetched values.
struct Snapshot: Codable, Equatable {
    var gridOn: Bool?
    var batteryPercent: Int?
    var loadW: Int?
    var pvW: Int?
    var gridVoltage: Double?
    var batteryVoltage: Double?
    var online: Bool
    var dataTime: String?
    var fetchedAt: Date?
    var error: String?
    var debug: String
    /// Raw deviceData, for the inverter settings screen (battery and output voltage).
    var raw: String? = nil

    static let empty = Snapshot(online: false, debug: "")

    static let sample = Snapshot(
        gridOn: true, batteryPercent: 78, loadW: 640, pvW: 1200,
        gridVoltage: 230, batteryVoltage: 52.8, online: true,
        dataTime: nil, fetchedAt: Date(), error: nil, debug: ""
    )
}

/// One Sunline cloud account and the inverter chosen in it.
struct Station: Codable, Identifiable, Hashable {
    var id: String
    /// Name shown in the app, e.g. "Дім" or "Дача".
    var label: String
    var server: String = SunlineAPI.server1
    var account: String = ""
    /// md5 of the password (what the server expects), never the password itself.
    var passwordMd5: String = ""
    var token: String = ""
    var nickName: String = ""
    var deviceId: String = ""
    var capacityKwh: Double = 5.12
    var minSocPercent: Int = 10

    var isConfigured: Bool { !account.isEmpty && !passwordMd5.isEmpty }

    static func newId() -> String { String(UUID().uuidString.prefix(8)).lowercased() }

    func runtimeHours(for s: Snapshot?) -> Double? {
        InverterData.runtimeHours(
            capacityKwh: capacityKwh, socPercent: s?.batteryPercent,
            minSocPercent: minSocPercent, loadW: s?.loadW
        )
    }
}

/// Stations, settings and the last snapshots, shared between the app and the
/// widget through an App Group.
final class Store {
    static let appGroup = "group.ua.sunline.widget"
    static let shared = Store()

    private let d: UserDefaults
    private let lock = NSLock()

    init(defaults: UserDefaults? = nil) {
        d = defaults ?? UserDefaults(suiteName: Store.appGroup) ?? .standard
        migrateSingleAccount()
    }

    // MARK: stations

    var stations: [Station] {
        guard let data = d.data(forKey: "stations") else { return [] }
        return (try? JSONDecoder().decode([Station].self, from: data)) ?? []
    }

    var configuredStations: [Station] { stations.filter(\.isConfigured) }

    /// The station with `id`, or the first one if there is no such station.
    func station(_ id: String?) -> Station? {
        let list = stations
        return list.first(where: { $0.id == id }) ?? list.first
    }

    /// Adds or replaces a station (matched by id).
    func save(_ s: Station) {
        lock.lock(); defer { lock.unlock() }
        var list = stations
        if let i = list.firstIndex(where: { $0.id == s.id }) { list[i] = s } else { list.append(s) }
        write(list)
    }

    /// Changes a station in place (token refresh and the like), if it still exists.
    func update(_ id: String, _ change: (inout Station) -> Void) {
        lock.lock(); defer { lock.unlock() }
        var list = stations
        guard let i = list.firstIndex(where: { $0.id == id }) else { return }
        change(&list[i])
        write(list)
    }

    func remove(_ id: String) {
        lock.lock(); defer { lock.unlock() }
        write(stations.filter { $0.id != id })
        d.removeObject(forKey: "snapshot_\(id)")
        d.removeObject(forKey: "grid_state_\(id)")
    }

    private func write(_ list: [Station]) {
        d.set(try? JSONEncoder().encode(list), forKey: "stations")
    }

    /// Version 0.6 kept one account in separate keys: turn it into a station.
    private func migrateSingleAccount() {
        guard d.data(forKey: "stations") == nil else { return }
        let account = d.string(forKey: "account") ?? ""
        guard !account.isEmpty else { return }
        let s = Station(
            id: Station.newId(), label: "Дім",
            server: d.string(forKey: "server") ?? SunlineAPI.server1,
            account: account,
            passwordMd5: d.string(forKey: "password_md5") ?? "",
            token: d.string(forKey: "token") ?? "",
            nickName: d.string(forKey: "nick") ?? "",
            deviceId: d.string(forKey: "device_id") ?? "",
            capacityKwh: d.object(forKey: "capacity_kwh") as? Double ?? 5.12,
            minSocPercent: d.object(forKey: "min_soc") as? Int ?? 10
        )
        write([s])
        if let snap = d.data(forKey: "snapshot") { d.set(snap, forKey: "snapshot_\(s.id)") }
        if let g = d.data(forKey: "grid_state") { d.set(g, forKey: "grid_state_\(s.id)") }
        for k in ["account", "password_md5", "token", "nick", "device_id", "server", "snapshot", "grid_state",
                  "capacity_kwh", "min_soc"] {
            d.removeObject(forKey: k)
        }
    }

    // MARK: per station values

    func snapshot(_ id: String) -> Snapshot? {
        guard let data = d.data(forKey: "snapshot_\(id)") else { return nil }
        return try? JSONDecoder().decode(Snapshot.self, from: data)
    }

    func setSnapshot(_ s: Snapshot?, for id: String) {
        d.set(s.flatMap { try? JSONEncoder().encode($0) }, forKey: "snapshot_\(id)")
    }

    func gridState(_ id: String) -> GridState {
        guard let data = d.data(forKey: "grid_state_\(id)") else { return .empty }
        return (try? JSONDecoder().decode(GridState.self, from: data)) ?? .empty
    }

    func setGridState(_ g: GridState, for id: String) {
        d.set(try? JSONEncoder().encode(g), forKey: "grid_state_\(id)")
    }

    // MARK: app settings

    /// Notify when the grid goes off / comes back.
    var gridNotify: Bool {
        get { d.object(forKey: "grid_notify") as? Bool ?? true }
        set { d.set(newValue, forKey: "grid_notify") }
    }
}
