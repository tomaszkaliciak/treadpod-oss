import Foundation
import Observation

/// One treadmill run. The watch decides when the run is recording, paused or finished;
/// the runner taps speed, incline and laps.
@MainActor
@Observable
final class RunModel {
    enum Phase: Equatable {
        /// No run seen yet. Start one on the watch.
        case waiting
        case recording
        case paused
        case finished
    }

    static let speedRange: ClosedRange<Double> = 0...15
    static let inclineRange: ClosedRange<Double> = 0...15
    static let inclineStep = 0.5
    nonisolated static let metersPerMile = 1609.344
    nonisolated static let metersPerSecondPerMph = 0.44704
    /// Longest gap counted toward distance, so a stalled app doesn't add a jump.
    static let maxTickGap = 2.0
    /// Heart rate older than this is treated as missing.
    static let heartRateTimeout = 5.0
    static let backupInterval = 30.0
    /// The watch's timer and TreadPod's may differ by this much before TreadPod follows the watch.
    static let clockTolerance = 1.5
    /// A watch start older than this is treated as wrong and ignored.
    static let maxJoinLate = 6 * 3600.0
    /// How far back the heart-rate trend looks, and the change that counts as rising or falling.
    static let trendWindow = 10.0
    static let trendThreshold = 3
    /// Grace after joining a run before opening COROS, in case the heart-rate stream is already running.
    static let corosOpenGrace = 3.0
    /// Time from opening COROS until opening it again if heart rate still hasn't arrived.
    static let corosRetryDelay = 30.0
    /// COROS stops heart rate about 135 s after leaving the foreground. Still flowing this long after opening
    /// COROS means it was closed, so the swipe-away hint can go.
    static let corosClosedAfter = 180.0
    static let maxCorosAutoOpens = 2
    /// Cap on saved unrecognized watch messages per run, to keep run files small.
    static let maxWatchMessages = 500
    /// A TreadPod lap and a watch lap this close, in recorded time, are treated as the same lap.
    /// Recorded time, not clock time, so a lap tapped during a pause still merges with the watch's.
    static let lapMergeWindow = 15.0
    /// A lap tapped when the current lap has less recorded time than this is ignored (double taps,
    /// or a second tap while paused), so no empty laps are made.
    static let minLapSeconds = 1.0

    enum Trend: Equatable { case rising, falling, steady }

    private(set) var linkState: WatchLinkState = .starting
    private(set) var podState: PodLinkState = .off
    private(set) var phase: Phase = .waiting
    private(set) var mph = 0.0
    private(set) var incline = 0.0
    private(set) var laps: [Lap] = [Lap(number: 1)]
    private(set) var record: RunRecord?
    private(set) var saveError: String?
    private var latestHeartRate: (bpm: Int, at: Date)?
    private var lastTick: Date?
    private var lastBackup: Date?
    /// When TreadPod picked up the current run (not when the watch started it).
    private var joinedAt: Date?
    /// True once the run's time has been lined up with the watch's start or timer.
    private(set) var clockMatchesWatch = false
    private(set) var corosAutoOpens = 0
    private var lastCorosOpen: Date?
    private var lastWatchLapNumber = 0

    private let watch: WatchLink
    private let store: RunStore
    /// The Raspberry Pi footpod, which relays the tapped speed to the watch. Optional add-on.
    private let pod: PodLink?
    private let now: () -> Date

    init(watch: WatchLink, store: RunStore, pod: PodLink? = nil, now: @escaping () -> Date = Date.init) {
        self.watch = watch
        self.store = store
        self.pod = pod
        self.now = now
    }

    // MARK: Derived values

    var currentLap: Lap { laps[laps.count - 1] }
    var distanceMeters: Double { record?.distanceMeters ?? 0 }
    /// The watch's own distance estimate, when Distance is on its data screen.
    var watchDistanceMeters: Double? { record?.watchDistanceMeters }
    var movingSeconds: Double { record?.movingSeconds ?? 0 }

    var heartRate: Int? {
        // Measured against the last tick so the view refreshes this each second.
        let reference = lastTick ?? now()
        guard let latestHeartRate, reference.timeIntervalSince(latestHeartRate.at) <= Self.heartRateTimeout else {
            return nil
        }
        return latestHeartRate.bpm
    }

    var secondsPerMile: Double? { mph > 0 ? 3600 / mph : nil }

    /// The lap before the current one, once there is one.
    var previousLap: Lap? { laps.count > 1 ? laps[laps.count - 2] : nil }

    /// Heart rate now against about ten seconds ago.
    var heartRateTrend: Trend? {
        guard heartRate != nil, let samples = record?.heartRate, let latest = samples.last,
              let earlier = samples.last(where: { $0.time <= latest.time.addingTimeInterval(-Self.trendWindow) })
        else { return nil }
        let change = latest.bpm - earlier.bpm
        if change >= Self.trendThreshold { return .rising }
        if change <= -Self.trendThreshold { return .falling }
        return .steady
    }

    /// How long heart rate has stayed in its current zone.
    func secondsInCurrentZone(_ zones: HeartRateZones) -> Double? {
        guard heartRate != nil, let samples = record?.heartRate, let latest = samples.last else { return nil }
        let zone = zones.zone(for: latest.bpm)
        var since = latest.time
        for sample in samples.reversed() {
            guard zones.zone(for: sample.bpm) == zone else { break }
            since = sample.time
        }
        return latest.time.timeIntervalSince(since)
    }

    // MARK: Opening COROS

    /// True when TreadPod should open COROS by itself to start the watch's heart-rate stream:
    /// recording, no heart rate, and not opened too often or too recently.
    var needsCorosOpen: Bool {
        guard phase == .recording, heartRate == nil, corosAutoOpens < Self.maxCorosAutoOpens,
              let joinedAt else { return false }
        let reference = lastTick ?? now()
        guard reference.timeIntervalSince(joinedAt) >= Self.corosOpenGrace else { return false }
        guard let lastCorosOpen else { return true }
        return reference.timeIntervalSince(lastCorosOpen) >= Self.corosRetryDelay
    }

    /// Seconds since COROS was last opened, for the "connecting" message.
    var secondsSinceCorosOpen: Double? {
        lastCorosOpen.map { (lastTick ?? now()).timeIntervalSince($0) }
    }

    /// Call when COROS is opened. Only automatic opens count toward the limit.
    func corosOpened(automatic: Bool) {
        if automatic { corosAutoOpens += 1 }
        lastCorosOpen = now()
        closeCorosHintDismissed = false
    }

    /// The COROS app stops the watch's heart-rate stream about two minutes after it goes to the background,
    /// unless it has been force-quit (tested 2026-11-19: stream stopped every ~135 s, ran 8+ min after a force-quit).
    /// True once heart rate arrives after COROS was opened, until the runner says it's closed.
    var showCloseCorosHint: Bool {
        guard phase == .recording || phase == .paused, heartRate != nil, let lastCorosOpen,
              !closeCorosHintDismissed else { return false }
        return (lastTick ?? now()).timeIntervalSince(lastCorosOpen) < Self.corosClosedAfter
    }

    private var closeCorosHintDismissed = false

    func dismissCloseCorosHint() { closeCorosHintDismissed = true }

    // MARK: Intervals

    /// The interval workout in progress, if any.
    private(set) var intervals: IntervalProgress?
    /// Set at each change of segment, for the view to say it and buzz.
    private(set) var intervalAnnouncement: IntervalAnnouncement?
    /// Goes up once a second in the last 3 seconds of a segment, for a countdown tick.
    private(set) var intervalCountdown = 0
    private var lastCountdownSecond: Int?

    var intervalRemaining: IntervalProgress.Remaining? {
        intervals?.remaining(seconds: movingSeconds, meters: distanceMeters)
    }

    /// A workout picked before the run, started when the watch starts recording.
    private(set) var queuedWorkout: IntervalPlan?

    func clearQueuedWorkout() { queuedWorkout = nil }

    /// Starts the plan now: laps (ending what came before) and starts the first step. Before a run, queues it
    /// to start with the run instead.
    func startIntervals(_ plan: IntervalPlan) {
        guard !plan.segments.isEmpty else { return }
        guard phase == .recording || phase == .paused else {
            queuedWorkout = plan
            return
        }
        let progress = IntervalProgress(plan: plan.numbered(), startingAt: movingSeconds, meters: distanceMeters)
        intervals = progress
        lastCountdownSecond = nil
        autoLap()
        begin(progress.segment, in: progress)
    }

    func endIntervals() {
        intervals = nil
        lastCountdownSecond = nil
    }

    /// Called each tick: counts down and moves to the next step when this one is used up.
    private func advanceIntervals() {
        guard phase == .recording, let progress = intervals else { return }
        if case .seconds(let remaining) = progress.remaining(seconds: movingSeconds, meters: distanceMeters) {
            let second = Int(remaining.rounded(.up))
            if (1...3).contains(second), second != lastCountdownSecond {
                lastCountdownSecond = second
                intervalCountdown += 1
            }
        }
        guard progress.isFinished(seconds: movingSeconds, meters: distanceMeters) else { return }
        autoLap()
        nextIntervalStep()
    }

    /// Ends the current step and starts the next, or finishes the plan.
    private func nextIntervalStep() {
        guard var progress = intervals else { return }
        lastCountdownSecond = nil
        guard let segment = progress.advance(endingMph: mph, seconds: movingSeconds, meters: distanceMeters) else {
            intervals = nil
            if let finish = progress.finishSpeed { setSpeed(finish) }
            announce(progress.plan.name == nil ? "Intervals done" : "Workout done")
            return
        }
        intervals = progress
        begin(segment, in: progress)
    }

    private func begin(_ segment: IntervalPlan.Segment, in progress: IntervalProgress) {
        if let speed = progress.speed(for: segment) { setSpeed(speed) }
        switch segment.kind {
        case .warmUp: announce("Warm up")
        case .coolDown: announce("Cool down")
        case .rest: announce("Rest")
        case .work: announce(progress.plan.reps > 1 ? "Rep \(segment.rep) of \(progress.plan.reps)" : "Go")
        }
    }

    /// A lap for an interval change. Uses the same empty-lap rule as the LAP button, but not the watch merge,
    /// since the watch doesn't lap at interval changes.
    private func autoLap() {
        guard currentLap.movingSeconds >= Self.minLapSeconds else { return }
        addLap(fromWatch: nil)
    }

    private func announce(_ text: String) {
        intervalAnnouncement = IntervalAnnouncement(id: (intervalAnnouncement?.id ?? 0) + 1, text: text)
    }

    // MARK: Runner input

    /// The speed to go back to when resting; nil when not resting.
    private(set) var speedBeforeRest: Double?
    var isResting: Bool { speedBeforeRest != nil }

    func setSpeed(_ value: Double) {
        speedBeforeRest = nil
        applySpeed(value)
    }

    func adjustSpeed(by delta: Double) { setSpeed(mph + delta) }

    /// Drops to the rest speed, or goes back to the speed before the rest.
    func toggleRest(restSpeed: Double) {
        if let resume = speedBeforeRest {
            speedBeforeRest = nil
            applySpeed(resume)
        } else {
            speedBeforeRest = mph
            applySpeed(restSpeed)
        }
    }

    private func applySpeed(_ value: Double) {
        let new = Self.clamped(value, to: Self.speedRange, step: 0.1)
        guard new != mph else { return }
        mph = new
        log(.speed, value: mph)
        pod?.setSpeed(mph: mph)
    }

    /// Turns the Pi footpod on or off (from Settings).
    func setPodEnabled(_ enabled: Bool) {
        guard let pod else { return }
        if enabled {
            pod.setSpeed(mph: mph)
            pod.setIncline(percent: incline)
            pod.start()
        } else {
            pod.stop()
        }
    }

    func adjustIncline(by delta: Double) {
        let new = Self.clamped(incline + delta, to: Self.inclineRange, step: Self.inclineStep)
        guard new != incline else { return }
        incline = new
        log(.incline, value: incline)
        pod?.setIncline(percent: incline)
    }

    /// A lap tapped in TreadPod. Skipped if the current lap is still empty (a double tap or a second tap while
    /// paused), or if the watch lapped just before, so pressing both counts once.
    func lap() {
        guard phase == .recording || phase == .paused else { return }
        if laps.count > 1, currentLap.movingSeconds < Self.minLapSeconds { return }
        if lastLapFromWatch, currentLap.movingSeconds < Self.lapMergeWindow { return }
        addLap(fromWatch: nil)
        // A COROS step that ends with the lap button.
        if intervals?.segment.length == .open { nextIntervalStep() }
    }

    private var lastLapFromWatch = false
    /// True while TreadPod's current lap started with the watch's, so the watch's lap time applies to it.
    private var lapMatchesWatch = true

    /// A lap pressed on the watch. The event's value is the watch's lap number, so the merge can tell them apart.
    private func watchLapped(_ lap: WatchUpdate.WatchLap) {
        guard phase == .recording || phase == .paused, lap.number > lastWatchLapNumber else { return }
        lastWatchLapNumber = lap.number
        if laps.count > 1, !lastLapFromWatch, currentLap.movingSeconds < Self.lapMergeWindow {
            lastLapFromWatch = true
            lapMatchesWatch = true
            return
        }
        addLap(fromWatch: lap.number)
    }

    private func addLap(fromWatch watchNumber: Int?) {
        log(.lap, value: watchNumber.map(Double.init))
        laps.append(Lap(number: laps.count + 1))
        lastLapFromWatch = watchNumber != nil
        lapMatchesWatch = watchNumber != nil
    }

    /// Ends the run from the phone, for when the watch's finish wasn't received.
    func endRun() {
        guard phase == .recording || phase == .paused else { return }
        finish()
    }

    // MARK: Watch input

    func handle(_ event: WatchEvent) {
        switch event {
        case .state(let state):
            linkState = state
        case .update(let update):
            handle(update)
        case .unrecognized(let message):
            guard phase == .recording || phase == .paused, var updated = record,
                  (updated.watchMessages?.count ?? 0) < Self.maxWatchMessages else { return }
            updated.watchMessages = (updated.watchMessages ?? []) + [message]
            record = updated
        }
    }

    private func handle(_ update: WatchUpdate) {
        let time = now()
        if let state = update.status?.state {
            let watchStart = update.status?.activityStart
            switch state {
            case .recording:
                if phase == .waiting || phase == .finished {
                    // Joined late: count from when the watch started, measured on the watch's own clock.
                    let elapsed = watchStart.map { update.time.timeIntervalSince($0) }
                    begin(elapsed: elapsed, watchStart: watchStart)
                } else if phase == .paused { phase = .recording; log(.recording) }
            case .paused:
                if phase == .waiting || phase == .finished { begin(elapsed: nil, watchStart: watchStart) }
                if phase == .recording { phase = .paused; log(.paused) }
            case .finished:
                if phase == .recording || phase == .paused { finish() }
            case .other:
                break
            }
        }

        if let live = update.live {
            // The live stream only flows during a run, so it also starts one we joined late.
            let watchSeconds = live.timerMs.map { Double($0) / 1000 }
            if phase == .waiting { begin(elapsed: watchSeconds, watchStart: nil) }
            if let watchSeconds { followWatchClock(watchSeconds) }
            if let lap = live.lap { watchLapped(lap) }
            if let lapMs = live.lapTimeMs { followWatchLapClock(Double(lapMs) / 1000) }
            if let cm = live.distanceCm, phase == .recording || phase == .paused, var updated = record {
                updated.watchDistanceMeters = Double(cm) / 100
                record = updated
            }
            if let bpm = live.heartRate {
                latestHeartRate = (bpm, time)
                if phase == .recording {
                    record?.heartRate.append(HeartRateSample(time: time, bpm: bpm))
                    laps[laps.count - 1].heartRateTotal += bpm
                    laps[laps.count - 1].heartRateCount += 1
                }
            }
        }
    }

    // MARK: Clock

    /// The watch's timer is the run's clock. TreadPod ticks between updates and corrects to the watch.
    private func followWatchClock(_ watchSeconds: Double) {
        guard phase == .recording, let record else { return }
        let drift = watchSeconds - record.movingSeconds
        clockMatchesWatch = true
        guard abs(drift) >= Self.clockTolerance else { return }
        addMovingTime(drift)
    }

    /// The watch's lap time sets where the current lap began: time moves between the previous lap and this
    /// one, so the total doesn't change. Only when the current lap started with a watch lap.
    private func followWatchLapClock(_ watchSeconds: Double) {
        guard phase == .recording, lapMatchesWatch, laps.count > 1 else { return }
        let current = laps.count - 1
        let drift = watchSeconds - laps[current].movingSeconds
        guard abs(drift) >= Self.clockTolerance else { return }
        let shift = min(max(drift, -laps[current].movingSeconds), laps[current - 1].movingSeconds)
        let meters = mph * Self.metersPerSecondPerMph * shift
        laps[current].movingSeconds += shift
        laps[current].distanceMeters = max(laps[current].distanceMeters + meters, 0)
        laps[current - 1].movingSeconds -= shift
        laps[current - 1].distanceMeters = max(laps[current - 1].distanceMeters - meters, 0)
    }

    /// Adds (or takes back) recorded time at the current speed, to the run and the current lap.
    private func addMovingTime(_ seconds: Double) {
        let lap = laps.count - 1
        let applied = max(seconds, -laps[lap].movingSeconds)
        let meters = mph * Self.metersPerSecondPerMph * applied
        if var updated = record {
            updated.movingSeconds = max(updated.movingSeconds + applied, 0)
            updated.distanceMeters = max(updated.distanceMeters + meters, 0)
            record = updated
        }
        laps[lap].movingSeconds += applied
        laps[lap].distanceMeters = max(laps[lap].distanceMeters + meters, 0)
    }

    /// Counts the time since the last tick toward distance and lap stats while recording.
    func tick() {
        let time = now()
        defer { lastTick = time }
        guard phase == .recording, let lastTick else { return }
        let seconds = min(max(time.timeIntervalSince(lastTick), 0), Self.maxTickGap)
        let meters = mph * Self.metersPerSecondPerMph * seconds
        record?.movingSeconds += seconds
        record?.distanceMeters += meters
        laps[laps.count - 1].movingSeconds += seconds
        laps[laps.count - 1].distanceMeters += meters
        advanceIntervals()
        if let lastBackup, time.timeIntervalSince(lastBackup) >= Self.backupInterval { save() }
    }

    /// Follows the watch and ticks every second until cancelled.
    func run() async {
        watch.start()
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.followWatch() }
            group.addTask { await self.tickEverySecond() }
            group.addTask { await self.followPod() }
        }
    }

    private func followPod() async {
        guard let pod else { return }
        for await state in pod.states { podState = state }
    }

    private func followWatch() async {
        for await event in watch.events { handle(event) }
    }

    private func tickEverySecond() async {
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            tick()
        }
    }

    // MARK: Lifecycle

    /// Starts a run. `elapsed` is how long the watch has already been recording, when TreadPod joins late;
    /// the run is backdated so its time matches the watch, at the speed picked before the start.
    private func begin(elapsed: Double?, watchStart: Date?) {
        let time = now()
        let late = elapsed.flatMap { (0...Self.maxJoinLate).contains($0) ? $0 : nil } ?? 0
        let start = time.addingTimeInterval(-late)
        record = RunRecord(startedAt: start, watchActivityStart: watchStart)
        laps = [Lap(number: 1)]
        phase = .recording
        lastTick = time
        joinedAt = time
        clockMatchesWatch = elapsed != nil
        corosAutoOpens = 0
        lastCorosOpen = nil
        lastWatchLapNumber = 0
        lapMatchesWatch = true
        intervals = nil
        log(.recording, at: start)
        log(.speed, value: mph, at: start)
        log(.incline, value: incline, at: start)
        if late > 0 { addMovingTime(late) }
        save()
        if let queuedWorkout {
            self.queuedWorkout = nil
            startIntervals(queuedWorkout)
        }
    }

    private func finish() {
        intervals = nil
        log(.finished)
        record?.endedAt = now()
        phase = .finished
        save()
    }

    private func log(_ kind: RunEvent.Kind, value: Double? = nil, at time: Date? = nil) {
        guard record != nil, phase != .finished || kind == .finished else { return }
        record?.events.append(RunEvent(time: time ?? now(), kind: kind, value: value))
    }

    private func save() {
        guard let record else { return }
        lastBackup = now()
        do {
            try store.save(record)
            saveError = nil
        } catch {
            saveError = "Couldn't save the run: \(error.localizedDescription)"
        }
    }

    private static func clamped(_ value: Double, to range: ClosedRange<Double>, step: Double) -> Double {
        let rounded = (value / step).rounded() * step
        return min(max((rounded * 10).rounded() / 10, range.lowerBound), range.upperBound)
    }
}
