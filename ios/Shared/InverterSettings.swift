import Foundation

/// The inverter's own settings (registers 5001..5033), as the original Sunline
/// app's "Param Setting" screen shows and changes them (same as Android).
///
/// Reading: the app asks for the 33 registers through wx/device/control and the
/// inverter answers on MQTT "<devId>/up" with a frame [5, 3, 66, data…, crc],
/// each value low byte first. Writing: [5, 6, reg (2 bytes), value (2 bytes),
/// 190, 91]. The last two bytes are what the original app always sends (its
/// checksum is computed over an empty array). The inverter answers a write
/// with an 8-byte frame [5, 6, …] (done) or a 5-byte frame [5, 0x86, …] (refused).
enum InverterSettings {
    static let firstReg = 5001
    static let count = 33

    enum Group: String, CaseIterable, Identifiable {
        case acInput = "Мережа (вхід AC)"
        case acOutput = "Вихід AC"
        case battery = "Батарея"
        case basic = "Основні"
        var id: String { rawValue }
    }

    struct Option: Hashable {
        let label: String
        let value: Int
    }

    enum Kind {
        /// Pick one of the options.
        case choice([Option])
        /// A number: raw values min...max by step; shown as raw × scale + unit.
        case range(min: Int, max: Int, step: Int, scale: Double, unit: String)
        /// A one-off command (clear, restore defaults); sends `value`.
        case action(value: Int, confirm: String)
        /// The original app has no values for this battery voltage.
        case unsupported
    }

    struct Setting: Identifiable {
        let reg: Int
        let title: String
        let group: Group
        let kind: Kind
        var hint: String? = nil
        var id: Int { reg }

        func valueLabel(_ raw: Int?) -> String {
            guard let raw else { return "—" }
            switch kind {
            case .choice(let options): return options.first(where: { $0.value == raw })?.label ?? "значення \(raw)"
            case .range(_, _, _, let scale, let unit): return InverterSettings.rangeLabel(raw, scale: scale, unit: unit)
            case .action: return ""
            case .unsupported: return "значення \(raw)"
            }
        }
    }

    static func rangeLabel(_ raw: Int, scale: Double, unit: String) -> String {
        scale == 1 ? "\(raw) \(unit)" : String(format: "%.1f %@", Double(raw) * scale, unit)
    }

    /// What the inverter is, from registers 4520 (battery: 1 = 24 V, 2 = 48 V,
    /// 3 = 12 V, 4 = 36 V, 5 = 60 V) and 4526 (nominal output voltage, V).
    struct Model: Equatable {
        var batteryCode = 1
        var nominalOutputV = 230

        var batteryLabel: String {
            switch batteryCode {
            case 0: return "без батареї"
            case 1: return "24 V"
            case 2: return "48 V"
            case 3: return "12 V"
            case 4: return "36 V"
            case 5: return "60 V"
            case 6: return "72 V"
            case 7: return "96 V"
            default: return "код \(batteryCode)"
            }
        }

        static func from(_ regs: [Int: Int]) -> Model {
            let b = regs[4520].flatMap { (1...7).contains($0) ? $0 : nil } ?? 1
            let v = regs[4526].flatMap { $0 > 0 ? $0 : nil } ?? 230
            return Model(batteryCode: b, nominalOutputV: v)
        }
    }

    private static let onOff = [Option(label: "Вимкнено", value: 0), Option(label: "Увімкнено", value: 1)]

    private static func volts(_ tenths: [Int]) -> [Option] {
        tenths.map { Option(label: $0 == 0 ? "Батарея повністю заряджена" : String(format: "%.1f V", Double($0) / 10), value: $0) }
    }

    private static func amps(_ a: [Int]) -> [Option] { a.map { Option(label: "\($0) A", value: $0) } }

    static func all(_ m: Model) -> [Setting] {
        let b = m.batteryCode
        func range(_ r12: ClosedRange<Int>?, _ r24: ClosedRange<Int>?, _ r48: ClosedRange<Int>?, _ r60: ClosedRange<Int>?) -> Kind {
            let r: ClosedRange<Int>?
            switch b {
            case 1: r = r24
            case 2: r = r48
            case 3: r = r12
            case 5: r = r60
            default: r = nil
            }
            guard let r else { return .unsupported }
            return .range(min: r.lowerBound, max: r.upperBound, step: 1, scale: 0.1, unit: "V")
        }
        let comebackUtility: Kind
        switch b {
        case 1: comebackUtility = .choice(volts([210, 215, 220, 225, 230, 235, 240, 245, 250, 255]))
        case 2: comebackUtility = .choice(volts([420, 430, 440, 450, 460, 470, 480, 490, 500, 510]))
        case 3: comebackUtility = .choice(volts([105, 108, 110, 113, 115, 118, 120, 123, 125, 128, 130, 133, 135, 138]))
        case 5: comebackUtility = .choice(volts([525, 537, 550, 563, 575, 588, 600, 613, 625, 638]))
        default: comebackUtility = .unsupported
        }
        let comebackBattery: Kind
        switch b {
        case 1: comebackBattery = .choice(volts([0, 240, 245, 250, 255, 260, 265, 270, 275, 280, 285, 290]))
        case 2: comebackBattery = .choice(volts([0, 480, 490, 500, 510, 520, 530, 540, 550, 560, 570, 580]))
        case 3: comebackBattery = .choice(volts([0, 120, 123, 125, 128, 130, 133, 138, 140, 143, 145, 148, 150]))
        case 4: comebackBattery = .choice(volts([0, 360, 368, 375, 383, 390, 398, 405, 413, 420, 428, 435]))
        case 5: comebackBattery = .choice(volts([0, 600, 613, 625, 638, 650, 663, 675, 688, 700, 713, 725]))
        default: comebackBattery = .unsupported
        }
        let outputVolts = m.nominalOutputV < 200 ? [100, 110, 120] : [220, 230, 240]
        let o = { (l: String, v: Int) in Option(label: l, value: v) }
        return [
            Setting(reg: 5019, title: "Діапазон вхідної напруги", group: .acInput, kind: .choice([
                o("Побутові прилади (APL, ширший)", 0), o("UPS (вужчий, швидше перемикання)", 1),
            ])),

            Setting(reg: 5018, title: "Пріоритет джерела для навантаження", group: .acOutput, kind: .choice([
                o("Мережа першою (UTI)", 0), o("Сонце першим (SOL)", 1), o("SBU: сонце → батарея → мережа", 2),
            ])),
            Setting(reg: 5021, title: "Вихідна частота", group: .acOutput, kind: .choice([o("50 Гц", 0), o("60 Гц", 1)])),
            Setting(reg: 5023, title: "Вихідна напруга", group: .acOutput, kind: .choice(outputVolts.map { o("\($0) V", $0) })),

            Setting(reg: 5017, title: "Пріоритет джерела заряду", group: .battery, kind: .choice([
                o("Мережа", 0), o("Сонце", 1), o("Мережа й сонце", 2), o("Лише сонце", 3),
            ])),
            Setting(reg: 5020, title: "Тип батареї", group: .battery, kind: .choice([
                o("AGM", 0), o("Наливна (Flooded)", 1), o("Користувацька (User)", 2), o("Літієва", 3),
            ])),
            Setting(reg: 5022, title: "Макс. загальний струм заряду", group: .battery,
                    kind: .choice(amps([2] + Array(stride(from: 5, through: 150, by: 5))))),
            Setting(reg: 5024, title: "Макс. струм заряду від мережі", group: .battery,
                    kind: .choice(amps([2] + Array(stride(from: 5, through: 120, by: 5))))),
            Setting(reg: 5025, title: "Повернення на мережу при напрузі АКБ", group: .battery, kind: comebackUtility, hint: "у режимі SBU"),
            Setting(reg: 5026, title: "Повернення на батарею при напрузі АКБ", group: .battery, kind: comebackBattery, hint: "у режимі SBU"),
            Setting(reg: 5027, title: "Напруга заряду C.V. (bulk)", group: .battery, kind: range(120...155, 250...315, 480...610, 625...800)),
            Setting(reg: 5028, title: "Напруга підтримувального заряду (float)", group: .battery, kind: range(120...155, 250...315, 480...610, 625...800)),
            Setting(reg: 5029, title: "Напруга відключення при розряді", group: .battery, kind: range(102...130, 200...240, 400...480, 500...600)),
            Setting(reg: 5011, title: "Вирівнювання (еквалізація) батареї", group: .battery, kind: .choice(onOff)),
            Setting(reg: 5012, title: "Запустити вирівнювання зараз", group: .battery, kind: .choice(onOff)),
            Setting(reg: 5030, title: "Напруга вирівнювання", group: .battery, kind: range(120...160, 250...315, 480...610, 600...800)),
            Setting(reg: 5031, title: "Час вирівнювання", group: .battery, kind: .range(min: 5, max: 900, step: 5, scale: 1, unit: "хв")),
            Setting(reg: 5032, title: "Тайм-аут вирівнювання", group: .battery, kind: .range(min: 5, max: 900, step: 5, scale: 1, unit: "хв")),
            Setting(reg: 5033, title: "Інтервал вирівнювання", group: .battery, kind: .range(min: 0, max: 90, step: 1, scale: 1, unit: "дн")),

            Setting(reg: 5002, title: "Звуковий сигнал", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5004, title: "Підсвітка LCD", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5005, title: "Автоперезапуск після перевантаження", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5006, title: "Автоперезапуск після перегріву", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5007, title: "Сигнал, коли зникає основне джерело", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5008, title: "Автоповернення на головний екран LCD", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5009, title: "Перехід на байпас при перевантаженні", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5010, title: "Запис кодів помилок", group: .basic, kind: .choice(onOff)),
            Setting(reg: 5013, title: "Віддалене ввімкнення / вимкнення", group: .basic, kind: .choice(onOff),
                    hint: "вимкнення зупиняє живлення будинку"),
            Setting(reg: 5001, title: "Очистити історію виробітку сонця", group: .basic,
                    kind: .action(value: 1, confirm: "Інвертор видалить накопичену статистику виробітку сонячної енергії. Повернути її не можна.")),
            Setting(reg: 5016, title: "Скинути до заводських налаштувань", group: .basic,
                    kind: .action(value: 1, confirm: "Усі налаштування інвертора, зокрема батареї, повернуться до заводських. Після цього перевірте тип батареї та напруги.")),
        ]
    }

    /// Settings that need an extra warning before they are changed.
    static func warning(_ s: Setting, value: Int) -> String? {
        if s.reg == 5013 && value == 0 {
            return "Інвертор вимкнеться і перестане живити будинок, доки його не ввімкнуть знову (тут або кнопкою на інверторі)."
        }
        if s.reg == 5020 { return "Неправильний тип батареї може її пошкодити. Перевірте, яка у вас батарея." }
        if case .range = s.kind, (5027...5030).contains(s.reg) {
            return "Неправильна напруга може пошкодити батарею. Звіртеся з паспортом батареї."
        }
        if s.reg == 5021 || s.reg == 5023 { return "Змінюйте лише якщо знаєте, що ваші прилади розраховані на це значення." }
        return nil
    }

    static func readAction() -> String {
        let r = [5, 3, firstReg >> 8 & 0xFF, firstReg & 0xFF, count >> 8 & 0xFF, count & 0xFF]
        let crc = InverterData.appCrc([r[0] << 8 | r[1], r[2] << 8 | r[3], r[4] << 8 | r[5]])
        return (r + [crc & 0xFF, crc >> 8 & 0xFF]).map(String.init).joined(separator: "-")
    }

    static func writeAction(reg: Int, value: Int) -> String {
        [5, 6, reg >> 8 & 0xFF, reg & 0xFF, value >> 8 & 0xFF, value & 0xFF, 190, 91].map(String.init).joined(separator: "-")
    }

    static func isSettingsFrame(_ b: [UInt8]) -> Bool {
        b.count >= 3 + 2 * count && b[0] == 5 && b[1] == 3 && Int(b[2]) == 2 * count
    }

    /// Register → value from a settings frame.
    static func parse(_ b: [UInt8]) -> [Int: Int] {
        var result: [Int: Int] = [:]
        for i in 0..<count {
            result[firstReg + i] = Int(b[4 + 2 * i]) << 8 | Int(b[3 + 2 * i])
        }
        return result
    }

    /// true = the write was accepted, false = refused, nil = not an answer to a write.
    static func writeResult(_ b: [UInt8]) -> Bool? {
        if b.count == 8 && b[0] == 5 && b[1] == 6 { return true }
        if b.count == 5 && b[1] == 134 { return false }
        return nil
    }

    /// A data frame (registers 4501…) as raw bytes on MQTT.
    static func isDataFrame(_ b: [UInt8]) -> Bool { b.count > 100 && b[0] == 5 && b[1] == 3 }

    static func dataRegisters(_ b: [UInt8]) -> [Int: Int]? {
        try? InverterData.parseRegisters(b.map { String(format: "%02X", $0) }.joined(separator: "-"))
    }
}

extension InverterData {
    /// CRC exactly as the original app's JS computes it (over 16-bit words, poly 0xA003).
    static func appCrc(_ words: [Int]) -> Int {
        var crc = 0xFFFF
        for w in words {
            crc ^= w
            for _ in 0..<8 {
                let lsb = crc & 1
                crc >>= 1
                if lsb == 1 { crc ^= 40963 }
            }
        }
        let lo = crc & 0xFF
        let hi = (crc >> 8) & 0xFF
        return lo << 8 | hi
    }
}
