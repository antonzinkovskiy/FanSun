import SwiftUI
import WidgetKit

/// Account, inverter and battery of one station; or a new station.
struct StationSettingsView: View {
    /// nil = add a new station.
    let stationId: String?
    @Binding var path: [Route]

    private let store = Store.shared
    @State private var id = ""
    @State private var label = ""
    @State private var account = ""
    @State private var password = ""
    @State private var hasPassword = false
    @State private var server = SunlineAPI.server1
    @State private var capacity = ""
    @State private var minSoc = ""
    @State private var devices: [SunlineAPI.Device] = []
    @State private var deviceId = ""
    @State private var bindId = ""
    @State private var status = ""
    @State private var busy = false
    @State private var confirmRemove = false
    @State private var confirmDelete = false
    @State private var deleteText = ""

    private var isNew: Bool { stationId == nil }

    var body: some View {
        Form {
            Section {
                TextField("Назва, напр. «Дім»", text: $label)
            } header: {
                Text("Станція")
            }

            Section {
                TextField("Логін / email / телефон", text: $account)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                SecureField(hasPassword ? "•••••• (збережено)" : "Пароль", text: $password)
                    .textContentType(.password)
                Picker("Сервер", selection: $server) {
                    Text("Сервер 1").tag(SunlineAPI.server1)
                    Text("Сервер 2").tag(SunlineAPI.server2)
                }
                .pickerStyle(.segmented)
            } header: {
                Text("Акаунт Sunline")
            } footer: {
                Text("Той самий логін, що й в оригінальному застосунку Sunline. Сервер 1 — стандартний; якщо вхід не вдається, спробуйте Сервер 2. Пароль зберігається лише у вигляді хешу.")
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
                Button {
                    save()
                } label: {
                    HStack {
                        Text(isNew ? "Увійти та додати" : "Зберегти та перевірити")
                        if busy { Spacer(); ProgressView() }
                    }
                }
                .disabled(busy)
                if isNew {
                    NavigationLink("Немає акаунта? Створити", value: Route.register)
                }
            }

            if !status.isEmpty {
                Section("Результат") {
                    Text(status)
                        .font(.system(.footnote, design: .monospaced))
                        .textSelection(.enabled)
                }
            }

            if !isNew {
                Section {
                    TextField("ID Wi-Fi модуля, напр. 74E9D818C1A4", text: $bindId)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                    Button("Прив'язати інвертор") { bind() }
                        .disabled(busy || bindId.trimmingCharacters(in: .whitespaces).isEmpty)
                } header: {
                    Text("Прив'язати інвертор за ID")
                } footer: {
                    Text("ID надрукований на Wi-Fi модулі. Підключити сам модуль до домашньої мережі Wi-Fi можна лише в оригінальному застосунку Sunline.")
                }

                Section {
                    Button("Прибрати станцію з FanSun", role: .destructive) { confirmRemove = true }
                    Button("Видалити акаунт Sunline", role: .destructive) { confirmDelete = true }
                        .disabled(busy)
                } footer: {
                    Text("«Прибрати» лише видаляє станцію з цього телефона. «Видалити акаунт» видаляє ваш акаунт у хмарі Sunline; після цього увійти в нього вже не вийде ні тут, ні в застосунку Sunline.")
                }
            }
        }
        .navigationTitle(isNew ? "Нова станція" : "Акаунт і батарея")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear(perform: load)
        .confirmationDialog("Прибрати станцію «\(label)» з FanSun?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Прибрати", role: .destructive) { remove() }
        } message: {
            Text("Акаунт Sunline і дані інвертора залишаться в хмарі.")
        }
        .alert("Видалити акаунт Sunline?", isPresented: $confirmDelete) {
            TextField("Введіть ВИДАЛИТИ", text: $deleteText)
            Button("Видалити назавжди", role: .destructive) {
                if deleteText.trimmingCharacters(in: .whitespaces).uppercased() == "ВИДАЛИТИ" { deleteAccount() }
                deleteText = ""
            }
            Button("Скасувати", role: .cancel) { deleteText = "" }
        } message: {
            Text("Акаунт «\(account)» буде видалено з хмари Sunline разом із прив'язкою інвертора. Цю дію не можна скасувати. Щоб підтвердити, введіть слово ВИДАЛИТИ.")
        }
    }

    private func load() {
        guard id.isEmpty else { return }
        if let sid = stationId, let s = store.station(sid), s.id == sid {
            id = s.id
            label = s.label
            account = s.account
            hasPassword = !s.passwordMd5.isEmpty
            server = s.server
            capacity = String(s.capacityKwh)
            minSoc = String(s.minSocPercent)
            deviceId = s.deviceId
            if let snap = store.snapshot(s.id) { status = snap.error.map { "Помилка: \($0)" } ?? snap.debug }
        } else {
            id = Station.newId()
            label = store.stations.isEmpty ? "Дім" : "Станція \(store.stations.count + 1)"
            capacity = "5.12"
            minSoc = "10"
        }
    }

    private func save() {
        let newAccount = account.trimmingCharacters(in: .whitespaces)
        guard !newAccount.isEmpty else { status = "Введіть логін"; return }
        let old = store.station(id).flatMap { $0.id == id ? $0 : nil }
        guard !password.isEmpty || !(old?.passwordMd5 ?? "").isEmpty else { status = "Введіть пароль"; return }

        var s = old ?? Station(id: id, label: label)
        let credentialsChanged = newAccount != s.account || !password.isEmpty || server != s.server
        s.label = label.trimmingCharacters(in: .whitespaces).isEmpty ? "Станція" : label.trimmingCharacters(in: .whitespaces)
        s.account = newAccount
        if !password.isEmpty { s.passwordMd5 = SunlineAPI.md5(password) }
        s.server = server
        if let c = Double(capacity.replacingOccurrences(of: ",", with: ".")), c > 0 { s.capacityKwh = c }
        if let m = Int(minSoc) { s.minSocPercent = min(max(m, 0), 100) }
        if credentialsChanged {
            s.token = ""
            s.nickName = ""
            if old != nil && newAccount != old?.account { s.deviceId = "" }
        }
        if !deviceId.isEmpty && !credentialsChanged { s.deviceId = deviceId }
        store.save(s)
        password = ""
        hasPassword = true

        busy = true
        status = "Підключення…"
        let sid = s.id
        let wasNew = isNew
        Task {
            let (snap, list) = await Repository.refreshWithDevices(sid)
            busy = false
            if !list.isEmpty {
                devices = list
                deviceId = store.station(sid)?.deviceId ?? ""
            }
            WidgetCenter.shared.reloadAllTimelines()
            if let e = snap.error {
                status = "Помилка: \(e)"
            } else {
                status = "✓ Готово\n\n\(snap.debug)"
                if wasNew { path = [.station(sid)] }
            }
        }
    }

    private func bind() {
        let devId = bindId.trimmingCharacters(in: .whitespaces).uppercased()
        busy = true
        status = "Прив'язування \(devId)…"
        let sid = id
        Task {
            do {
                try await Repository.withLogin(sid) { api, login, _ in try await api.bindDevice(login, deviceId: devId) }
                store.update(sid) { $0.deviceId = devId }
                let (_, list) = await Repository.refreshWithDevices(sid)
                devices = list
                deviceId = store.station(sid)?.deviceId ?? devId
                bindId = ""
                status = "✓ Інвертор \(devId) прив'язано"
            } catch {
                status = "Не вдалося прив'язати: \(error.localizedDescription)"
            }
            busy = false
            WidgetCenter.shared.reloadAllTimelines()
        }
    }

    private func remove() {
        store.remove(id)
        WidgetCenter.shared.reloadAllTimelines()
        path = []
    }

    private func deleteAccount() {
        busy = true
        status = "Видалення акаунта…"
        let sid = id
        Task {
            do {
                try await Repository.withLogin(sid) { api, login, _ in try await api.unregister(login) }
                busy = false
                remove()
            } catch {
                busy = false
                status = "Не вдалося видалити акаунт: \(error.localizedDescription)"
            }
        }
    }
}

/// Sign-up for a new Sunline account, as in the original app.
struct RegisterView: View {
    @Binding var path: [Route]
    private let store = Store.shared

    @State private var username = ""
    @State private var email = ""
    @State private var password = ""
    @State private var again = ""
    @State private var server = SunlineAPI.server1
    @State private var status = ""
    @State private var busy = false

    var body: some View {
        Form {
            Section {
                TextField("Логін (не email)", text: $username)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                TextField("Email", text: $email)
                    .textContentType(.emailAddress)
                    .keyboardType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                SecureField("Пароль (від 6 символів)", text: $password)
                    .textContentType(.newPassword)
                SecureField("Повторіть пароль", text: $again)
                    .textContentType(.newPassword)
                Picker("Сервер", selection: $server) {
                    Text("Сервер 1").tag(SunlineAPI.server1)
                    Text("Сервер 2").tag(SunlineAPI.server2)
                }
                .pickerStyle(.segmented)
            } footer: {
                Text("Акаунт створюється в хмарі Sunline, тож у нього можна буде увійти й в оригінальному застосунку Sunline.")
            }
            Section {
                Button {
                    register()
                } label: {
                    HStack {
                        Text("Створити акаунт")
                        if busy { Spacer(); ProgressView() }
                    }
                }
                .disabled(busy)
            }
            if !status.isEmpty {
                Section { Text(status) }
            }
        }
        .navigationTitle("Новий акаунт Sunline")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func register() {
        let u = username.trimmingCharacters(in: .whitespaces)
        let e = email.trimmingCharacters(in: .whitespaces)
        if let err = SunlineAPI.validateRegistration(username: u, email: e, password: password, repeat: again) {
            status = err
            return
        }
        busy = true
        status = "Реєстрація…"
        let md5 = SunlineAPI.md5(password)
        let srv = server
        Task {
            do {
                let api = SunlineAPI(baseURL: srv)
                try await api.register(username: u, passwordMd5: md5, email: e)
                let s = Station(id: Station.newId(),
                                label: store.stations.isEmpty ? "Дім" : "Станція \(store.stations.count + 1)",
                                server: srv, account: u, passwordMd5: md5)
                store.save(s)
                password = ""
                again = ""
                busy = false
                status = "✓ Акаунт створено"
                // Next: bind the inverter by its Wi-Fi module ID.
                path = [.stationSettings(s.id)]
            } catch {
                busy = false
                status = "Не вдалося зареєструватися: \(error.localizedDescription)"
            }
        }
    }
}
