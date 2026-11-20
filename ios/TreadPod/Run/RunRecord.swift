import Foundation

/// Something that happened during a run, in the order it happened. This is the input to the after-run merge.
struct RunEvent: Codable, Equatable, Sendable {
    enum Kind: String, Codable, Sendable {
        /// `value` is mph.
        case speed
        /// `value` is percent grade.
        case incline
        /// `value` is the watch's lap number when the lap was pressed on the watch, nil when tapped in TreadPod.
        case lap
        case recording
        case paused
        case finished
    }

    var time: Date
    var kind: Kind
    var value: Double?

    // Explicit so events without a value (laps, pauses) write `"value": null` and every event has the same keys.
    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(time, forKey: .time)
        try c.encode(kind, forKey: .kind)
        try c.encode(value, forKey: .value)
    }
}

/// A raw message from the watch, saved for working out events TreadPod doesn't decode yet
/// (for example a lap pressed on the watch). `hex` is the command byte then the payload.
struct WatchMessage: Codable, Equatable, Sendable {
    var time: Date
    var hex: String

    init(time: Date, command: UInt8, payload: Data) {
        self.time = time
        hex = ([command] + [UInt8](payload)).map { String(format: "%02x", $0) }.joined(separator: " ")
    }
}

struct HeartRateSample: Codable, Equatable, Sendable {
    var time: Date
    var bpm: Int
}

/// One saved run.
struct RunRecord: Codable, Equatable, Identifiable, Sendable {
    var id = UUID()
    var startedAt: Date
    var endedAt: Date?
    /// The watch's own activity start time, used to line the run up with the watch's FIT file.
    var watchActivityStart: Date?
    var events: [RunEvent] = []
    var heartRate: [HeartRateSample] = []
    /// The watch's own distance estimate (from the wrist, not the treadmill), for comparison.
    var watchDistanceMeters: Double?
    /// Watch messages TreadPod didn't fully understand. Optional so older run files still load.
    var watchMessages: [WatchMessage]?
    /// From tapped speeds, counted only while the watch was recording.
    var distanceMeters = 0.0
    var movingSeconds = 0.0

    var averageHeartRate: Int? {
        guard !heartRate.isEmpty else { return nil }
        return Int((Double(heartRate.reduce(0) { $0 + $1.bpm }) / Double(heartRate.count)).rounded())
    }

    var lapCount: Int { 1 + events.filter { $0.kind == .lap }.count }
}

/// Live stats for one lap. Only time while the watch is recording counts.
struct Lap: Equatable, Sendable {
    let number: Int
    var movingSeconds = 0.0
    var distanceMeters = 0.0
    var heartRateTotal = 0
    var heartRateCount = 0

    var averageHeartRate: Int? {
        heartRateCount > 0 ? Int((Double(heartRateTotal) / Double(heartRateCount)).rounded()) : nil
    }

    var secondsPerMile: Double? {
        distanceMeters > 0 ? movingSeconds / (distanceMeters / RunModel.metersPerMile) : nil
    }
}
