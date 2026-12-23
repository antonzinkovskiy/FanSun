import Foundation

/// The few MQTT 3.1.1 packets the inverter settings screen needs, by hand.
enum MqttCodec {
    static let connectType: UInt8 = 1
    static let connackType: UInt8 = 2
    static let publishType: UInt8 = 3
    static let pubackType: UInt8 = 4
    static let subscribeType: UInt8 = 8
    static let subackType: UInt8 = 9
    static let pingreqType: UInt8 = 12
    static let pingrespType: UInt8 = 13
    static let disconnectType: UInt8 = 14

    struct Packet {
        let type: UInt8
        let flags: UInt8
        let body: [UInt8]
    }

    struct Publish {
        let topic: String
        let payload: [UInt8]
        let qos: Int
        let packetId: Int?
    }

    static func connect(clientId: String, username: String?, password: String?, keepAlive: Int) -> [UInt8] {
        var body = str("MQTT")
        body.append(4) // protocol level 3.1.1
        var flags: UInt8 = 0x02 // clean session
        if username != nil { flags |= 0x80 }
        if password != nil { flags |= 0x40 }
        body.append(flags)
        body += [UInt8(keepAlive >> 8 & 0xFF), UInt8(keepAlive & 0xFF)]
        body += str(clientId)
        if let username { body += str(username) }
        if let password { body += str(password) }
        return packet(connectType << 4, body)
    }

    static func subscribe(packetId: Int, topic: String, qos: UInt8 = 0) -> [UInt8] {
        var body: [UInt8] = [UInt8(packetId >> 8 & 0xFF), UInt8(packetId & 0xFF)]
        body += str(topic)
        body.append(qos)
        return packet(subscribeType << 4 | 0x02, body)
    }

    static func puback(_ id: Int) -> [UInt8] { [pubackType << 4, 2, UInt8(id >> 8 & 0xFF), UInt8(id & 0xFF)] }
    static func pingreq() -> [UInt8] { [pingreqType << 4, 0] }
    static func disconnect() -> [UInt8] { [disconnectType << 4, 0] }

    static func parsePublish(_ p: Packet) -> Publish? {
        let b = p.body
        guard b.count >= 2 else { return nil }
        let topicLen = Int(b[0]) << 8 | Int(b[1])
        guard b.count >= 2 + topicLen else { return nil }
        let topic = String(decoding: b[2..<(2 + topicLen)], as: UTF8.self)
        var pos = 2 + topicLen
        let qos = Int(p.flags >> 1 & 3)
        var id: Int?
        if qos > 0 {
            guard b.count >= pos + 2 else { return nil }
            id = Int(b[pos]) << 8 | Int(b[pos + 1])
            pos += 2
        }
        return Publish(topic: topic, payload: Array(b[pos...]), qos: qos, packetId: id)
    }

    static func encodeLength(_ length: Int) -> [UInt8] {
        var out: [UInt8] = []
        var x = length
        repeat {
            var digit = UInt8(x % 128)
            x /= 128
            if x > 0 { digit |= 0x80 }
            out.append(digit)
        } while x > 0
        return out
    }

    private static func packet(_ header: UInt8, _ body: [UInt8]) -> [UInt8] {
        [header] + encodeLength(body.count) + body
    }

    private static func str(_ s: String) -> [UInt8] {
        let bytes = Array(s.utf8)
        return [UInt8(bytes.count >> 8 & 0xFF), UInt8(bytes.count & 0xFF)] + bytes
    }

    /// Splits a byte stream (WebSocket messages may split or join packets) into packets.
    final class Parser {
        private var buf: [UInt8] = []

        func feed(_ data: [UInt8]) -> [Packet] {
            buf += data
            var result: [Packet] = []
            while buf.count >= 2 {
                var multiplier = 1
                var length = 0
                var pos = 1
                var complete = false
                while pos < buf.count && pos <= 4 {
                    let d = Int(buf[pos])
                    length += (d & 0x7F) * multiplier
                    multiplier *= 128
                    pos += 1
                    if d & 0x80 == 0 { complete = true; break }
                }
                if !complete {
                    if pos > 4 { buf = [] } // broken stream: drop it
                    break
                }
                guard buf.count >= pos + length else { break }
                let h = buf[0]
                result.append(Packet(type: h >> 4, flags: h & 0x0F, body: Array(buf[pos..<(pos + length)])))
                buf.removeFirst(pos + length)
            }
            return result
        }
    }
}
