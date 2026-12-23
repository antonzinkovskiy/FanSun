import Charts
import SwiftUI
import WidgetKit

/// Charts of a station: a day timeline with events, and a month calendar of outages.
struct ChartsView: View {
    let stationId: String
    private let store = Store.shared

    enum Mode: String, CaseIterable, Identifiable {
        case day = "День"
        case month = "Місяць"
        var id: String { rawValue }
    }

    enum Metric: String, CaseIterable, Identifiable {
        case battery = "АКБ %"
        case load = "Спож."
        case pv = "Сонце"
        case grid = "Мережа"
        var id: String { rawValue }
    }

    @State private var mode = Mode.day
    @State private var day = Calendar.current.startOfDay(for: Date())
    @State private var metric = Metric.battery
    @State private var points: [SunlineAPI.HistoryPoint] = []
    @State private var historyError: String?
    @State private var loadingHistory = false

    var body: some View {
        List {
            Section {
                Picker("Вигляд", selection: $mode) {
                    ForEach(Mode.allCases) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)
            }
            if mode == .day {
                Section {
                    Picker("Показник", selection: $metric) {
                        ForEach(Metric.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    HStack {
                        Button { shiftDay(-1) } label: { Image(systemName: "chevron.left") }
                            .accessibilityLabel("Попередній день")
                        Spacer()
                        Text(dayTitle).font(.headline)
                        Spacer()
                        Button { shiftDay(1) } label: { Image(systemName: "chevron.right") }
                            .disabled(Calendar.current.isDateInToday(day))
                            .accessibilityLabel("Наступний день")
                    }
                    .buttonStyle(.borderless)
                    chart
                    Text(summary).font(.subheadline)
                } footer: {
                    Text("Смуга під графіком: синя — світло було, червона — не було. Сервер зберігає дані кожні 5 хвилин.")
                }
                Section("Події") {
                    let events = HistoryStats.events(points.map { ($0.time, $0.reading.gridOn, $0.reading.batteryPercent) })
                    if events.isEmpty {
                        Text(points.isEmpty ? "—" : "Світло не зникало").foregroundStyle(.secondary)
                    }
                    ForEach(events) { e in
                        HStack(alignment: .top) {
                            Image(systemName: e.gridOn ? "bolt.fill" : "bolt.slash.fill")
                                .foregroundStyle(e.gridOn ? Palette.grid : Palette.red)
                            VStack(alignment: .leading) {
                                Text("\(e.time.formatted(date: .omitted, time: .shortened)) · \(e.gridOn ? "світло з'явилося" : "світло зникло")")
                                if let detail = eventDetail(e) {
                                    Text(detail).font(.footnote).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            } else {
                MonthView(stationId: stationId) { d in
                    day = d
                    mode = .day
                }
            }
        }
        .navigationTitle("Графіки")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: day) { await loadHistory() }
    }

    private func eventDetail(_ e: HistoryStats.Event) -> String? {
        var parts: [String] = []
        if let p = e.previous { parts.append((e.gridOn ? "не було " : "було ") + InverterData.formatHours(p / 3600)) }
        if let b = e.batteryPercent { parts.append("АКБ \(b)%") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    // MARK: chart

    private func value(_ r: Reading) -> Double? {
        switch metric {
        case .battery: return r.batteryPercent.map(Double.init)
        case .load: return r.loadW.map(Double.init)
        case .pv: return r.pvW.map(Double.init)
        case .grid: return r.acVoltage
        }
    }

    private var unit: String {
        switch metric {
        case .battery: return "%"
        case .load, .pv: return "W"
        case .grid: return "V"
        }
    }

    private var color: Color {
        switch metric {
        case .battery: return .green
        case .load: return .orange
        case .pv: return .yellow
        case .grid: return .purple
        }
    }

    private var yMax: Double {
        switch metric {
        case .battery: return 100
        case .grid: return 260
        default: return max(points.compactMap { value($0.reading) }.max() ?? 0, 100) * 1.1
        }
    }

    private var segments: [HistoryStats.Segment] {
        HistoryStats.segments(points.map { ($0.time, $0.reading.gridOn) }, until: Date())
    }

    @ViewBuilder private var chart: some View {
        if loadingHistory && points.isEmpty {
            ProgressView().frame(maxWidth: .infinity, minHeight: 220)
        } else if points.isEmpty {
            Text(historyError ?? "Немає даних за цей день")
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, minHeight: 220)
        } else {
            let end = Calendar.current.date(byAdding: .day, value: 1, to: day) ?? day
            VStack(spacing: 4) {
                Chart {
                    ForEach(points, id: \.time) { p in
                        if let v = value(p.reading) {
                            AreaMark(x: .value("Час", p.time), y: .value(unit, v))
                                .foregroundStyle(color.opacity(0.2))
                            LineMark(x: .value("Час", p.time), y: .value(unit, v))
                                .foregroundStyle(color)
                        }
                    }
                }
                .chartXScale(domain: day...end)
                .chartYScale(domain: 0...yMax)
                .frame(height: 200)

                Chart(segments) { s in
                    RectangleMark(xStart: .value("Від", s.start), xEnd: .value("До", s.end), y: .value("", 0))
                        .foregroundStyle(s.gridOn == true ? Palette.grid : s.gridOn == false ? Palette.red : Color.gray)
                }
                .chartXScale(domain: day...end)
                .chartXAxis(.hidden)
                .chartYAxis(.hidden)
                .frame(height: 10)
            }
        }
    }

    private var summary: String {
        guard !points.isEmpty else { return "" }
        let out = HistoryStats.outages(points.map { ($0.time, $0.reading.gridOn) }, until: Date())
        var text = out.count == 0 ? "Без відключень" : "Без світла: \(InverterData.formatHours(out.total / 3600)) (\(out.count) раз(и))"
        let values = points.compactMap { value($0.reading) }
        if let lo = values.min(), let hi = values.max() {
            text += "\nМін \(Int(lo)) \(unit) · макс \(Int(hi)) \(unit)"
            if unit == "W" {
                var wh = 0.0
                for i in 0..<(points.count - 1) {
                    if let v = value(points[i].reading) {
                        wh += v * min(points[i + 1].time.timeIntervalSince(points[i].time), HistoryStats.maxStep) / 3600
                    }
                }
                text += String(format: " · ≈ %.1f кВт·год", wh / 1000)
            }
        }
        return text
    }

    private var dayTitle: String {
        let cal = Calendar.current
        if cal.isDateInToday(day) { return "Сьогодні" }
        if cal.isDateInYesterday(day) { return "Вчора" }
        return day.formatted(date: .long, time: .omitted)
    }

    private func shiftDay(_ delta: Int) {
        if let d = Calendar.current.date(byAdding: .day, value: delta, to: day), d <= Date() { day = d }
    }

    // MARK: loading

    private func loadHistory() async {
        loadingHistory = true
        defer { loadingHistory = false }
        do {
            points = try await Repository.history(stationId, day: day)
            historyError = nil
        } catch {
            points = []
            historyError = "Помилка: \(error.localizedDescription)"
        }
    }
}

/// A month calendar: hours without grid for every day.
struct MonthView: View {
    let stationId: String
    let onPick: (Date) -> Void

    @State private var month = Calendar.current.dateInterval(of: .month, for: Date())!.start
    /// Day start → hours without grid; nil value = the day could not be loaded.
    @State private var hours: [Date: Double?] = [:]
    @State private var loading = false

    private var cal: Calendar {
        var c = Calendar.current
        c.firstWeekday = 2 // Monday
        return c
    }

    var body: some View {
        Section {
            HStack {
                Button { shift(-1) } label: { Image(systemName: "chevron.left") }
                    .accessibilityLabel("Попередній місяць")
                Spacer()
                Text(month.formatted(.dateTime.month(.wide).year())).font(.headline)
                Spacer()
                Button { shift(1) } label: { Image(systemName: "chevron.right") }
                    .disabled(cal.isDate(month, equalTo: Date(), toGranularity: .month))
                    .accessibilityLabel("Наступний місяць")
            }
            .buttonStyle(.borderless)

            let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(["Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Нд"], id: \.self) {
                    Text($0).font(.caption2).foregroundStyle(.secondary)
                }
                ForEach(0..<leadingBlanks, id: \.self) { _ in Color.clear.frame(height: 44) }
                ForEach(days, id: \.self) { d in dayCell(d) }
            }
            Text(total).font(.subheadline)
        } header: {
            Text("За місяць")
        } footer: {
            Text("У клітинці — години без світла за день. «?» — даних за день немає або їх не вдалося завантажити. Натисніть на день, щоб відкрити його графік.")
        }
        .task(id: month) { await load() }
    }

    private var days: [Date] {
        guard let range = cal.range(of: .day, in: .month, for: month) else { return [] }
        return range.compactMap { cal.date(byAdding: .day, value: $0 - 1, to: month) }
    }

    private var leadingBlanks: Int {
        (cal.component(.weekday, from: month) - cal.firstWeekday + 7) % 7
    }

    @ViewBuilder private func dayCell(_ d: Date) -> some View {
        let future = d > Date()
        let entry = hours[d]
        let h: Double? = entry ?? nil
        let color: Color = h == nil ? Color.gray.opacity(0.12) : h! == 0 ? Palette.batBg : h! < 4 ? Palette.pvBg : Palette.redBg
        Button { if !future { onPick(d) } } label: {
            VStack(spacing: 1) {
                Text("\(cal.component(.day, from: d))").font(.caption.bold())
                Text(label(entry, future: future)).font(.system(size: 10)).lineLimit(1).minimumScaleFactor(0.6)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(RoundedRectangle(cornerRadius: 8).fill(future ? Color.clear : color))
        }
        .buttonStyle(.plain)
        .disabled(future)
    }

    private func label(_ entry: Double??, future: Bool) -> String {
        if future { return "" }
        switch entry {
        case .none: return loading ? "…" : ""
        case .some(.none): return "?"
        case .some(.some(let h)): return h == 0 ? "0" : String(format: "%.1f", h)
        }
    }

    private var total: String {
        let known = hours.values.compactMap { $0 }
        guard !known.isEmpty else { return loading ? "Завантаження…" : "" }
        let sum = known.reduce(0, +)
        let daysOff = known.filter { $0 > 0 }.count
        return "Без світла: \(InverterData.formatHours(sum)) за \(daysOff) дн."
    }

    private func shift(_ delta: Int) {
        if let m = cal.date(byAdding: .month, value: delta, to: month), m <= Date() { month = m }
    }

    private func load() async {
        loading = true
        defer { loading = false }
        hours = [:]
        let list = days.filter { $0 <= Date() }
        let id = stationId
        // A few days at a time, so the server is not flooded.
        for chunk in stride(from: 0, to: list.count, by: 4).map({ Array(list[$0..<min($0 + 4, list.count)]) }) {
            if Task.isCancelled { return }
            let results = await withTaskGroup(of: (Date, Double?).self) { group -> [(Date, Double?)] in
                for d in chunk {
                    group.addTask {
                        guard let pts = try? await Repository.history(id, day: d), !pts.isEmpty else { return (d, nil) }
                        let end = min(Date(), Calendar.current.date(byAdding: .day, value: 1, to: d) ?? d)
                        let out = HistoryStats.outages(pts.map { ($0.time, $0.reading.gridOn) }, until: end)
                        return (d, out.total / 3600)
                    }
                }
                var r: [(Date, Double?)] = []
                for await x in group { r.append(x) }
                return r
            }
            for (d, h) in results { hours[d] = .some(h) }
        }
    }
}
