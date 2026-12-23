import SwiftUI
import WidgetKit

/// One station: the energy flows, or the dark outage screen while there is no grid.
struct StationView: View {
    let stationId: String
    @Binding var path: [Route]

    private let store = Store.shared
    @State private var station: Station?
    @State private var snap: Snapshot?
    @State private var today: [SunlineAPI.HistoryPoint] = []
    @State private var refreshing = false

    private var outage: Bool { snap?.gridOn == false }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                if outage { outageHero } else {
                    FlowView(snapshot: snap)
                        .padding(.vertical, 8)
                        .background(RoundedRectangle(cornerRadius: 24, style: .continuous).fill(.white))
                }
                tiles
                buttons
                Text(statusLine)
                    .font(.footnote)
                    .foregroundStyle(outage ? Palette.nightMuted : Palette.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding()
        }
        .background(outage ? Palette.night : Palette.bg)
        .navigationTitle(station?.label ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarColorScheme(outage ? .dark : nil, for: .navigationBar)
        .toolbarBackground(outage ? Palette.night : Palette.bg, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .refreshable { await refresh() }
        .toolbar {
            Button { Task { await refresh() } } label: {
                if refreshing { ProgressView() } else { Image(systemName: "arrow.clockwise") }
            }
            .accessibilityLabel("Оновити")
        }
        .onAppear {
            station = store.station(stationId)
            snap = store.snapshot(stationId)
        }
        .task { await refresh() }
        .task {
            // Re-read the stored values now and then (the widget may refresh them too).
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60_000_000_000)
                await refresh()
            }
        }
    }

    // MARK: outage

    private var outageHero: some View {
        let since = store.gridState(stationId).since
        let h = station?.runtimeHours(for: snap)
        let minSoc = station?.minSocPercent ?? 10
        return VStack(spacing: 14) {
            Label(since.map { "Світла немає з \($0.formatted(date: .omitted, time: .shortened))" } ?? "Світла немає",
                  systemImage: "bolt.slash.fill")
                .font(.headline)
                .foregroundStyle(.white)
                .padding(.horizontal, 16).padding(.vertical, 8)
                .background(Capsule().fill(Palette.red))
            RingView(percent: snap?.batteryPercent, caption: "заряд АКБ")
            Text("вистачить на").foregroundStyle(Palette.nightMuted)
            Text(InverterData.formatHours(h))
                .font(.system(size: 40, weight: .bold, design: .rounded))
                .foregroundStyle(.white)
            Text(untilText(h, minSoc: minSoc)).foregroundStyle(Palette.nightMuted)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 20)
        .background(RoundedRectangle(cornerRadius: 24, style: .continuous).fill(Palette.nightCard))
    }

    private func untilText(_ h: Double?, minSoc: Int) -> String {
        guard let h, h.isFinite else { return "до \(minSoc)%" }
        let t = Date().addingTimeInterval(h * 3600)
        return "до \(minSoc)% · приблизно до \(t.formatted(date: .omitted, time: .shortened))"
    }

    // MARK: tiles

    private var tiles: some View {
        let now = Date()
        let known = !today.isEmpty
        let out = HistoryStats.outages(today.map { ($0.time, $0.reading.gridOn) }, until: now)
        let pv = HistoryStats.energyWh(today.map { ($0.time, $0.reading.pvW.map(Double.init)) })
        let load = HistoryStats.energyWh(today.map { ($0.time, $0.reading.loadW.map(Double.init)) })
        let first = outage
            ? ("Навантаження", InverterData.formatPower(snap?.loadW))
            : ("Вистачить АКБ", InverterData.formatHours(station?.runtimeHours(for: snap)))
        let items = [
            first,
            ("Без світла сьогодні", !known ? "—" : out.count == 0 ? "0 год" : InverterData.formatHours(out.total / 3600)),
            ("Сонце за день", known ? kwh(pv) : "—"),
            ("Спожито за день", known ? kwh(load) : "—"),
        ]
        return LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 12) {
            ForEach(items.indices, id: \.self) { i in
                let item = items[i]
                VStack(alignment: .leading, spacing: 4) {
                    Text(item.1)
                        .font(.title3.bold().monospacedDigit())
                        .foregroundStyle(outage ? .white : Palette.text)
                        .lineLimit(1).minimumScaleFactor(0.6)
                    Text(item.0).font(.caption).foregroundStyle(outage ? Palette.nightMuted : Palette.muted)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(outage ? Palette.nightCard : .white))
                .accessibilityElement(children: .combine)
            }
        }
    }

    private func kwh(_ wh: Double) -> String { String(format: "%.1f кВт·год", wh / 1000) }

    // MARK: buttons

    private var buttons: some View {
        VStack(spacing: 10) {
            navButton("Графіки та відключення", "chart.xyaxis.line", .charts(stationId))
            navButton("Налаштування інвертора", "slider.horizontal.3", .inverterSettings(stationId))
            navButton("Акаунт і батарея", "person.crop.circle", .stationSettings(stationId))
        }
    }

    private func navButton(_ title: String, _ symbol: String, _ route: Route) -> some View {
        NavigationLink(value: route) {
            HStack {
                Image(systemName: symbol).frame(width: 24)
                Text(title)
                Spacer()
                Image(systemName: "chevron.right").font(.footnote)
            }
            .foregroundStyle(outage ? .white : Palette.text)
            .padding(14)
            .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(outage ? Palette.nightCard : .white))
        }
        .buttonStyle(.plain)
    }

    private var statusLine: String {
        guard let s = snap else { return "Немає даних" }
        if let e = s.error { return "⚠ \(e)" }
        var t = "Оновлено \(s.fetchedAt?.formatted(date: .omitted, time: .shortened) ?? "—")"
        if !s.online { t += " · інвертор офлайн" }
        return t + ". На iPhone дані оновлюються, коли застосунок відкритий, і у фоні приблизно раз на 15–60 хв."
    }

    // MARK: loading

    private func refresh() async {
        guard store.station(stationId)?.id == stationId else { return }
        refreshing = true
        snap = await Repository.refresh(stationId)
        station = store.station(stationId)
        refreshing = false
        WidgetCenter.shared.reloadAllTimelines()
        if let pts = try? await Repository.history(stationId, day: Date()) { today = pts }
    }
}
