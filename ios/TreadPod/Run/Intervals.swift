import Foundation

/// A workout as a list of steps: the simple reps setup, or one imported from COROS (warm-up, repeats, cool-down).
struct IntervalPlan: Codable, Equatable, Sendable {
    static let standard = IntervalPlan(reps: 3, workSeconds: 300, workMph: 9.0, restSeconds: 120, restMph: 1.0)
    static let repsRange = 1...20
    static let secondsRange: ClosedRange<Double> = 15...3600

    struct Segment: Codable, Equatable, Sendable {
        enum Kind: String, Codable, Sendable { case warmUp, work, rest, coolDown }
        enum Length: Codable, Equatable, Sendable {
            case seconds(Double)
            case meters(Double)
            /// Ends when LAP is pressed (COROS "lap button" steps).
            case open
        }
        var kind: Kind
        var length: Length
        /// The step's planned speed, or nil when it has none (a COROS rest with no target).
        var mph: Double?
        /// For work steps, which rep this is, from 1. Rests carry the rep before them.
        var rep: Int = 0

        var seconds: Double? { if case .seconds(let value) = length { value } else { nil } }
    }

    /// The workout's name, for imported and saved workouts.
    var name: String?
    /// The COROS program it was imported from, so importing it again updates it instead of adding a copy.
    var corosProgramID: String?
    /// COROS's server region for that program ("1" is global), needed to fetch it again.
    var corosRegion: String?
    var segments: [Segment]
    /// Speed after the last step, or nil to keep the current speed (a workout that ends with its own cool-down).
    var finishMph: Double?
    /// Speed for rests that have no target of their own.
    var restMph: Double

    var reps: Int { segments.filter { $0.kind == .work }.count }

    init(name: String? = nil, segments: [Segment], finishMph: Double?, restMph: Double) {
        self.name = name
        self.segments = segments
        self.finishMph = finishMph
        self.restMph = restMph
    }

    /// The simple setup: `reps` work steps with rests between, then the rest speed for a cool-down.
    init(reps: Int, workSeconds: Double, workMph: Double, restSeconds: Double, restMph: Double) {
        let count = max(reps, 1)
        let segments = (1...count).flatMap { rep -> [Segment] in
            let work = Segment(kind: .work, length: .seconds(workSeconds), mph: workMph, rep: rep)
            guard rep < count else { return [work] }
            return [work, Segment(kind: .rest, length: .seconds(restSeconds), mph: restMph, rep: rep)]
        }
        self.init(segments: segments, finishMph: restMph, restMph: restMph)
    }

    /// Numbers the work steps 1, 2, 3 and gives each rest the rep before it.
    func numbered() -> IntervalPlan {
        var copy = self
        var rep = 0
        for index in copy.segments.indices {
            if copy.segments[index].kind == .work { rep += 1 }
            copy.segments[index].rep = rep
        }
        return copy
    }
}

/// An interval plan in progress, timed on the run's recorded time and distance, so a pause on the watch
/// pauses it too.
struct IntervalProgress: Equatable, Sendable {
    let plan: IntervalPlan
    private(set) var index = 0
    /// The run's recorded seconds and meters when the current segment began.
    private(set) var segmentStart: Double
    private(set) var segmentStartMeters: Double
    /// The speed each kind of segment last ended on. Like RESUME: if the reps creep up to 9.3, the next rep
    /// starts at 9.3, not the planned speed.
    private(set) var lastWorkMph: Double?
    private(set) var lastRestMph: Double?

    enum Remaining: Equatable, Sendable {
        case seconds(Double)
        case meters(Double)
        case open
    }

    init(plan: IntervalPlan, startingAt movingSeconds: Double, meters: Double = 0) {
        self.plan = plan
        segmentStart = movingSeconds
        segmentStartMeters = meters
    }

    var segment: IntervalPlan.Segment { plan.segments[index] }
    var next: IntervalPlan.Segment? { index + 1 < plan.segments.count ? plan.segments[index + 1] : nil }

    /// The speed a segment starts at. Work and rest pick up where the last one of their kind ended; otherwise
    /// the planned speed, the plan's rest speed for a rest without one, or nil to keep the current speed.
    func speed(for segment: IntervalPlan.Segment) -> Double? {
        switch segment.kind {
        case .work: lastWorkMph ?? segment.mph
        case .rest: lastRestMph ?? segment.mph ?? plan.restMph
        case .warmUp, .coolDown: segment.mph
        }
    }

    /// The speed after the last step, or nil to keep the current one.
    var finishSpeed: Double? {
        guard plan.finishMph != nil else { return nil }
        return lastRestMph ?? plan.finishMph
    }

    func remaining(seconds movingSeconds: Double, meters: Double) -> Remaining {
        switch segment.length {
        case .seconds(let length): .seconds(max(length - (movingSeconds - segmentStart), 0))
        case .meters(let length): .meters(max(length - (meters - segmentStartMeters), 0))
        case .open: .open
        }
    }

    /// Compatibility for time-only callers.
    func remaining(at movingSeconds: Double) -> Double {
        if case .seconds(let value) = remaining(seconds: movingSeconds, meters: segmentStartMeters) { return value }
        return 0
    }

    func isFinished(seconds movingSeconds: Double, meters: Double) -> Bool {
        switch remaining(seconds: movingSeconds, meters: meters) {
        case .seconds(let value), .meters(let value): value <= 0
        case .open: false
        }
    }

    /// Moves to the next segment. Returns it, or nil when the plan is finished (the caller ends it).
    /// Timed segments start exactly where the last one ended, so a late tick doesn't add drift; distance and
    /// open segments start where the run is now. `endingMph` is remembered for the next segment of its kind.
    mutating func advance(endingMph: Double, seconds movingSeconds: Double, meters: Double) -> IntervalPlan.Segment? {
        switch segment.kind {
        case .work: lastWorkMph = endingMph
        case .rest: lastRestMph = endingMph
        case .warmUp, .coolDown: break
        }
        if case .seconds(let length) = segment.length { segmentStart += length } else { segmentStart = movingSeconds }
        segmentStartMeters = meters
        index += 1
        return index < plan.segments.count ? segment : nil
    }
}

/// What to say and feel at a change, so the view doesn't have to work it out.
struct IntervalAnnouncement: Equatable, Sendable {
    /// Changes every time, so the same words twice still trigger.
    var id: Int
    var text: String
}
