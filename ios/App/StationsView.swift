import SwiftUI
import WidgetKit

/// Start screen: every station with its charge, load, sun and runtime.
struct StationsView: View {
    private let store = Store.shared
    @State private var stations: [Station] = []
    @State private var snaps: [String: Snapshot] = [:]
    @State private var refreshing = false
    @State private var path: [Route] = []

    var body: some View {
        NavigationStack(path: $path) {
            List {
                if !outages.isEmpty {
                    Section {
                        Label(outageText, systemImage: "bolt.slash.fill")
                            .font(.headline)
                            .foregroundStyle(.white)
                            .listRowBackground(Palette.red)
                    }
                }
                if stations.isEmpty {
                    Section {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("Додайте свій акаунт Sunline").font(.title3.bold())
                            Text("FanSun показує дані вашого інвертора з хмари Sunline: чи є світло, заряд батареї, навантаження та скільки ще вистачить заряду.")
                                .foregroundStyle(Palette.muted)
                            NavigationLink("Увійти в акаунт", value: Route.newStation)
                                .buttonStyle(.borderedProminent)
                            NavigationLink("Створити акаунт Sunline", value: Route.register)
                        }
                        .padding(.vertical, 8)
                    }
                } else {
                    Section {
                        ForEach(stations) { s in
                            NavigationLink(value: Route.station(s.id)) { card(s) }
                        }
                    } footer: {
                        Text("Потягніть униз, щоб оновити. Віджет FanSun можна додати на головний екран і екран блокування.")
                    }
                }
            }
            .navigationTitle("Мої станції")
            .refreshable { await refresh() }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    NavigationLink(value: Route.appSettings) { Image(systemName: "gearshape") }
                        .accessibilityLabel("Налаштування застосунку")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        NavigationLink("Увійти в акаунт Sunline", value: Route.newStation)
                        NavigationLink("Створити акаунт Sunline", value: Route.register)
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel("Додати станцію")
                }
            }
            .navigationDestination(for: Route.self) { route in
                switch route {
                case .station(let id): StationView(stationId: id, path: $path)
                case .charts(let id): ChartsView(stationId: id)
                case .stationSettings(let id): StationSettingsView(stationId: id, path: $path)
                case .newStation: StationSettingsView(stationId: nil, path: $path)
                case .register: RegisterView(path: $path)
                case .inverterSettings(let id): InverterSettingsView(stationId: id)
                case .appSettings: AppSettingsView()
                }
            }
        }
        .onAppear(perform: load)
        .task { await refresh() }
        .onChange(of: path) { _, p in if p.isEmpty { load() } }
    }

    private var outages: [Station] { stations.filter { snaps[$0.id]?.gridOn == false } }

    private var outageText: String {
        let names = outages.map(\.label).joined(separator: ", ")
        return stations.count == 1 ? "Світла немає" : "Світла немає: \(names)"
    }

    private func card(_ s: Station) -> some View {
        let snap = snaps[s.id]
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: snap?.gridOn == false ? "bolt.slash.fill" : "bolt.fill")
                    .foregroundStyle(snap?.gridOn == true ? Palette.grid : snap?.gridOn == false ? Palette.red : .gray)
                Text(s.label).font(.headline)
                Spacer()
                Text(snap?.batteryPercent.map { "\($0)%" } ?? "—")
                    .font(.title2.bold().monospacedDigit())
                    .foregroundStyle(Palette.battery(snap?.batteryPercent))
            }
            HStack(spacing: 14) {
                Label(InverterData.formatPower(snap?.loadW), systemImage: "house.fill")
                Label(InverterData.formatPower(snap?.pvW), systemImage: "sun.max.fill")
                Label(InverterData.formatHours(s.runtimeHours(for: snap)), systemImage: "hourglass")
            }
            .font(.subheadline)
            .foregroundStyle(Palette.muted)
            if let e = snap?.error {
                Text("⚠ \(e)").font(.footnote).foregroundStyle(Palette.red)
            } else if !s.isConfigured {
                Text("Акаунт не налаштовано").font(.footnote).foregroundStyle(Palette.red)
            } else if snap?.online == false {
                Text("Інвертор офлайн").font(.footnote).foregroundStyle(Palette.red)
            }
        }
        .padding(.vertical, 4)
    }

    private func load() {
        stations = store.stations
        var m: [String: Snapshot] = [:]
        for s in stations { m[s.id] = store.snapshot(s.id) }
        snaps = m
    }

    private func refresh() async {
        refreshing = true
        await Repository.refreshAll()
        refreshing = false
        load()
        WidgetCenter.shared.reloadAllTimelines()
    }
}

enum Route: Hashable {
    case station(String)
    case charts(String)
    case stationSettings(String)
    case newStation
    case register
    case inverterSettings(String)
    case appSettings
}

/// Settings of the app itself (not of a station).
struct AppSettingsView: View {
    @State private var gridNotify = Store.shared.gridNotify

    var body: some View {
        Form {
            Section {
                Toggle("Світло зникло / з'явилося", isOn: $gridNotify)
                    .onChange(of: gridNotify) { _, on in
                        Store.shared.gridNotify = on
                        if on { Task { _ = await GridNotifier.requestPermission() } }
                    }
            } header: {
                Text("Сповіщення")
            } footer: {
                Text("На iPhone сповіщення приходять, коли система оновлює віджет або застосунок у фоні, зазвичай раз на 15–60 хв.")
            }
            Section("Віджети") {
                Text("Затисніть головний екран → «+» → FanSun. Щоб вибрати станцію, затисніть віджет → «Редагувати віджет». Для екрана блокування: затисніть екран блокування → «Налаштувати».")
                    .font(.footnote)
            }
            Section {
                Link("Політика конфіденційності", destination: URL(string: "https://antonzinkovskiy.github.io/FanSun/privacy/")!)
                Link("Вихідний код на GitHub", destination: URL(string: "https://github.com/antonzinkovskiy/FanSun")!)
            } footer: {
                Text("FanSun — неофіційний застосунок. Він не пов'язаний із Sunline Technology і працює з їхньою хмарою так само, як оригінальний застосунок.")
            }
        }
        .navigationTitle("Налаштування")
        .onAppear { gridNotify = Store.shared.gridNotify }
    }
}
