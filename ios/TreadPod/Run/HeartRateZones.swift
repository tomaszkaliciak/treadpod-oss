import Foundation

/// Five heart-rate zones by percent of max heart rate.
struct HeartRateZones: Equatable, Sendable {
    static let defaultMaxHeartRate = 190
    static let maxHeartRateRange = 140...220
    /// Lower bound of zones 2 through 5, as a fraction of max heart rate.
    static let thresholds = [0.6, 0.7, 0.8, 0.9]

    let maxHeartRate: Int

    /// Zone 1 through 5.
    func zone(for bpm: Int) -> Int {
        let fraction = Double(bpm) / Double(max(maxHeartRate, 1))
        return 1 + Self.thresholds.filter { fraction >= $0 }.count
    }

    /// Lowest bpm in a zone, for the settings screen.
    func lowerBound(ofZone zone: Int) -> Int {
        guard zone > 1 else { return 0 }
        return Int((Double(maxHeartRate) * Self.thresholds[zone - 2]).rounded(.up))
    }
}
