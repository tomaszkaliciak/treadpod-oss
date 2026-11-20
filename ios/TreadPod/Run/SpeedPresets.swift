import Foundation

/// The quick-tap speed buttons: every `step` from `minimum` to `maximum`, in mph.
struct SpeedPresets: Equatable, Sendable {
    static let steps: [Double] = [0.1, 0.2, 0.5, 1.0]
    static let range: ClosedRange<Double> = 0.5...15
    /// Three rows of five buttons. The default fills two rows.
    static let maxCount = 15
    static let columns = 5
    static let standard = SpeedPresets(minimum: 6.0, maximum: 10.5, step: 0.5)
    static let defaultRestSpeed = 1.0
    static let restRange: ClosedRange<Double> = 0.5...5

    var minimum: Double
    var maximum: Double
    var step: Double

    /// Button values, lowest first. Capped at `maxCount` so a tiny step can't flood the screen.
    var values: [Double] {
        let low = min(minimum, maximum)
        let high = max(minimum, maximum)
        guard step > 0 else { return [low] }
        var result: [Double] = []
        while result.count < Self.maxCount {
            let value = ((low + Double(result.count) * step) * 10).rounded() / 10
            if value > high + 0.001 { break }
            result.append(value)
        }
        return result
    }
}

/// UserDefaults keys for the settings screen.
enum SettingsKey {
    static let presetMinimum = "speedPresetMinimum"
    static let presetMaximum = "speedPresetMaximum"
    static let presetStep = "speedPresetStep"
    static let maxHeartRate = "maxHeartRate"
    static let restSpeed = "restSpeed"
    static let usePiPod = "usePiPod"
    static let showIncline = "showIncline"
    static let intervalReps = "intervalReps"
    static let intervalWorkSeconds = "intervalWorkSeconds"
    static let intervalWorkMph = "intervalWorkMph"
    static let intervalRestSeconds = "intervalRestSeconds"
    static let intervalRestMph = "intervalRestMph"
}
