import Foundation

/// What the widget shows: the last fetched values.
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

    static let empty = Snapshot(online: false, debug: "")

    static let sample = Snapshot(
        gridOn: true, batteryPercent: 78, loadW: 640, pvW: 1200,
        gridVoltage: 230, batteryVoltage: 52.8, online: true,
        dataTime: nil, fetchedAt: Date(), error: nil, debug: ""
    )
}

/// Settings and the last snapshot, shared between the app and the widget
/// through an App Group.
final class Store {
    static let appGroup = "group.ua.sunline.widget"
    static let shared = Store()

    private let d: UserDefaults

    init(defaults: UserDefaults? = nil) {
        d = defaults ?? UserDefaults(suiteName: Store.appGroup) ?? .standard
    }

    var server: String {
        get { d.string(forKey: "server") ?? SunlineAPI.server1 }
        set { d.set(newValue, forKey: "server") }
    }

    var account: String {
        get { d.string(forKey: "account") ?? "" }
        set { d.set(newValue, forKey: "account") }
    }

    /// md5 of the password (what the server expects), never the password itself.
    var passwordMd5: String {
        get { d.string(forKey: "password_md5") ?? "" }
        set { d.set(newValue, forKey: "password_md5") }
    }

    var token: String {
        get { d.string(forKey: "token") ?? "" }
        set { d.set(newValue, forKey: "token") }
    }

    var nickName: String {
        get { d.string(forKey: "nick") ?? "" }
        set { d.set(newValue, forKey: "nick") }
    }

    var deviceId: String {
        get { d.string(forKey: "device_id") ?? "" }
        set { d.set(newValue, forKey: "device_id") }
    }

    var capacityKwh: Double {
        get { d.object(forKey: "capacity_kwh") as? Double ?? 5.12 }
        set { d.set(newValue, forKey: "capacity_kwh") }
    }

    var minSocPercent: Int {
        get { d.object(forKey: "min_soc") as? Int ?? 10 }
        set { d.set(newValue, forKey: "min_soc") }
    }

    /// Notify when the grid goes off / comes back.
    var gridNotify: Bool {
        get { d.object(forKey: "grid_notify") as? Bool ?? true }
        set { d.set(newValue, forKey: "grid_notify") }
    }

    var gridState: GridState {
        get {
            guard let data = d.data(forKey: "grid_state") else { return .empty }
            return (try? JSONDecoder().decode(GridState.self, from: data)) ?? .empty
        }
        set { d.set(try? JSONEncoder().encode(newValue), forKey: "grid_state") }
    }

    var isConfigured: Bool { !account.isEmpty && !passwordMd5.isEmpty }

    var snapshot: Snapshot? {
        get {
            guard let data = d.data(forKey: "snapshot") else { return nil }
            return try? JSONDecoder().decode(Snapshot.self, from: data)
        }
        set {
            d.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "snapshot")
        }
    }

    func runtimeHours(for s: Snapshot?) -> Double? {
        InverterData.runtimeHours(
            capacityKwh: capacityKwh, socPercent: s?.batteryPercent,
            minSocPercent: minSocPercent, loadW: s?.loadW
        )
    }
}
