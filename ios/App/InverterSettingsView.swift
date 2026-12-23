import SwiftUI

/// The inverter's own parameters, read and written like "Param Setting" in the
/// original Sunline app: a command goes through the cloud (wx/device/control),
/// the inverter answers on MQTT.
struct InverterSettingsView: View {
    let stationId: String
    @StateObject private var vm = InverterSettingsModel()
    @State private var editing: InverterSettings.Setting?
    @State private var pending: (InverterSettings.Setting, Int)?
    @State private var confirmText = ""
    @State private var showConfirm = false

    var body: some View {
        List {
            Section {
                Label("Ці параметри змінюють роботу самого інвертора. Неправильні значення можуть вимкнути живлення будинку або пошкодити батарею. Змінюйте лише те, у чому впевнені.",
                      systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote)
                    .foregroundStyle(Palette.hex(0x92400E))
                    .listRowBackground(Palette.pvBg)
            }
            Section {
                HStack {
                    if vm.busy { ProgressView().padding(.trailing, 4) }
                    Text(vm.status).foregroundStyle(vm.statusIsError ? Palette.red : .primary)
                }
                if let m = vm.model {
                    LabeledContent("Батарея", value: m.batteryLabel)
                    LabeledContent("Номінальна напруга виходу", value: "\(m.nominalOutputV) V")
                }
                if let d = vm.deviceId { LabeledContent("Пристрій", value: d) }
            }
            if vm.showLog {
                Section("Діагностика") {
                    Text(vm.log.joined(separator: "\n"))
                        .font(.system(.caption2, design: .monospaced))
                        .textSelection(.enabled)
                    Text("Якщо інвертор не відповідає: перевірте, що він онлайн в оригінальному застосунку, закрийте в ньому екран параметрів і натисніть «Оновити».")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            ForEach(InverterSettings.Group.allCases) { g in
                Section(g.rawValue) {
                    ForEach(vm.settings.filter { $0.group == g }) { s in
                        row(s)
                    }
                }
            }
        }
        .navigationTitle("Налаштування інвертора")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Button { vm.reload() } label: { Image(systemName: "arrow.clockwise") }
                .accessibilityLabel("Оновити")
                .disabled(vm.busy)
        }
        .onAppear { vm.start(stationId) }
        .onDisappear { vm.stop() }
        .sheet(item: Binding(get: { editing.map(EditItem.init) }, set: { editing = $0?.setting })) { item in
            EditSheet(setting: item.setting, current: vm.values?[item.setting.reg]) { value in
                editing = nil
                ask(item.setting, value)
            }
        }
        .alert("Змінити параметр?", isPresented: $showConfirm, presenting: pending.map(PendingItem.init)) { p in
            Button(p.isAction ? "Виконати" : "Записати", role: p.warning != nil || p.isAction ? .destructive : nil) {
                vm.write(p.setting, p.value)
            }
            Button("Скасувати", role: .cancel) {}
        } message: { p in
            Text(p.message)
        }
    }

    private func row(_ s: InverterSettings.Setting) -> some View {
        Button {
            guard vm.values != nil, !vm.busy else { return }
            switch s.kind {
            case .action(let value, _): ask(s, value)
            case .unsupported: break
            default: editing = s
            }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(s.title).foregroundStyle(.primary)
                    if let hint = s.hint { Text(hint).font(.caption).foregroundStyle(.secondary) }
                    if case .unsupported = s.kind {
                        Text("недоступно для цієї батареї").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                if case .action = s.kind {
                    Image(systemName: "chevron.right").font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text(s.valueLabel(vm.values?[s.reg])).foregroundStyle(.secondary).multilineTextAlignment(.trailing)
                }
            }
        }
        .disabled(vm.values == nil)
    }

    private func ask(_ s: InverterSettings.Setting, _ value: Int) {
        pending = (s, value)
        showConfirm = true
    }

    struct EditItem: Identifiable {
        let setting: InverterSettings.Setting
        var id: Int { setting.reg }
    }

    struct PendingItem {
        let setting: InverterSettings.Setting
        let value: Int
        let warning: String?
        let isAction: Bool
        init(_ p: (InverterSettings.Setting, Int)) {
            setting = p.0
            value = p.1
            warning = InverterSettings.warning(p.0, value: p.1)
            if case .action = p.0.kind { isAction = true } else { isAction = false }
        }
        var message: String {
            var t: String
            if case .action(_, let confirm) = setting.kind {
                t = "«\(setting.title)»\n\n\(confirm)"
            } else {
                t = "«\(setting.title)»: \(setting.valueLabel(value))"
            }
            if let warning { t += "\n\n⚠ \(warning)" }
            return t
        }
    }
}

/// Picks a new value: a list of options or a number wheel.
private struct EditSheet: View {
    let setting: InverterSettings.Setting
    let current: Int?
    let onPick: (Int) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var value = 0

    var body: some View {
        NavigationStack {
            Group {
                switch setting.kind {
                case .choice(let options):
                    List(options, id: \.value) { o in
                        Button {
                            onPick(o.value)
                        } label: {
                            HStack {
                                Text(o.label).foregroundStyle(.primary)
                                Spacer()
                                if o.value == current { Image(systemName: "checkmark") }
                            }
                        }
                    }
                case .range(let lo, let hi, let step, let scale, let unit):
                    VStack {
                        Picker(setting.title, selection: $value) {
                            ForEach(Array(stride(from: lo, through: hi, by: step)), id: \.self) { v in
                                Text(InverterSettings.rangeLabel(v, scale: scale, unit: unit)).tag(v)
                            }
                        }
                        .pickerStyle(.wheel)
                        Button("Записати") { onPick(value) }
                            .buttonStyle(.borderedProminent)
                            .disabled(value == current)
                        Spacer()
                    }
                    .padding()
                    .onAppear {
                        let c = current ?? lo
                        value = min(max(lo + (c - lo) / step * step, lo), hi)
                    }
                default:
                    EmptyView()
                }
            }
            .navigationTitle(setting.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Скасувати") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// Connection and protocol logic of the inverter settings screen.
@MainActor
final class InverterSettingsModel: ObservableObject {
    @Published var status = "Підключення…"
    @Published var statusIsError = false
    @Published var busy = true
    @Published var model: InverterSettings.Model?
    @Published var settings: [InverterSettings.Setting] = InverterSettings.all(.init())
    @Published var values: [Int: Int]?
    @Published var deviceId: String?
    @Published var log: [String] = []
    @Published var showLog = false

    private var stationId = ""
    private var mqtt: MqttClient?
    private var attempts = 0
    private var readTimeout: Task<Void, Never>?
    private var writeTimeout: Task<Void, Never>?
    private var pendingWrite: InverterSettings.Setting?
    private var started = false

    func start(_ id: String) {
        guard !started else { return }
        started = true
        stationId = id
        connect()
    }

    func stop() {
        started = false
        readTimeout?.cancel()
        writeTimeout?.cancel()
        mqtt?.close()
        mqtt = nil
    }

    func reload() {
        attempts = 0
        if mqtt == nil { connect() } else { requestValues() }
    }

    private func addLog(_ s: String) {
        let t = Date().formatted(date: .omitted, time: .standard)
        log.append("\(t) \(s)")
        if log.count > 30 { log.removeFirst(log.count - 30) }
    }

    private func setStatus(_ s: String, error: Bool = false) {
        status = s
        statusIsError = error
        if error { showLog = true }
    }

    private func connect() {
        busy = true
        setStatus("Підключення до хмари…")
        let id = stationId
        Task {
            do {
                let (snap, devices) = await Repository.refreshWithDevices(id)
                if let e = snap.error { throw SunlineAPI.APIError(errno: -1, message: e) }
                guard let s = Store.shared.station(id), let dev = devices.first(where: { $0.id == s.deviceId }) ?? devices.first else {
                    throw SunlineAPI.APIError(errno: -1, message: "Немає прив'язаних інверторів")
                }
                deviceId = dev.id
                addLog("пристрій \(dev.id), \(dev.online ? "онлайн" : "офлайн")")
                if let raw = dev.lastData, let regs = try? InverterData.parseRegisters(raw) {
                    setModel(.from(regs))
                }
                if !dev.online { setStatus("Інвертор офлайн у хмарі Sunline. Спробую все одно…", error: true) }
                openMqtt(server: s.server, devId: dev.id)
            } catch {
                busy = false
                addLog("помилка: \(error.localizedDescription)")
                setStatus("Помилка: \(error.localizedDescription)", error: true)
            }
        }
    }

    private func setModel(_ m: InverterSettings.Model) {
        guard m != model else { return }
        model = m
        settings = InverterSettings.all(m)
    }

    private func openMqtt(server: String, devId: String) {
        mqtt?.close()
        guard let url = MqttClient.brokerURL(server: server) else {
            setStatus("Некоректна адреса сервера", error: true)
            busy = false
            return
        }
        let clientId = "mqttjs_" + String(UInt32.random(in: 0...UInt32.max), radix: 16)
        // Broker login hard-coded in the original app (the broker's defaults).
        let client = MqttClient(url: url, clientId: clientId, username: "admin", password: "public")
        client.onConnected = { [weak self, weak client] in
            guard let self, let client else { return }
            client.subscribe("\(devId)/up")
            client.subscribe("\(devId)/down")
            self.addLog("MQTT підключено")
            self.attempts = 0
            Task { @MainActor in
                // Give the broker a moment to apply the subscription.
                try? await Task.sleep(nanoseconds: 800_000_000)
                self.requestValues()
            }
        }
        client.onMessage = { [weak self] topic, payload in
            guard let self else { return }
            let head = payload.prefix(3).map(String.init).joined(separator: "-")
            self.addLog("\(topic.split(separator: "/").last ?? ""): \(payload.count) б [\(head)]")
            if topic.hasSuffix("/up") || InverterSettings.isSettingsFrame(payload) { self.onFrame(payload) }
        }
        client.onClosed = { [weak self] reason in
            guard let self else { return }
            self.addLog("MQTT закрито: \(reason)")
            self.mqtt = nil
            self.busy = false
            self.readTimeout?.cancel()
            if self.started { self.setStatus("З'єднання розірвано: \(reason). Натисніть «Оновити».", error: true) }
        }
        mqtt = client
        setStatus("Підключення до інвертора…")
        client.connect()
    }

    private func requestValues() {
        guard let devId = deviceId, mqtt != nil else { connect(); return }
        attempts += 1
        busy = true
        if values == nil { setStatus("Читання налаштувань з інвертора…") }
        readTimeout?.cancel()
        readTimeout = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 12_000_000_000)
            guard !Task.isCancelled else { return }
            self?.onReadTimeout()
        }
        // Only the settings request, as the original screen does: the Wi-Fi
        // module handles one command at a time and drops one sent right after.
        let action = InverterSettings.readAction()
        let id = stationId
        Task {
            do {
                try await Repository.withLogin(id) { api, login, _ in
                    try await api.control(login, deviceId: devId, action: action)
                }
                addLog("запит \(action) надіслано")
            } catch {
                addLog("запит не надіслано: \(error.localizedDescription)")
                readTimeout?.cancel()
                busy = false
                setStatus("Помилка запиту: \(error.localizedDescription)", error: true)
            }
        }
    }

    private func onReadTimeout() {
        if attempts < 3 {
            addLog("немає відповіді, ще раз (\(attempts + 1)/3)")
            requestValues()
            return
        }
        busy = false
        setStatus("Інвертор не відповів. Перевірте, що він онлайн, і натисніть «Оновити».", error: true)
    }

    func write(_ s: InverterSettings.Setting, _ value: Int) {
        guard let devId = deviceId, mqtt != nil else { setStatus("Немає з'єднання. Натисніть «Оновити».", error: true); return }
        pendingWrite = s
        busy = true
        setStatus("Запис «\(s.title)»…")
        writeTimeout?.cancel()
        writeTimeout = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            guard !Task.isCancelled, let self, self.pendingWrite != nil else { return }
            self.pendingWrite = nil
            self.busy = false
            self.setStatus("Інвертор не підтвердив запис «\(s.title)». Натисніть «Оновити», щоб перевірити значення.", error: true)
        }
        let action = InverterSettings.writeAction(reg: s.reg, value: value)
        let id = stationId
        Task {
            do {
                try await Repository.withLogin(id) { api, login, _ in
                    try await api.control(login, deviceId: devId, action: action)
                }
                addLog("запис \(action) надіслано")
            } catch {
                writeTimeout?.cancel()
                pendingWrite = nil
                busy = false
                setStatus("Не вдалося надіслати: \(error.localizedDescription)", error: true)
            }
        }
    }

    private func onFrame(_ b: [UInt8]) {
        if InverterSettings.isDataFrame(b) {
            if let regs = InverterSettings.dataRegisters(b) { setModel(.from(regs)) }
            return
        }
        if InverterSettings.isSettingsFrame(b) {
            readTimeout?.cancel()
            values = InverterSettings.parse(b)
            showLog = false
            if pendingWrite == nil {
                busy = false
                setStatus("Значення з інвертора · \(Date().formatted(date: .omitted, time: .shortened)). Натисніть на параметр, щоб змінити.")
            }
            return
        }
        guard let ok = InverterSettings.writeResult(b), let s = pendingWrite else { return }
        writeTimeout?.cancel()
        pendingWrite = nil
        if ok {
            setStatus("✓ «\(s.title)» записано. Оновлюю значення…")
        } else {
            busy = false
            setStatus("Інвертор відхилив зміну «\(s.title)»", error: true)
        }
        Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            attempts = 0
            requestValues()
        }
    }
}
