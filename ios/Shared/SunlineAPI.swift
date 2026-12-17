import CryptoKit
import Foundation

/// Client for the Sunline cloud API, the same one the original app uses
/// (a litemall-based backend). All calls are POST with a JSON body; the
/// response looks like {"errno":0,"errmsg":"...","data":{...}}.
struct SunlineAPI {
    static let server1 = "http://47.99.135.189:8080/"
    static let server2 = "http://47.91.125.67:8080/"

    /// errno the backend returns when the token is missing/expired.
    static let errnoNotLoggedIn = 501

    struct APIError: LocalizedError {
        let errno: Int
        let message: String
        var errorDescription: String? { message }
    }

    struct Login {
        let token: String
        let nickName: String
    }

    struct Device: Identifiable, Hashable {
        let id: String
        let name: String
        let online: Bool
        let lastData: String?
        let lastDataTime: String?
    }

    let baseURL: String

    /// `passwordMd5` = md5 hex of the password, as the original app sends it.
    func login(account: String, passwordMd5: String) async throws -> Login {
        let body: [String: Any] = [Self.accountField(account): account, "password": passwordMd5]
        let json = try await post("wx/auth/login", body: body, token: nil)
        guard let data = json["data"] as? [String: Any],
              let token = Self.string(data, "token") else {
            throw APIError(errno: -1, message: "Сервер не повернув токен")
        }
        let userInfo = data["userInfo"] as? [String: Any] ?? [:]
        return Login(token: token, nickName: Self.string(userInfo, "nickName") ?? account)
    }

    func devices(_ login: Login) async throws -> [Device] {
        let json = try await post("wx/device/findBindDeviceList", body: ["userId": login.nickName], token: login.token)
        let data = json["data"] as? [String: Any] ?? [:]
        let list = data["bindDeviceList"] as? [[String: Any]] ?? []
        let last = data["bindDeviceLastData"] as? [[String: Any]] ?? []

        var lastById: [String: [String: Any]] = [:]
        for o in last {
            if let id = Self.string(o, "deviceId", "device_id") { lastById[id] = o }
        }
        return list.compactMap { o in
            guard let id = Self.string(o, "device_id", "deviceId") else { return nil }
            let lastObj = lastById[id]
            return Device(
                id: id,
                name: Self.string(o, "device_name", "deviceName", "nickName", "name") ?? id,
                online: Self.string(o, "status") == "online",
                lastData: lastObj.flatMap { Self.string($0, "deviceData") },
                lastDataTime: lastObj.flatMap { Self.string($0, "dataTime", "updateTime", "addTime") }
            )
        }
    }

    private func post(_ path: String, body: [String: Any], token: String?) async throws -> [String: Any] {
        var base = baseURL
        while base.hasSuffix("/") { base.removeLast() }
        guard let url = URL(string: base + "/" + path) else {
            throw APIError(errno: -1, message: "Некоректна адреса сервера")
        }
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.httpMethod = "POST"
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { req.setValue(token, forHTTPHeaderField: "X-Litemall-Token") }
        req.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (data, response) = try await URLSession.shared.data(for: req)
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw APIError(errno: code, message: "HTTP \(code)") }
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw APIError(errno: -1, message: "Незрозуміла відповідь сервера")
        }
        let errno = (json["errno"] as? NSNumber)?.intValue ?? 0
        if errno != 0 {
            throw APIError(errno: errno, message: Self.string(json, "errmsg") ?? "errno \(errno)")
        }
        return json
    }

    static func md5(_ text: String) -> String {
        Insecure.MD5.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// Same rule as the original app: mobile / email / username.
    static func accountField(_ account: String) -> String {
        if account.range(of: #"^1[0-9]{10}$"#, options: .regularExpression) != nil { return "mobile" }
        if account.range(of: #"^(\w)+(\.\w+)*@(\w)+((\.\w+)+)$"#, options: .regularExpression) != nil { return "email" }
        return "username"
    }

    /// First non-empty value among `keys`, as a string (numbers included).
    static func string(_ o: [String: Any], _ keys: String...) -> String? {
        for k in keys {
            if let s = o[k] as? String, !s.isEmpty, s != "null" { return s }
            if let n = o[k] as? NSNumber { return n.stringValue }
        }
        return nil
    }
}
