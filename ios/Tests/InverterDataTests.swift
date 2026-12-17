import XCTest

final class InverterDataTests: XCTestCase {

    /// Builds a frame like the server's deviceData: 05-03-<len>-<lo hi ...>-<crc>-<crc>.
    private func frame(_ values: [Int: Int], regs: Int = 69) -> String {
        var bytes = [5, 3, regs * 2]
        for i in 0..<regs {
            let v = values[InverterData.firstReg + i] ?? 0
            bytes.append(v & 0xFF)
            bytes.append((v >> 8) & 0xFF)
        }
        bytes += [0xAB, 0xCD]
        return bytes.map { String(format: "%02X", $0) }.joined(separator: "-")
    }

    func testParsesGridBatteryAndLoad() throws {
        let data = frame([4501: 4, 4502: 2305, 4506: 528, 4507: 78, 4513: 640, 4553: (3 << 4) | 2])
        let r = InverterData.reading(from: try InverterData.parseRegisters(data))
        XCTAssertEqual(r.gridOn, true)
        XCTAssertEqual(r.acVoltage!, 230.5, accuracy: 0.01)
        XCTAssertEqual(r.batteryPercent, 78)
        XCTAssertEqual(r.loadW, 640)
        XCTAssertEqual(r.batteryVoltage!, 52.8, accuracy: 0.01)
    }

    func testNoGridWhenVoltageZero() throws {
        let r = InverterData.reading(from: try InverterData.parseRegisters(frame([4502: 0, 4507: 50])))
        XCTAssertEqual(r.gridOn, false)
    }

    func testNoGridWhenStatusSaysAbnormalEvenWithVoltage() throws {
        // Residual voltage on the input, but AC input status (bits 4-5) = 0.
        let r = InverterData.reading(from: try InverterData.parseRegisters(frame([4502: 1200, 4553: 2])))
        XCTAssertEqual(r.gridOn, false)
        XCTAssertEqual(r.acInputStatus, 0)
    }

    func testGridOnWhenStatusOk() throws {
        let r = InverterData.reading(from: try InverterData.parseRegisters(frame([4502: 2300, 4553: 3 << 4])))
        XCTAssertEqual(r.gridOn, true)
    }

    func testLargeValuesUseHighByte() throws {
        let r = InverterData.reading(from: try InverterData.parseRegisters(frame([4513: 3456])))
        XCTAssertEqual(r.loadW, 3456)
    }

    func testPvPowerSumsBothInputs() throws {
        let r = InverterData.reading(from: try InverterData.parseRegisters(frame([4505: 1200, 4563: 300])))
        XCTAssertEqual(r.pvW, 1500)
    }

    func testRuntime() {
        XCTAssertEqual(InverterData.runtimeHours(capacityKwh: 5, socPercent: 60, minSocPercent: 10, loadW: 500)!, 5.0, accuracy: 0.001)
        XCTAssertTrue(InverterData.runtimeHours(capacityKwh: 5, socPercent: 60, minSocPercent: 10, loadW: 0)!.isInfinite)
        XCTAssertEqual(InverterData.formatHours(5.0), "5 г 00 хв")
        XCTAssertEqual(InverterData.formatHours(0.75), "45 хв")
    }

    func testMd5AndAccountField() {
        XCTAssertEqual(SunlineAPI.md5("123456"), "e10adc3949ba59abbe56e057f20f883e")
        XCTAssertEqual(SunlineAPI.accountField("user@example.com"), "email")
        XCTAssertEqual(SunlineAPI.accountField("13812345678"), "mobile")
        XCTAssertEqual(SunlineAPI.accountField("anton"), "username")
    }

    func testSnapshotRoundTrip() throws {
        let store = Store(defaults: UserDefaults(suiteName: "test-\(UUID().uuidString)"))
        store.snapshot = .sample
        XCTAssertEqual(store.snapshot, .sample)
    }
}
