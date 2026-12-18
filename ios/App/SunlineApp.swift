import BackgroundTasks
import SwiftUI
import WidgetKit

@main
struct SunlineApp: App {
    @Environment(\.scenePhase) private var scenePhase

    init() {
        BackgroundRefresh.register()
    }

    var body: some Scene {
        WindowGroup {
            TabView {
                StatusView()
                    .tabItem { Label("Стан", systemImage: "bolt.fill") }
                SettingsView()
                    .tabItem { Label("Налаштування", systemImage: "gearshape") }
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { BackgroundRefresh.schedule() }
        }
    }
}

/// Best-effort background refresh: iOS decides when (and whether) it runs,
/// typically every 15–60 minutes for an app that is used regularly.
enum BackgroundRefresh {
    static let id = "ua.sunline.widget.refresh"

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { task in
            schedule()
            let work = Task {
                await Repository.refresh()
                WidgetCenter.shared.reloadAllTimelines()
                task.setTaskCompleted(success: true)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule() {
        let req = BGAppRefreshTaskRequest(identifier: id)
        req.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(req)
    }
}

struct SettingsView: View {
    private let store = Store.shared

    @State private var account = ""
    @State private var password = ""
    @State private var server = SunlineAPI.server1
    @State private var capacity = ""
    @State private var minSoc = ""
    @State private var devices: [SunlineAPI.Device] = []
    @State private var deviceId = ""
    @State private var status = ""
    @State private var busy = false
    @State private var gridNotify = true

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Логін / email / телефон", text: $account)
                        .textContentType(.username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField(store.passwordMd5.isEmpty ? "Пароль" : "•••••• (збережено)", text: $password)
                        .textContentType(.password)
                    Picker("Сервер", selection: $server) {
                        Text("Сервер 1").tag(SunlineAPI.server1)
                        Text("Сервер 2").tag(SunlineAPI.server2)
                    }
                    .pickerStyle(.segmented)
                } header: {
                    Text("Акаунт Sunline")
                } footer: {
                    Text("Сервер 1 — стандартний в оригінальному застосунку. Якщо вхід не вдається, спробуйте Сервер 2.")
                }

                Section {
                    LabeledContent("Ємність, кВт·год") {
                        TextField("5.12", text: $capacity)
                            .keyboardType(.decimalPad)
                            .multilineTextAlignment(.trailing)
                    }
                    LabeledContent("Мінімальний заряд, %") {
                        TextField("10", text: $minSoc)
                            .keyboardType(.numberPad)
                            .multilineTextAlignment(.trailing)
                    }
                } header: {
                    Text("Батарея")
                } footer: {
                    Text("Ємність: напруга × А·год / 1000, напр. 48 В × 100 А·год = 4.8. Мінімальний заряд — нижче нього інвертор вимикає АКБ.")
                }

                if !devices.isEmpty {
                    Section("Інвертор") {
                        Picker("Інвертор", selection: $deviceId) {
                            ForEach(devices) { d in
                                Text("\(d.name) (\(d.id))").tag(d.id)
                            }
                        }
                    }
                }

                Section {
                    Toggle("Світло зникло / з'явилося", isOn: $gridNotify)
                        .onChange(of: gridNotify) { _, on in
                            store.gridNotify = on
                            if on { Task { _ = await GridNotifier.requestPermission() } }
                        }
                } header: {
                    Text("Сповіщення")
                } footer: {
                    Text("На iOS сповіщення приходять, коли система оновлює віджет або застосунок у фоні — зазвичай раз на 15–60 хв. Миттєві сповіщення на iPhone потребують окремого сервера.")
                }

                Section {
                    Button {
                        save()
                    } label: {
                        HStack {
                            Text("Зберегти та перевірити")
                            if busy { Spacer(); ProgressView() }
                        }
                    }
                    .disabled(busy)
                }

                if !status.isEmpty {
                    Section("Дані від інвертора") {
                        Text(status)
                            .font(.system(.footnote, design: .monospaced))
                            .textSelection(.enabled)
                    }
                }

                Section {
                    Text("Додайте віджет: затисніть головний екран → «+» → Sunline. Для екрана блокування: затисніть екран блокування → Налаштувати.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Sunline віджет")
        }
        .onAppear(perform: load)
    }

    private func load() {
        account = store.account
        server = store.server
        capacity = String(store.capacityKwh)
        minSoc = String(store.minSocPercent)
        deviceId = store.deviceId
        gridNotify = store.gridNotify
        if let s = store.snapshot { status = s.debug.isEmpty ? (s.error ?? "") : s.debug }
    }

    private func save() {
        let newAccount = account.trimmingCharacters(in: .whitespaces)
        let credentialsChanged = newAccount != store.account || !password.isEmpty || server != store.server
        store.account = newAccount
        if !password.isEmpty { store.passwordMd5 = SunlineAPI.md5(password) }
        store.server = server
        if let c = Double(capacity.replacingOccurrences(of: ",", with: ".")) { store.capacityKwh = c }
        if let m = Int(minSoc) { store.minSocPercent = min(max(m, 0), 100) }
        if credentialsChanged {
            store.token = ""
            store.nickName = ""
        }
        if !deviceId.isEmpty { store.deviceId = deviceId }
        password = ""

        busy = true
        status = "Підключення…"
        Task {
            let (snap, list) = await Repository.refreshWithDevices(store: store)
            await MainActor.run {
                busy = false
                if !list.isEmpty {
                    devices = list
                    deviceId = store.deviceId
        gridNotify = store.gridNotify
                }
                status = snap.error.map { "Помилка: \($0)\n\n\(snap.debug)" } ?? "✓ Готово\n\n\(snap.debug)"
                WidgetCenter.shared.reloadAllTimelines()
            }
        }
    }
}
