import Charts
import SwiftUI
import WidgetKit

/// Current status and a chart of the day from the server's history.
struct StatusView: View {
    private let store = Store.shared

    enum Metric: String, CaseIterable, Identifiable {
        case battery = "АКБ %"
        case load = "Спож."
        case pv = "Сонце"
        case grid = "Мережа"
        var id: String { rawValue }
    }

    @State private var snap: Snapshot?
    @State private var refreshing = false
    @State private var day = Calendar.current.startOfDay(for: Date())
    @State private var metric = Metric.battery
    @State private var points: [SunlineAPI.HistoryPoint] = []
    @State private var historyError: String?
    @State private var loadingHistory = false

    var body: some View {
        NavigationStack {
            List {
                Section { statusCard }
                Section {
                    Picker("Показник", selection: $metric) {
                        ForEach(Metric.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    HStack {
                        Button { shiftDay(-1) } label: { Image(systemName: "chevron.left") }
                        Spacer()
                        Text(dayTitle).font(.headline)
                        Spacer()
                        Button { shiftDay(1) } label: { Image(systemName: "chevron.right") }
                            .disabled(Calendar.current.isDateInToday(day))
                    }
                    .buttonStyle(.borderless)
                    chart
                    Text(summary).font(.subheadline)
                } header: {
                    Text("Графік за день")
                } footer: {
                    Text("Смуга під графіком: зелена — світло було, червона — не було. Сервер зберігає дані кожні 5 хвилин.")
                }
            }
            .navigationTitle("Sunline")
            .refreshable { await refresh() }
            .toolbar {
                Button { Task { await refresh() } } label: {
                    if refreshing { ProgressView() } else { Image(systemName: "arrow.clockwise") }
                }
            }
        }
        .task {
            snap = store.snapshot
            await refresh()
        }
        .task(id: day) { await loadHistory() }
    }

    // MARK: status

    private var statusCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: snap?.gridOn == false ? "bolt.slash.fill" : "bolt.fill")
                    .foregroundStyle(snap?.gridOn == true ? .green : snap?.gridOn == false ? .red : .gray)
                    .font(.title)
                Text(snap?.gridOn == true ? "Світло є" : snap?.gridOn == false ? "Світла немає" : "Невідомо")
                    .font(.title2.bold())
                Spacer()
                Text(snap?.batteryPercent.map { "\($0)%" } ?? "—")
                    .font(.largeTitle.bold())
                    .foregroundStyle(batteryColor)
            }
            if let s = snap {
                Text("Навантаження: \(InverterData.formatPower(s.loadW))")
                Text("Вистачить на: \(InverterData.formatHours(store.runtimeHours(for: s)))")
                Text("Сонце: \(InverterData.formatPower(s.pvW))")
                if let err = s.error {
                    Text("⚠ \(err)").foregroundStyle(.red).font(.footnote)
                } else if let t = s.fetchedAt {
                    Text("оновлено \(t.formatted(date: .omitted, time: .shortened))" + sinceText)
                        .font(.footnote).foregroundStyle(.secondary)
                }
            } else {
                Text(store.isConfigured ? "Немає даних" : "Налаштуйте акаунт на вкладці «Налаштування»")
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 4)
    }

    private var sinceText: String {
        let g = store.gridState
        guard let since = g.since, let on = g.confirmed else { return "" }
        return " · \(on ? "світло є" : "світла немає") з \(since.formatted(date: .omitted, time: .shortened))"
    }

    private var batteryColor: Color {
        guard let b = snap?.batteryPercent else { return .primary }
        return b <= 20 ? .red : b <= 40 ? .orange : .green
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
                        .foregroundStyle(s.gridOn == true ? Color.green : s.gridOn == false ? Color.red : Color.gray)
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

    private func refresh() async {
        guard store.isConfigured else { return }
        refreshing = true
        snap = await Repository.refresh()
        refreshing = false
        WidgetCenter.shared.reloadAllTimelines()
        if Calendar.current.isDateInToday(day) { await loadHistory() }
    }

    private func loadHistory() async {
        guard store.isConfigured else { return }
        loadingHistory = true
        defer { loadingHistory = false }
        do {
            points = try await Repository.history(day: day)
            historyError = nil
        } catch {
            points = []
            historyError = "Помилка: \(error.localizedDescription)"
        }
    }
}
