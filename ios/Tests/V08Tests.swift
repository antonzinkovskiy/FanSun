import XCTest

final class V08Tests: XCTestCase {

    private func freshDefaults() -> UserDefaults {
        UserDefaults(suiteName: "test-\(UUID().uuidString)")!
    }

    // MARK: stations

    func testStationsSaveUpdateRemove() {
        let store = Store(defaults: freshDefaults())
        XCTAssertTrue(store.stations.isEmpty)
        store.save(Station(id: "a", label: "Дім", account: "u", passwordMd5: "x"))
        store.save(Station(id: "b", label: "Дача"))
        XCTAssertEqual(store.stations.map(\.label), ["Дім", "Дача"])
        XCTAssertEqual(store.configuredStations.map(\.id), ["a"])
        store.update("a") { $0.token = "t" }
        XCTAssertEqual(store.station("a")?.token, "t")
        XCTAssertEqual(store.station("missing")?.id, "a", "unknown id falls back to the first station")
        store.setSnapshot(.sample, for: "b")
        store.remove("b")
        XCTAssertEqual(store.stations.map(\.id), ["a"])
        XCTAssertNil(store.snapshot("b"))
    }

    func testMigratesSingleAccount() throws {
        let d = freshDefaults()
        d.set("anton", forKey: "account")
        d.set("md5", forKey: "password_md5")
        d.set("DEV1", forKey: "device_id")
        d.set(4.8, forKey: "capacity_kwh")
        d.set(try JSONEncoder().encode(Snapshot.sample), forKey: "snapshot")
        let store = Store(defaults: d)
        let s = try XCTUnwrap(store.stations.first)
        XCTAssertEqual(store.stations.count, 1)
        XCTAssertEqual(s.account, "anton")
        XCTAssertEqual(s.deviceId, "DEV1")
        XCTAssertEqual(s.capacityKwh, 4.8)
        XCTAssertEqual(store.snapshot(s.id), .sample)
        XCTAssertNil(d.string(forKey: "account"))
        XCTAssertEqual(Store(defaults: d).stations.count, 1, "migration runs once")
    }

    // MARK: registration

    func testRegistrationValidation() {
        XCTAssertEqual(SunlineAPI.validateRegistration(username: "", email: "a@b.c", password: "123456", repeat: "123456"), "Введіть логін")
        XCTAssertNotNil(SunlineAPI.validateRegistration(username: "a@b.c", email: "a@b.c", password: "123456", repeat: "123456"))
        XCTAssertNotNil(SunlineAPI.validateRegistration(username: "anton", email: "a@b.c", password: "123", repeat: "123"))
        XCTAssertNotNil(SunlineAPI.validateRegistration(username: "anton", email: "a@b.c", password: "123456", repeat: "654321"))
        XCTAssertNotNil(SunlineAPI.validateRegistration(username: "anton", email: "nope", password: "123456", repeat: "123456"))
        XCTAssertNil(SunlineAPI.validateRegistration(username: "anton", email: "a@b.c", password: "123456", repeat: "123456"))
    }

    // MARK: stats

    func testEnergyAndEvents() {
        let t0 = Date(timeIntervalSince1970: 0)
        let pts: [(Date, Double?)] = [(t0, 1000), (t0.addingTimeInterval(1800), 1000), (t0.addingTimeInterval(3600), nil)]
        XCTAssertEqual(HistoryStats.energyWh(pts), 333.33, accuracy: 0.1, "steps are capped at 10 minutes")
        XCTAssertEqual(HistoryStats.energyWh([(t0, 600), (t0.addingTimeInterval(300), 600)]), 50, accuracy: 0.01)

        let ev = HistoryStats.events([
            (t0, true, 90), (t0.addingTimeInterval(300), false, 89),
            (t0.addingTimeInterval(600), nil, nil), (t0.addingTimeInterval(900), true, 80),
        ])
        XCTAssertEqual(ev.map(\.gridOn), [false, true])
        XCTAssertNil(ev[0].previous)
        XCTAssertEqual(ev[1].previous, 600)
        XCTAssertEqual(ev[1].batteryPercent, 80)
    }

    // MARK: inverter settings

    func testCommandsMatchOriginalApp() {
        XCTAssertEqual(InverterSettings.readAction(), "5-3-19-137-0-33-110-227")
        XCTAssertEqual(InverterSettings.writeAction(reg: 5018, value: 2), "5-6-19-154-0-2-190-91")
    }

    func testParseSettingsFrame() {
        var b: [UInt8] = [5, 3, 66]
        for i in 0..<33 {
            let v = 5001 + i == 5027 ? 564 : i
            b += [UInt8(v & 0xFF), UInt8(v >> 8)]
        }
        b += [0, 0]
        XCTAssertTrue(InverterSettings.isSettingsFrame(b))
        let regs = InverterSettings.parse(b)
        XCTAssertEqual(regs[5001], 0)
        XCTAssertEqual(regs[5018], 17)
        XCTAssertEqual(regs[5027], 564)
        XCTAssertFalse(InverterSettings.isSettingsFrame([5, 3, 138] + Array(repeating: 0, count: 140)))
    }

    func testWriteResult() {
        XCTAssertEqual(InverterSettings.writeResult([5, 6, 19, 154, 0, 2, 1, 2]), true)
        XCTAssertEqual(InverterSettings.writeResult([5, 134, 2, 3, 4]), false)
        XCTAssertNil(InverterSettings.writeResult([5, 3, 66]))
    }

    func testSettingsPerBattery() {
        let s24 = InverterSettings.all(.init(batteryCode: 1, nominalOutputV: 230))
        let s48 = InverterSettings.all(.init(batteryCode: 2, nominalOutputV: 120))
        XCTAssertEqual(s24.count, 30)
        XCTAssertEqual(Set(s24.map(\.reg)).count, 30)
        let bulk48 = s48.first { $0.reg == 5027 }!
        XCTAssertEqual(bulk48.valueLabel(564), "56.4 V")
        let out = s48.first { $0.reg == 5023 }!
        XCTAssertEqual(out.valueLabel(110), "110 V")
        let s36 = InverterSettings.all(.init(batteryCode: 4, nominalOutputV: 230))
        if case .unsupported = s36.first(where: { $0.reg == 5027 })!.kind {} else { XCTFail("36 V has no bulk range") }
        XCTAssertNotNil(InverterSettings.warning(s24.first { $0.reg == 5013 }!, value: 0))
        XCTAssertNil(InverterSettings.warning(s24.first { $0.reg == 5013 }!, value: 1))
        XCTAssertEqual(InverterSettings.Model.from([4520: 2, 4526: 230]), .init(batteryCode: 2, nominalOutputV: 230))
    }

    // MARK: MQTT

    func testMqttRoundTrip() throws {
        let connect = MqttCodec.connect(clientId: "c", username: "admin", password: "public", keepAlive: 30)
        XCTAssertEqual(connect[0], 0x10)
        XCTAssertEqual(Int(connect[1]), connect.count - 2)

        // A PUBLISH split across two WebSocket messages, followed by a PINGRESP.
        let topic = Array("DEV/up".utf8)
        let payload: [UInt8] = [5, 6, 1, 2]
        let body = [UInt8(0), UInt8(topic.count)] + topic + payload
        let packet = [UInt8(0x30)] + MqttCodec.encodeLength(body.count) + body
        let parser = MqttCodec.Parser()
        XCTAssertTrue(parser.feed(Array(packet.prefix(5))).isEmpty)
        let got = parser.feed(Array(packet.dropFirst(5)) + [0xD0, 0])
        XCTAssertEqual(got.count, 2)
        let pub = try XCTUnwrap(MqttCodec.parsePublish(got[0]))
        XCTAssertEqual(pub.topic, "DEV/up")
        XCTAssertEqual(pub.payload, payload)
        XCTAssertEqual(got[1].type, MqttCodec.pingrespType)
        XCTAssertEqual(MqttCodec.encodeLength(321), [0xC1, 0x02])
    }
}
