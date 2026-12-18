import Foundation

/// Decoding of the inverter's "deviceData" string (same logic as the Android app).
///
/// The Sunline server returns the inverter's Modbus response frame as hex bytes
/// separated by "-":  05-03-8A-<data bytes...>-<crc>-<crc>
///   byte 0 = slave address (5), byte 1 = function (3), byte 2 = data byte count,
///   then 2 bytes per register starting at register 4501, low byte first.
enum InverterData {
    static let firstReg = 4501

    static let regWorkState = 4501        // 3 = inverter (battery), 4 = line (grid) ...
    static let regACInputVoltage = 4502   // x0.1 V
    static let regPVPower = 4505          // W
    static let regBatteryVoltage = 4506   // x0.1 V
    static let regBatteryPercent = 4507   // %
    static let regOutputActivePower = 4513 // W
    static let regStatusBits = 4553       // bit fields
    static let regPV2Power = 4563         // W, only on models with a 2nd PV input

    enum ParseError: LocalizedError {
        case badHex(String)
        case tooShort(Int)

        var errorDescription: String? {
            switch self {
            case .badHex(let s): return "Некоректні дані: \(s)"
            case .tooShort(let n): return "Замало даних (\(n) байт)"
            }
        }
    }

    static func parseRegisters(_ deviceData: String) throws -> [Int: Int] {
        let parts = deviceData.split(whereSeparator: { $0 == "-" || $0 == " " || $0 == ":" || $0 == "\n" })
        let bytes: [Int] = try parts.map { part in
            guard let v = Int(part, radix: 16) else { throw ParseError.badHex(String(part)) }
            return v & 0xFF
        }
        guard bytes.count >= 5 else { throw ParseError.tooShort(bytes.count) }
        // As in the original app, data past the declared byte count is still
        // read (stored history frames sometimes carry a short count).
        let available = bytes.count - 3
        let dataLen = min(available, max(bytes[2], available - 2))
        var regs: [Int: Int] = [:]
        var i = 0
        while 2 * i + 1 < dataLen {
            let lo = bytes[3 + 2 * i]
            let hi = bytes[3 + 2 * i + 1]
            regs[firstReg + i] = (hi << 8) | lo
            i += 1
        }
        return regs
    }

    static func reading(from regs: [Int: Int]) -> Reading {
        let acVoltage = regs[regACInputVoltage].map { Double($0) / 10.0 }
        let statusBits = regs[regStatusBits]
        // AC input status is bits 4-5: 0 = abnormal / no grid, 1 = feedback,
        // 2 = grid supplying, 3 = grid OK. The status wins over the voltage,
        // because some inverters report a residual input voltage without grid.
        let acBits = statusBits.map { ($0 >> 4) & 3 }
        let gridOn: Bool?
        if acBits == 0 {
            gridOn = false
        } else if let v = acVoltage {
            gridOn = v >= 90.0
        } else if acBits != nil {
            gridOn = true
        } else {
            gridOn = nil
        }
        return Reading(
            gridOn: gridOn,
            acVoltage: acVoltage,
            batteryPercent: regs[regBatteryPercent],
            batteryVoltage: regs[regBatteryVoltage].map { Double($0) / 10.0 },
            loadW: regs[regOutputActivePower],
            pvW: regs[regPVPower].map { $0 + (regs[regPV2Power] ?? 0) },
            workState: regs[regWorkState],
            statusBits: statusBits,
            acInputStatus: acBits
        )
    }

    /// Hours the battery can carry the current load: capacity × (SOC − min SOC) / load.
    static func runtimeHours(capacityKwh: Double, socPercent: Int?, minSocPercent: Int, loadW: Int?) -> Double? {
        guard let soc = socPercent, let load = loadW, capacityKwh > 0 else { return nil }
        if load < 5 { return .infinity }
        let usable = Double(max(soc - minSocPercent, 0)) / 100.0
        return capacityKwh * 1000.0 * usable / Double(load)
    }

    static func formatHours(_ h: Double?) -> String {
        guard let h, !h.isNaN else { return "—" }
        if h.isInfinite { return "∞" }
        if h >= 99 { return "99+ год" }
        let totalMin = Int((h * 60).rounded())
        let hh = totalMin / 60
        let mm = totalMin % 60
        return hh == 0 ? "\(mm) хв" : "\(hh) г \(String(format: "%02d", mm)) хв"
    }

    static func formatPower(_ w: Int?) -> String {
        guard let w else { return "—" }
        return w >= 1000 ? String(format: "%.1f kW", Double(w) / 1000.0) : "\(w) W"
    }
}

struct Reading: Equatable {
    var gridOn: Bool?
    var acVoltage: Double?
    var batteryPercent: Int?
    var batteryVoltage: Double?
    var loadW: Int?
    /// PV1 + PV2 power, W.
    var pvW: Int?
    var workState: Int?
    var statusBits: Int?
    /// Bits 4-5 of register 4553, see `reading(from:)`.
    var acInputStatus: Int? = nil

    static func acInputStatusName(_ v: Int?) -> String {
        switch v {
        case 0?: return "0 (немає / аварія)"
        case 1?: return "1 (приймає енергію)"
        case 2?: return "2 (живить)"
        case 3?: return "3 (OK)"
        default: return "?"
        }
    }
}
