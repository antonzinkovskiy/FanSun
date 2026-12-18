import Foundation
import UserNotifications

/// Debounced grid state: `confirmed` is what the user was last told.
struct GridState: Codable, Equatable {
    var confirmed: Bool?
    var candidate: Bool?
    var count = 0
    /// When `confirmed` last changed.
    var since: Date?

    static let empty = GridState()

    /// Feeds one reading; returns the new state and whether a notification
    /// is due. The first value is taken silently; a change needs `required`
    /// agreeing readings.
    static func step(_ state: GridState, reading: Bool?, now: Date, required: Int) -> (GridState, Bool) {
        guard let reading else { return (state, false) }
        guard state.confirmed != nil else { return (GridState(confirmed: reading, since: now), false) }
        if reading == state.confirmed {
            var s = state; s.candidate = nil; s.count = 0
            return (s, false)
        }
        let count = state.candidate == reading ? state.count + 1 : 1
        if count >= required { return (GridState(confirmed: reading, since: now), true) }
        var s = state; s.candidate = reading; s.count = count
        return (s, false)
    }
}

/// Outage figures for a day of history.
enum HistoryStats {
    /// A record stands for the time until the next one, but no longer than this.
    static let maxStep: TimeInterval = 10 * 60

    struct Segment: Identifiable {
        let start: Date
        let end: Date
        let gridOn: Bool?
        var id: Date { start }
    }

    static func segments(_ points: [(Date, Bool?)], until: Date = .distantFuture) -> [Segment] {
        var result: [Segment] = []
        for (i, p) in points.enumerated() {
            let next = i + 1 < points.count ? points[i + 1].0 : min(until, p.0.addingTimeInterval(maxStep))
            let end = min(next, p.0.addingTimeInterval(maxStep))
            if let last = result.last, last.gridOn == p.1, last.end == p.0 {
                result[result.count - 1] = Segment(start: last.start, end: end, gridOn: last.gridOn)
            } else {
                result.append(Segment(start: p.0, end: end, gridOn: p.1))
            }
        }
        return result
    }

    static func outages(_ points: [(Date, Bool?)], until: Date = .distantFuture) -> (total: TimeInterval, count: Int) {
        var total: TimeInterval = 0
        var count = 0
        var prevOn: Bool?
        for s in segments(points, until: until) {
            if s.gridOn == false {
                total += s.end.timeIntervalSince(s.start)
                if prevOn != false { count += 1 }
            }
            prevOn = s.gridOn ?? prevOn
        }
        return (total, count)
    }
}

/// Local notifications when the grid goes off / comes back. On iOS they are
/// only as quick as the widget/background refreshes the system allows.
enum GridNotifier {
    static func onReading(_ snap: Snapshot, store: Store = .shared) {
        let old = store.gridState
        let now = Date()
        let (state, changed) = GridState.step(old, reading: snap.gridOn, now: now, required: 1)
        if state != old { store.gridState = state }
        guard changed, store.gridNotify, let on = state.confirmed else { return }

        let content = UNMutableNotificationContent()
        content.title = on ? "💡 Світло з'явилося" : "🔌 Світло зникло"
        var parts: [String] = []
        if let since = old.since, now.timeIntervalSince(since) > 60 {
            parts.append((on ? "Не було " : "Було ") + InverterData.formatHours(now.timeIntervalSince(since) / 3600))
        }
        if let bat = snap.batteryPercent {
            var t = "АКБ \(bat)%"
            if !on, let h = store.runtimeHours(for: snap) { t += ", вистачить на \(InverterData.formatHours(h))" }
            parts.append(t)
        }
        content.body = parts.joined(separator: " · ")
        content.sound = .default
        content.interruptionLevel = .timeSensitive
        let req = UNNotificationRequest(identifier: "grid", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req)
    }

    static func requestPermission() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }
}
