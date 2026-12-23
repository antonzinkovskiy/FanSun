import AppIntents
import SwiftUI
import WidgetKit

// MARK: - Station choice

struct StationEntity: AppEntity {
    let id: String
    let label: String

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Станція"
    static var defaultQuery = StationQuery()
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(label)") }
}

struct StationQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [StationEntity] {
        Store.shared.stations.filter { identifiers.contains($0.id) }.map { StationEntity(id: $0.id, label: $0.label) }
    }

    func suggestedEntities() async throws -> [StationEntity] {
        Store.shared.stations.map { StationEntity(id: $0.id, label: $0.label) }
    }

    func defaultResult() async -> StationEntity? {
        Store.shared.stations.first.map { StationEntity(id: $0.id, label: $0.label) }
    }
}

struct SelectStationIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "Станція"
    static var description = IntentDescription("Яку станцію показувати у віджеті")

    @Parameter(title: "Станція")
    var station: StationEntity?
}

// MARK: - Timeline

struct SunlineEntry: TimelineEntry {
    let date: Date
    let stationId: String?
    let label: String?
    let snapshot: Snapshot?
    let runtimeHours: Double?
    let configured: Bool
    /// Show the station's name (when there are several).
    let showLabel: Bool

    static func current(_ stationId: String?, store: Store = .shared) -> SunlineEntry {
        let st = store.station(stationId)
        let s = st.flatMap { store.snapshot($0.id) }
        return SunlineEntry(date: Date(), stationId: st?.id, label: st?.label, snapshot: s,
                            runtimeHours: st?.runtimeHours(for: s), configured: st?.isConfigured ?? false,
                            showLabel: store.stations.count > 1)
    }

    static let sample = SunlineEntry(date: Date(), stationId: nil, label: "Дім", snapshot: .sample, runtimeHours: 5.2,
                                     configured: true, showLabel: false)
}

struct Provider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> SunlineEntry { .sample }

    func snapshot(for configuration: SelectStationIntent, in context: Context) async -> SunlineEntry {
        context.isPreview ? .sample : .current(configuration.station?.id)
    }

    func timeline(for configuration: SelectStationIntent, in context: Context) async -> Timeline<SunlineEntry> {
        let store = Store.shared
        if let st = store.station(configuration.station?.id), st.isConfigured {
            // Skip the network if the refresh button fetched a moment ago.
            let recent = store.snapshot(st.id)?.fetchedAt.map { Date().timeIntervalSince($0) < 60 } ?? false
            if !recent { await Repository.refresh(st.id, store: store) }
        }
        let next = Date().addingTimeInterval(15 * 60)
        return Timeline(entries: [.current(configuration.station?.id, store: store)], policy: .after(next))
    }
}

/// Tap on ↻ in the widget: fetch now. WidgetKit reloads the widget afterwards.
struct RefreshIntent: AppIntent {
    static var title: LocalizedStringResource = "Оновити FanSun"

    @Parameter(title: "Станція")
    var stationId: String?

    init() {}
    init(stationId: String?) { self.stationId = stationId }

    func perform() async throws -> some IntentResult {
        if let id = stationId { await Repository.refresh(id) } else { await Repository.refreshAll() }
        return .result()
    }
}

// MARK: - Widget

struct SunlineWidget: Widget {
    let kind = "SunlineWidget"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: SelectStationIntent.self, provider: Provider()) { entry in
            SunlineWidgetView(entry: entry)
                .containerBackground(for: .widget) { Theme.background }
        }
        .configurationDisplayName("FanSun")
        .description("Світло, заряд АКБ, навантаження і запас годин")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular, .accessoryCircular])
        .contentMarginsDisabled()
    }
}

@main
struct SunlineWidgetBundle: WidgetBundle {
    var body: some Widget {
        SunlineWidget()
    }
}

// MARK: - Views

enum Theme {
    static let background = Color(red: 0.12, green: 0.14, blue: 0.19)
    static let tile = Color.white.opacity(0.08)
    static let caption = Color.white.opacity(0.7)
    static let green = Color(red: 0.49, green: 0.89, blue: 0.55)
    static let yellow = Color(red: 1.0, green: 0.78, blue: 0.34)
    static let red = Color(red: 1.0, green: 0.42, blue: 0.42)
    static let bolt = Color(red: 1.0, green: 0.84, blue: 0.31)

    static func battery(_ p: Int?) -> Color {
        guard let p else { return .white }
        if p <= 20 { return red }
        if p <= 40 { return yellow }
        return green
    }
}

struct SunlineWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let entry: SunlineEntry

    private var s: Snapshot? { entry.snapshot }

    var body: some View {
        switch family {
        case .systemMedium: medium
        case .accessoryRectangular: lockRectangular
        case .accessoryCircular: lockCircular
        default: small
        }
    }

    // 2×2: four tiles
    private var small: some View {
        VStack(spacing: 4) {
            HStack(spacing: 4) {
                GridTile(gridOn: s?.gridOn, voltage: nil)
                ValueTile(value: s?.batteryPercent.map { "\($0)%" } ?? "—", caption: "АКБ",
                          color: Theme.battery(s?.batteryPercent), size: 28)
            }
            HStack(spacing: 4) {
                ValueTile(value: s?.loadW.map { "\($0) W" } ?? "—", caption: "навантаження", size: 20)
                ValueTile(value: InverterData.formatHours(entry.runtimeHours), caption: "вистачить на", size: 16)
            }
            Footer(entry: entry)
        }
        .padding(8)
    }

    // 4×2: big battery tile + grid, sun, load, runtime
    private var medium: some View {
        VStack(spacing: 4) {
            HStack(spacing: 4) {
                BatteryTile(percent: s?.batteryPercent, voltage: s?.batteryVoltage)
                    .frame(maxWidth: .infinity)
                VStack(spacing: 4) {
                    HStack(spacing: 4) {
                        GridTile(gridOn: s?.gridOn, voltage: s?.gridVoltage)
                        ValueTile(value: InverterData.formatPower(s?.pvW), caption: "☀ сонце", size: 20)
                    }
                    HStack(spacing: 4) {
                        ValueTile(value: s?.loadW.map { "\($0) W" } ?? "—", caption: "навантаження", size: 20)
                        ValueTile(value: InverterData.formatHours(entry.runtimeHours), caption: "вистачить на", size: 16)
                    }
                }
                .frame(maxWidth: .infinity)
                .layoutPriority(1)
            }
            Footer(entry: entry)
        }
        .padding(8)
    }

    // Lock screen: one line, like the Android 4×1
    private var lockRectangular: some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 4) {
                Image(systemName: gridSymbol(s?.gridOn))
                Text(s?.batteryPercent.map { "\($0)%" } ?? "—").font(.headline)
                Text(s?.loadW.map { "· \($0) W" } ?? "")
            }
            Text("вистачить на \(InverterData.formatHours(entry.runtimeHours))")
                .font(.caption)
        }
        .minimumScaleFactor(0.6)
        .lineLimit(1)
    }

    private var lockCircular: some View {
        Gauge(value: Double(s?.batteryPercent ?? 0), in: 0...100) {
            Image(systemName: gridSymbol(s?.gridOn))
        } currentValueLabel: {
            Text(s?.batteryPercent.map { "\($0)" } ?? "—")
        }
        .gaugeStyle(.accessoryCircular)
    }
}

func gridSymbol(_ on: Bool?) -> String {
    switch on {
    case true?: return "bolt.fill"
    case false?: return "bolt.slash.fill"
    default: return "bolt"
    }
}

struct Tile<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        VStack(spacing: 2) { content }
            .padding(4)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Theme.tile))
    }
}

struct Caption: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.system(size: 12))
            .foregroundStyle(Theme.caption)
            .lineLimit(1)
            .minimumScaleFactor(0.55)
    }
}

struct ValueTile: View {
    let value: String
    let caption: String
    var color: Color = .white
    var size: CGFloat = 20

    var body: some View {
        Tile {
            Spacer(minLength: 0)
            Text(value)
                .font(.system(size: size, weight: .bold, design: .rounded))
                .foregroundStyle(color)
                .lineLimit(1)
                .minimumScaleFactor(0.4)
            Spacer(minLength: 0)
            Caption(text: caption)
        }
    }
}

struct GridTile: View {
    let gridOn: Bool?
    let voltage: Double?

    var body: some View {
        Tile {
            Spacer(minLength: 0)
            Image(systemName: gridSymbol(gridOn))
                .resizable()
                .scaledToFit()
                .frame(maxHeight: 30)
                .foregroundStyle(gridOn == true ? Theme.bolt : (gridOn == false ? Theme.red : Theme.caption))
            Spacer(minLength: 0)
            Caption(text: label)
        }
    }

    private var label: String {
        let base: String
        switch gridOn {
        case true?: base = "є світло"
        case false?: base = "нема"
        default: base = "?"
        }
        guard let voltage, gridOn == true else { return base }
        return "\(base) · \(Int(voltage.rounded())) V"
    }
}

struct BatteryTile: View {
    let percent: Int?
    let voltage: Double?

    var body: some View {
        Tile {
            Spacer(minLength: 0)
            Text(percent.map { "\($0)%" } ?? "—")
                .font(.system(size: 44, weight: .bold, design: .rounded))
                .foregroundStyle(Theme.battery(percent))
                .lineLimit(1)
                .minimumScaleFactor(0.4)
            ProgressView(value: Double(percent ?? 0), total: 100)
                .tint(Theme.battery(percent))
                .padding(.horizontal, 6)
            Spacer(minLength: 0)
            Caption(text: voltage.map { String(format: "АКБ · %.1f V", $0) } ?? "АКБ")
        }
    }
}

struct Footer: View {
    let entry: SunlineEntry

    var body: some View {
        HStack(spacing: 4) {
            Text(text)
                .font(.system(size: 11))
                .foregroundStyle(Color.white.opacity(0.55))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Spacer(minLength: 0)
            if entry.configured {
                Button(intent: RefreshIntent(stationId: entry.stationId)) {
                    Image(systemName: "arrow.clockwise")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(Color.white.opacity(0.7))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 4)
    }

    private var text: String {
        guard entry.configured else { return "відкрийте застосунок" }
        guard let s = entry.snapshot else { return "немає даних" }
        let prefix = entry.showLabel ? "\(entry.label ?? "") · " : ""
        if let e = s.error { return prefix + "⚠ \(e)" }
        let time = s.fetchedAt.map { $0.formatted(date: .omitted, time: .shortened) } ?? "—"
        return prefix + (s.online ? "оновлено \(time)" : "інвертор офлайн · \(time)")
    }
}

#Preview(as: .systemSmall) {
    SunlineWidget()
} timeline: {
    SunlineEntry.sample
}

#Preview(as: .systemMedium) {
    SunlineWidget()
} timeline: {
    SunlineEntry.sample
}
