import SwiftUI

/// Colours of the app (same palette as the Android version).
enum Palette {
    static func hex(_ v: UInt32) -> Color {
        Color(red: Double(v >> 16 & 0xFF) / 255, green: Double(v >> 8 & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
    }
    static let bg = hex(0xF3F5F9)
    static let text = hex(0x0F172A)
    static let muted = hex(0x475569)
    static let pv = hex(0xF59E0B), pvBg = hex(0xFEF3C7)
    static let grid = hex(0x2563EB), gridBg = hex(0xDBEAFE)
    static let bat = hex(0x16A34A), batBg = hex(0xDCFCE7)
    static let load = hex(0x7C3AED), loadBg = hex(0xEDE9FE)
    static let red = hex(0xDC2626), redBg = hex(0xFEE2E2)
    static let night = hex(0x0B1020), nightCard = hex(0x141B2E), nightMuted = hex(0x94A3B8)

    static func battery(_ p: Int?) -> Color {
        guard let p else { return muted }
        if p <= 20 { return red }
        if p <= 40 { return hex(0xD97706) }
        return bat
    }
}

/// +1 charging, -1 discharging, 0 unknown/idle, guessed from the flows.
func batteryDirection(_ s: Snapshot?) -> Int {
    guard let s, let soc = s.batteryPercent else { return 0 }
    let pv = s.pvW ?? 0
    let load = s.loadW ?? 0
    if s.gridOn == false && load > pv + 20 { return -1 }
    if soc >= 100 { return 0 }
    if pv > load + 20 { return 1 }
    if s.gridOn == true { return 1 }
    return 0
}

/// Energy flow: sun, grid, battery and house around the inverter. Moving dots
/// show which way energy goes; with Reduce Motion they stay still.
struct FlowView: View {
    let snapshot: Snapshot?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Link {
        let from: CGPoint
        let color: Color
        /// +1 towards the inverter, -1 away from it, 0 nothing flows.
        let dir: Int
    }

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height
            let center = CGPoint(x: w / 2, y: h / 2)
            let sun = CGPoint(x: w * 0.2, y: h * 0.2)
            let grid = CGPoint(x: w * 0.8, y: h * 0.2)
            let battery = CGPoint(x: w * 0.2, y: h * 0.8)
            let house = CGPoint(x: w * 0.8, y: h * 0.8)
            let s = snapshot
            let links = [
                Link(from: sun, color: Palette.pv, dir: (s?.pvW ?? 0) > 5 ? 1 : 0),
                Link(from: grid, color: Palette.grid, dir: s?.gridOn == true ? 1 : 0),
                Link(from: battery, color: Palette.bat, dir: -batteryDirection(s)),
                Link(from: house, color: Palette.load, dir: (s?.loadW ?? 0) > 5 ? -1 : 0),
            ]
            ZStack {
                TimelineView(.animation(paused: reduceMotion)) { tl in
                    let phase = reduceMotion ? 0.5 : tl.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.8) / 1.8
                    Canvas { ctx, _ in
                        for l in links {
                            var p = Path()
                            p.move(to: l.from)
                            p.addLine(to: center)
                            ctx.stroke(p, with: .color(l.dir == 0 ? Color.gray.opacity(0.25) : l.color.opacity(0.35)),
                                       style: StrokeStyle(lineWidth: 3, lineCap: .round))
                            guard l.dir != 0 else { continue }
                            for k in 0..<3 {
                                var t = (phase + Double(k) / 3).truncatingRemainder(dividingBy: 1)
                                if l.dir < 0 { t = 1 - t }
                                let x = l.from.x + (center.x - l.from.x) * t
                                let y = l.from.y + (center.y - l.from.y) * t
                                ctx.fill(Path(ellipseIn: CGRect(x: x - 4, y: y - 4, width: 8, height: 8)), with: .color(l.color))
                            }
                        }
                    }
                }
                Image(systemName: "cpu")
                    .font(.title2)
                    .foregroundStyle(Palette.text)
                    .frame(width: 52, height: 52)
                    .background(Circle().fill(.white).shadow(radius: 2))
                    .position(center)
                node("sun.max.fill", InverterData.formatPower(s?.pvW), "сонце", Palette.pv, Palette.pvBg).position(sun)
                node(s?.gridOn == false ? "bolt.slash.fill" : "bolt.fill",
                     s?.gridOn == true ? (s?.gridVoltage.map { "\(Int($0.rounded())) V" } ?? "є") : s?.gridOn == false ? "немає" : "—",
                     "мережа", s?.gridOn == false ? Palette.red : Palette.grid, s?.gridOn == false ? Palette.redBg : Palette.gridBg)
                    .position(grid)
                node("battery.75percent", s?.batteryPercent.map { "\($0)%" } ?? "—",
                     batteryCaption(s), Palette.battery(s?.batteryPercent), Palette.batBg)
                    .position(battery)
                node("house.fill", InverterData.formatPower(s?.loadW), "будинок", Palette.load, Palette.loadBg).position(house)
            }
        }
        .frame(height: 260)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityText)
    }

    private func batteryCaption(_ s: Snapshot?) -> String {
        switch batteryDirection(s) {
        case 1: return "заряджається"
        case -1: return "розряджається"
        default: return "АКБ"
        }
    }

    private func node(_ symbol: String, _ value: String, _ caption: String, _ color: Color, _ bg: Color) -> some View {
        VStack(spacing: 2) {
            Image(systemName: symbol).font(.title3).foregroundStyle(color)
            Text(value).font(.headline.monospacedDigit()).foregroundStyle(Palette.text).lineLimit(1).minimumScaleFactor(0.6)
            Text(caption).font(.caption2).foregroundStyle(Palette.muted).lineLimit(1)
        }
        .frame(width: 96, height: 82)
        .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(bg))
    }

    private var accessibilityText: String {
        let s = snapshot
        let grid = s?.gridOn == true ? "світло є" : s?.gridOn == false ? "світла немає" : "стан мережі невідомий"
        return "\(grid), сонце \(InverterData.formatPower(s?.pvW)), заряд \(s?.batteryPercent.map { "\($0)%" } ?? "невідомий"), будинок споживає \(InverterData.formatPower(s?.loadW))"
    }
}

/// Big battery ring for the outage screen.
struct RingView: View {
    let percent: Int?
    let caption: String

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.12), lineWidth: 16)
            Circle()
                .trim(from: 0, to: CGFloat(percent ?? 0) / 100)
                .stroke(Palette.battery(percent), style: StrokeStyle(lineWidth: 16, lineCap: .round))
                .rotationEffect(.degrees(-90))
            VStack(spacing: 2) {
                Text(percent.map { "\($0)%" } ?? "—")
                    .font(.system(size: 52, weight: .bold, design: .rounded))
                    .foregroundStyle(.white)
                Text(caption).font(.subheadline).foregroundStyle(Palette.nightMuted)
            }
        }
        .frame(width: 200, height: 200)
        .accessibilityElement(children: .combine)
    }
}
