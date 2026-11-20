import Foundation

/// Imports a workout from a COROS share link (from the COROS app or Training Hub).
///
/// The link's program id is read from COROS's public, unauthenticated program endpoint, the one the Training Hub
/// page itself uses. It isn't a documented API, so it may change. Format, as seen 2026-11-19:
/// - exercises sorted by `sortNo`; a group (`isGroup`) repeats its children (`groupId` = group's `id`) `sets` times
/// - `exerciseType`: 1 warm-up, 2 work, 3 cool-down, 4 rest
/// - `targetType`: 2 time in seconds, 5 distance in centimeters, 1 with value 0 open (ends with the lap button)
/// - `intensityType` 3 is pace, `intensityValue`...`intensityValueExtend` in milliseconds per kilometer
enum CorosWorkoutImport {
    enum ImportError: LocalizedError, Equatable {
        case notACorosLink
        case notFound(String)
        case unsupportedStep(String)

        var errorDescription: String? {
            switch self {
            case .notACorosLink: "That isn't a COROS workout link. In COROS, open the workout, tap Share and copy the link."
            case .notFound(let message): "COROS didn't return the workout (\(message)). Check it's shared, then try again."
            case .unsupportedStep(let what): "TreadPod can't run this workout yet: \(what)."
            }
        }
    }

    static let host = "teamapi.coros.com"

    /// The program id and region in a share link, either form:
    /// `globalsharepage.coros.com/share/training/program/<id>/region-<r>-...` or `...?programId=<id>&region=<r>`.
    static func programID(in text: String) -> (id: String, region: String)? {
        let patterns = [#"program/(\d+)/region-(\d+)"#, #"programId=(\d+)(?:.*?region=(\d+))?"#]
        for pattern in patterns {
            guard let regex = try? NSRegularExpression(pattern: pattern),
                  let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
                  let id = Range(match.range(at: 1), in: text).map({ String(text[$0]) })
            else { continue }
            let region = Range(match.range(at: 2), in: text).map { String(text[$0]) } ?? "1"
            return (id, region)
        }
        return nil
    }

    /// Fetches and converts the workout a link points to. Rests without a target use `restMph`.
    static func fetch(from text: String, restMph: Double, session: URLSession = .shared) async throws -> IntervalPlan {
        var program = programID(in: text)
        // Short links redirect to a page that carries the id.
        if program == nil, let url = firstURL(in: text) {
            let (_, response) = try await session.data(from: url)
            program = response.url.flatMap { programID(in: $0.absoluteString) }
        }
        guard let program else { throw ImportError.notACorosLink }
        return try await fetch(programID: program.id, region: program.region, restMph: restMph, session: session)
    }

    /// Fetches a workout by its COROS program id, for refreshing a saved workout with the latest from COROS.
    static func fetch(programID: String, region: String, restMph: Double,
                      session: URLSession = .shared) async throws -> IntervalPlan {
        var components = URLComponents()
        components.scheme = "https"
        components.host = host
        components.path = "/training/program/detail"
        components.queryItems = [
            URLQueryItem(name: "id", value: programID),
            URLQueryItem(name: "region", value: region),
            URLQueryItem(name: "supportRestExercise", value: "1"),
        ]
        var request = URLRequest(url: components.url!)
        request.timeoutInterval = 8
        let (data, _) = try await session.data(for: request)
        var plan = try plan(from: data, restMph: restMph)
        plan.corosProgramID = programID
        plan.corosRegion = region
        return plan
    }

    // MARK: Converting

    private struct Response: Decodable {
        var result: String?
        var message: String?
        var data: Program?
    }

    private struct Program: Decodable {
        var name: String?
        var exercises: [Exercise]?
    }

    private struct Exercise: Decodable {
        var id: String?
        var groupId: String?
        var isGroup: Bool?
        var sortNo: Int?
        var exerciseType: Int?
        var sets: Int?
        var targetType: Int?
        var targetValue: Double?
        var intensityType: Int?
        var intensityValue: Double?
        var intensityValueExtend: Double?
    }

    static func plan(from data: Data, restMph: Double) throws -> IntervalPlan {
        let response = try JSONDecoder().decode(Response.self, from: data)
        guard response.result == "0000", let program = response.data, let exercises = program.exercises else {
            throw ImportError.notFound(response.message ?? "no workout")
        }
        let sorted = exercises.sorted { ($0.sortNo ?? 0) < ($1.sortNo ?? 0) }
        var segments: [IntervalPlan.Segment] = []
        for exercise in sorted where exercise.groupId == nil || exercise.groupId == "0" {
            if exercise.isGroup == true {
                let children = sorted.filter { $0.groupId == exercise.id && $0.isGroup != true }
                let steps = try children.map(segment)
                for _ in 0..<max(exercise.sets ?? 1, 1) { segments += steps }
            } else {
                let step = try segment(exercise)
                for _ in 0..<max(exercise.sets ?? 1, 1) { segments.append(step) }
            }
        }
        guard !segments.isEmpty else { throw ImportError.notFound("no steps") }
        let endsWithCoolDown = segments.last?.kind == .coolDown
        return IntervalPlan(name: program.name, segments: segments,
                            finishMph: endsWithCoolDown ? nil : restMph, restMph: restMph).numbered()
    }

    private static func segment(_ exercise: Exercise) throws -> IntervalPlan.Segment {
        let kind: IntervalPlan.Segment.Kind = switch exercise.exerciseType {
        case 1: .warmUp
        case 3: .coolDown
        case 4: .rest
        default: .work
        }
        let value = exercise.targetValue ?? 0
        let length: IntervalPlan.Segment.Length
        switch exercise.targetType {
        case 2 where value > 0: length = .seconds(value)
        case 5 where value > 0: length = .meters(value / 100)
        case 1, 0, nil: length = .open
        default:
            if value == 0 { length = .open } else { throw ImportError.unsupportedStep("a step of type \(exercise.targetType ?? 0)") }
        }
        return IntervalPlan.Segment(kind: kind, length: length, mph: speed(exercise))
    }

    /// The middle of a pace range, as mph to the nearest 0.1. Nil when the step has no pace target.
    private static func speed(_ exercise: Exercise) -> Double? {
        guard exercise.intensityType == 3, let low = exercise.intensityValue, low > 0 else { return nil }
        let high = exercise.intensityValueExtend.flatMap { $0 > 0 ? $0 : nil } ?? low
        let millisecondsPerKilometer = (low + high) / 2
        let metersPerSecond = 1_000_000 / millisecondsPerKilometer
        return ((metersPerSecond / 0.44704) * 10).rounded() / 10
    }

    private static func firstURL(in text: String) -> URL? {
        let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue)
        return detector?.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))?.url
    }
}

/// Saved workouts, newest first. Kept in the app group so the share extension can add to it.
struct WorkoutLibrary {
    /// Set from TREADPOD_BUNDLE_ID in Config/Base.xcconfig, through Info.plist.
    static let appGroup = Bundle.main.object(forInfoDictionaryKey: "TreadPodAppGroup") as? String ?? "group.com.example.treadpod"
    static var shared: WorkoutLibrary { WorkoutLibrary(defaults: UserDefaults(suiteName: appGroup) ?? .standard) }

    private static let key = "workoutLibrary"
    /// Where the single imported workout lived before the library.
    private static let oldKey = "importedWorkout"

    let defaults: UserDefaults

    func load() -> [IntervalPlan] {
        if let data = defaults.data(forKey: Self.key),
           let workouts = try? JSONDecoder().decode([IntervalPlan].self, from: data) {
            return workouts
        }
        // Move the one workout saved before the library existed.
        guard let data = defaults.data(forKey: Self.oldKey),
              let old = try? JSONDecoder().decode(IntervalPlan.self, from: data) else { return [] }
        save([old])
        defaults.removeObject(forKey: Self.oldKey)
        return [old]
    }

    func save(_ workouts: [IntervalPlan]) {
        if let data = try? JSONEncoder().encode(workouts) { defaults.set(data, forKey: Self.key) }
    }

    /// Adds a workout at the top. One from the same COROS program, or with the same name if it has no program,
    /// is replaced, so importing again picks up changes made in COROS.
    @discardableResult
    func add(_ plan: IntervalPlan) -> [IntervalPlan] {
        var workouts = load().filter { !Self.isSame($0, as: plan) }
        workouts.insert(plan, at: 0)
        save(workouts)
        return workouts
    }

    /// Replaces a saved workout with a fresher copy of the same COROS workout, keeping its place in the list.
    @discardableResult
    func update(_ plan: IntervalPlan) -> [IntervalPlan] {
        var workouts = load()
        guard let index = workouts.firstIndex(where: { Self.isSame($0, as: plan) }) else { return workouts }
        workouts[index] = plan
        save(workouts)
        return workouts
    }

    @discardableResult
    func remove(at offsets: IndexSet) -> [IntervalPlan] {
        var workouts = load()
        for index in offsets.sorted(by: >) where workouts.indices.contains(index) { workouts.remove(at: index) }
        save(workouts)
        return workouts
    }

    private static func isSame(_ a: IntervalPlan, as b: IntervalPlan) -> Bool {
        if let id = b.corosProgramID { return a.corosProgramID == id }
        return a.corosProgramID == nil && a.name != nil && a.name == b.name
    }
}
