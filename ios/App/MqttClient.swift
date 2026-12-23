import Foundation

/// Minimal MQTT 3.1.1 client over a WebSocket, like the mqtt.js client the
/// original app uses. Callbacks arrive on the main actor.
@MainActor
final class MqttClient {
    var onConnected: (@MainActor () -> Void)?
    var onMessage: (@MainActor (String, [UInt8]) -> Void)?
    var onClosed: (@MainActor (String) -> Void)?

    private let url: URL
    private let clientId: String
    private let username: String?
    private let password: String?
    private let keepAlive: Int
    private let parser = MqttCodec.Parser()
    private var task: URLSessionWebSocketTask?
    private var pingTask: Task<Void, Never>?
    private var nextPacketId = 1
    private var lastPong = Date()
    private var closed = false

    init(url: URL, clientId: String, username: String?, password: String?, keepAlive: Int = 30) {
        self.url = url
        self.clientId = clientId
        self.username = username
        self.password = password
        self.keepAlive = keepAlive
    }

    /// ws://<host of the Sunline server>:8083/mqtt, as in the original app.
    static func brokerURL(server: String) -> URL? {
        guard let host = URL(string: server)?.host else { return nil }
        return URL(string: "ws://\(host):8083/mqtt")
    }

    func connect() {
        let t = URLSession.shared.webSocketTask(with: url, protocols: ["mqtt"])
        task = t
        t.resume()
        send(MqttCodec.connect(clientId: clientId, username: username, password: password, keepAlive: keepAlive))
        receive()
    }

    func subscribe(_ topic: String) {
        let id = nextPacketId
        nextPacketId = nextPacketId % 65535 + 1
        send(MqttCodec.subscribe(packetId: id, topic: topic))
    }

    func close() {
        guard !closed else { return }
        closed = true
        pingTask?.cancel()
        send(MqttCodec.disconnect())
        task?.cancel(with: .normalClosure, reason: nil)
        task = nil
    }

    private func send(_ bytes: [UInt8]) {
        task?.send(.data(Data(bytes))) { [weak self] error in
            guard let error else { return }
            Task { @MainActor in self?.fail("не вдалося надіслати: \(error.localizedDescription)") }
        }
    }

    private func receive() {
        task?.receive { [weak self] result in
            Task { @MainActor in
                guard let self, !self.closed else { return }
                switch result {
                case .failure(let e):
                    self.fail(e.localizedDescription)
                case .success(let message):
                    switch message {
                    case .data(let d): self.handle(Array(d))
                    case .string(let s): self.handle(Array(s.utf8))
                    @unknown default: break
                    }
                    self.receive()
                }
            }
        }
    }

    private func handle(_ bytes: [UInt8]) {
        for p in parser.feed(bytes) {
            switch p.type {
            case MqttCodec.connackType:
                if p.body.count >= 2 && p.body[1] == 0 {
                    lastPong = Date()
                    startPing()
                    onConnected?()
                } else {
                    fail("брокер відхилив підключення (код \(p.body.count >= 2 ? Int(p.body[1]) : -1))")
                }
            case MqttCodec.publishType:
                guard let pub = MqttCodec.parsePublish(p) else { continue }
                if let id = pub.packetId, pub.qos == 1 { send(MqttCodec.puback(id)) }
                onMessage?(pub.topic, pub.payload)
            case MqttCodec.pingrespType:
                lastPong = Date()
            default:
                break
            }
        }
    }

    private func startPing() {
        pingTask?.cancel()
        let interval = UInt64(keepAlive) * 1_000_000_000
        pingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: interval)
                guard let self, !Task.isCancelled else { return }
                if Date().timeIntervalSince(self.lastPong) > Double(self.keepAlive) * 2.5 {
                    self.fail("немає відповіді від брокера")
                    return
                }
                self.send(MqttCodec.pingreq())
            }
        }
    }

    private func fail(_ reason: String) {
        guard !closed else { return }
        closed = true
        pingTask?.cancel()
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        onClosed?(reason)
    }
}
