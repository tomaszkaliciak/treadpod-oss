import Foundation

/// Rebuilds laps, distance and heart-rate stats from a saved run's events.
/// Only time while the watch was recording counts, at whatever speed was tapped at the time.
struct RunAnalysis: Equatable, Sendable {
    struct LapSummary: Equatable, Identifiable, Sendable {
        let number: Int
        var movingSeconds = 0.0
        var distanceMeters = 0.0
        var heartRates: [Int] = []

        var id: Int { number }
        var averageHeartRate: Int? { RunAnalysis.average(heartRates) }
        var maxHeartRate: Int? { heartRates.max() }
        var secondsPerMile: Double? {
            distanceMeters > 0 ? movingSeconds / (distanceMeters / RunModel.metersPerMile) : nil
        }
    }

    /// A stretch of recording at one speed, for the speed chart.
    struct SpeedSegment: Equatable, Sendable {
        let start: Date
        let end: Date
        let mph: Double
    }

    private(set) var laps: [LapSummary] = [LapSummary(number: 1)]
    private(set) var speedSegments: [SpeedSegment] = []
    /// Heart-rate samples taken while recording.
    private(set) var heartRate: [HeartRateSample] = []

    var movingSeconds: Double { laps.reduce(0) { $0 + $1.movingSeconds } }
    var distanceMeters: Double { laps.reduce(0) { $0 + $1.distanceMeters } }
    var averageHeartRate: Int? { Self.average(heartRate.map(\.bpm)) }
    var maxHeartRate: Int? { heartRate.map(\.bpm).max() }
    var secondsPerMile: Double? {
        distanceMeters > 0 ? movingSeconds / (distanceMeters / RunModel.metersPerMile) : nil
    }

    init(_ run: RunRecord) {
        let events = run.events.sorted { $0.time < $1.time }
        let end = run.endedAt ?? max(events.last?.time ?? run.startedAt, run.heartRate.last?.time ?? run.startedAt)
        var recording = false
        var mph = 0.0
        var intervals: [(start: Date, end: Date, lap: Int)] = []

        for (index, event) in events.enumerated() {
            switch event.kind {
            case .speed: mph = event.value ?? mph
            case .incline: break
            case .lap: laps.append(LapSummary(number: laps.count + 1))
            case .recording: recording = true
            case .paused, .finished: recording = false
            }
            let next = index + 1 < events.count ? events[index + 1].time : end
            let seconds = next.timeIntervalSince(event.time)
            guard recording, seconds > 0 else { continue }
            let lap = laps.count - 1
            laps[lap].movingSeconds += seconds
            laps[lap].distanceMeters += mph * RunModel.metersPerSecondPerMph * seconds
            intervals.append((event.time, next, lap))
            if let last = speedSegments.last, last.mph == mph, last.end == event.time {
                speedSegments[speedSegments.count - 1] = SpeedSegment(start: last.start, end: next, mph: mph)
            } else {
                speedSegments.append(SpeedSegment(start: event.time, end: next, mph: mph))
            }
        }

        for sample in run.heartRate {
            guard let interval = intervals.first(where: { sample.time >= $0.start && sample.time <= $0.end }) else {
                continue
            }
            laps[interval.lap].heartRates.append(sample.bpm)
            heartRate.append(sample)
        }
    }

    /// Seconds spent in each zone 1 through 5, from samples about a second apart.
    func secondsInZones(_ zones: HeartRateZones) -> [Int: Double] {
        var result: [Int: Double] = [:]
        for (index, sample) in heartRate.enumerated() {
            let next = index + 1 < heartRate.count ? heartRate[index + 1].time : sample.time.addingTimeInterval(1)
            result[zones.zone(for: sample.bpm), default: 0] += min(max(next.timeIntervalSince(sample.time), 0), 5)
        }
        return result
    }

    static func average(_ values: [Int]) -> Int? {
        values.isEmpty ? nil : Int((Double(values.reduce(0, +)) / Double(values.count)).rounded())
    }
}
