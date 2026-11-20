import Foundation
import Testing
@testable import TreadPod

@MainActor
final class Clock {
    var now = Date(timeIntervalSince1970: 1_800_000_000)
    func advance(_ seconds: Double) { now = now.addingTimeInterval(seconds) }
}

@MainActor
struct RunModelTests {
    let clock = Clock()
    let store = InMemoryRunStore()
    let watch = MockWatchLink()

    private func makeModel() -> RunModel {
        let clock = clock
        return RunModel(watch: watch, store: store, now: { clock.now })
    }

    private func status(_ state: WatchActivityState?) -> WatchEvent {
        .update(WatchUpdate(time: clock.now, status: .init(state: state, activityStart: clock.now)))
    }

    private func heartRate(_ bpm: Int?, timerMs: Int? = nil) -> WatchEvent {
        .update(WatchUpdate(time: clock.now, live: .init(timerMs: timerMs, heartRate: bpm)))
    }

    private func statusStarted(_ state: WatchActivityState, secondsAgo: Double) -> WatchEvent {
        .update(WatchUpdate(time: clock.now, status: .init(state: state, activityStart: clock.now.addingTimeInterval(-secondsAgo))))
    }

    /// Advances the clock one second at a time, ticking the model each second.
    private func run(_ model: RunModel, seconds: Int) {
        for _ in 0..<seconds {
            clock.advance(1)
            model.tick()
        }
    }

    @Test func waitsUntilTheWatchRecords() {
        let model = makeModel()
        model.setSpeed(6.0)
        run(model, seconds: 10)
        #expect(model.phase == .waiting)
        #expect(model.distanceMeters == 0)
        #expect(model.record == nil)

        model.handle(status(.recording))
        #expect(model.phase == .recording)
        #expect(store.saved.count == 1)
    }

    // MARK: Watch clock

    @Test func joiningLateBackdatesToTheWatchStart() throws {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(statusStarted(.recording, secondsAgo: 60))
        #expect(model.movingSeconds == 60)
        #expect(model.currentLap.movingSeconds == 60)
        #expect(abs(model.distanceMeters / RunModel.metersPerMile - 0.1) < 0.0001)
        #expect(model.clockMatchesWatch)
        #expect(model.record?.startedAt == clock.now.addingTimeInterval(-60))
        // The saved events start at the watch's start too, so the summary agrees with the live screen.
        run(model, seconds: 30)
        model.handle(status(.finished))
        let record = try #require(model.record)
        #expect(RunAnalysis(record).movingSeconds == 90)
        #expect(model.movingSeconds == 90)
    }

    @Test func liveDataJoinedLateUsesTheWatchTimer() {
        let model = makeModel()
        model.handle(heartRate(120, timerMs: 45_000))
        #expect(model.phase == .recording)
        #expect(model.movingSeconds == 45)
    }

    @Test func followsTheWatchTimerWhenItDrifts() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 100)
        model.handle(heartRate(140, timerMs: 103_000))
        #expect(model.movingSeconds == 103)
        model.handle(heartRate(140, timerMs: 98_000))
        #expect(model.movingSeconds == 98)
    }

    @Test func smallTimerDifferencesAreIgnored() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 100)
        model.handle(heartRate(140, timerMs: 100_900))
        #expect(model.movingSeconds == 100)
    }

    @Test func implausibleWatchStartIsIgnored() {
        let model = makeModel()
        model.handle(statusStarted(.recording, secondsAgo: 10 * 3600))
        #expect(model.movingSeconds == 0)
    }

    @Test func savesUnrecognizedWatchMessagesDuringTheRun() throws {
        let model = makeModel()
        let message = WatchMessage(time: clock.now, command: 0x09, payload: Data([0x00]))
        model.handle(.unrecognized(message))
        #expect(model.record == nil)
        model.handle(status(.recording))
        model.handle(.unrecognized(message))
        #expect(model.record?.watchMessages == [message])
        #expect(message.hex == "09 00")
        let json = try RunExport.json(for: try #require(model.record))
        #expect(String(decoding: json, as: UTF8.self).contains("\"watchMessages\""))
    }

    private func watchLap(_ number: Int) -> WatchEvent {
        .update(WatchUpdate(time: clock.now, live: .init(lap: .init(number: number, durationMs: nil))))
    }

    @Test func lapsWhenTheWatchLaps() throws {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 45)
        model.handle(watchLap(1))
        model.handle(watchLap(1))
        #expect(model.laps.count == 2)
        #expect(model.previousLap?.movingSeconds == 45)
        let lapEvent = try #require(model.record?.events.last { $0.kind == .lap })
        #expect(lapEvent.value == 1)
    }

    @Test func tappingLapRightAfterAWatchLapCountsOnce() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 30)
        model.handle(watchLap(1))
        run(model, seconds: 2)
        model.lap()
        #expect(model.laps.count == 2)
        run(model, seconds: 20)
        model.lap()
        #expect(model.laps.count == 3)
    }

    @Test func watchLapRightAfterATapCountsOnce() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 30)
        model.lap()
        run(model, seconds: 2)
        model.handle(watchLap(1))
        #expect(model.laps.count == 2)
        run(model, seconds: 20)
        model.handle(watchLap(2))
        #expect(model.laps.count == 3)
    }

    @Test func doubleTapMakesOneLap() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 30)
        model.lap()
        model.lap()
        #expect(model.laps.count == 2)
    }

    /// From the 2026-11-19 run: two taps while paused, then the watch's lap 10 s after resuming.
    @Test func tapsWhilePausedMergeWithTheWatchLapAfterResuming() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 60)
        model.handle(status(.paused))
        run(model, seconds: 15)
        model.lap()
        clock.advance(1)
        model.lap()
        run(model, seconds: 15)
        model.handle(status(.recording))
        run(model, seconds: 10)
        model.handle(watchLap(2))
        #expect(model.laps.count == 2)
        #expect(model.laps.allSatisfy { $0.movingSeconds > 0 })
    }

    @Test func closeCorosHintHidesOnceHeartRateOutlastsTheDropTime() {
        let model = makeModel()
        model.handle(status(.recording))
        model.corosOpened(automatic: true)
        model.handle(heartRate(130))
        #expect(model.showCloseCorosHint)
        for _ in 0..<185 {
            clock.advance(1)
            model.handle(heartRate(130))
            model.tick()
        }
        #expect(!model.showCloseCorosHint)
    }

    // MARK: Intervals

    private let twoReps = IntervalPlan(reps: 2, workSeconds: 60, workMph: 9.0, restSeconds: 30, restMph: 1.0)

    @Test func intervalsRunWorkRestWorkThenCoolDown() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 120)
        model.startIntervals(twoReps)
        #expect(model.mph == 9.0)
        #expect(model.laps.count == 2)
        #expect(model.intervalAnnouncement?.text == "Rep 1 of 2")
        run(model, seconds: 60)
        #expect(model.mph == 1.0)
        #expect(model.intervals?.segment.kind == .rest)
        #expect(model.intervalAnnouncement?.text == "Rest")
        run(model, seconds: 30)
        #expect(model.mph == 9.0)
        #expect(model.intervalAnnouncement?.text == "Rep 2 of 2")
        run(model, seconds: 60)
        #expect(model.intervals == nil)
        #expect(model.mph == 1.0)
        #expect(model.intervalAnnouncement?.text == "Intervals done")
        // Warm-up, rep 1, rest, rep 2, cool-down.
        #expect(model.laps.count == 5)
        #expect(model.laps[1].movingSeconds == 60)
        #expect(model.laps[2].movingSeconds == 30)
    }

    @Test func eachRepStartsAtTheSpeedTheLastRepEndedOn() {
        let model = makeModel()
        model.handle(status(.recording))
        model.startIntervals(twoReps)
        run(model, seconds: 30)
        model.adjustSpeed(by: 0.1)
        model.adjustSpeed(by: 0.1)
        run(model, seconds: 30)
        #expect(model.mph == 1.0)
        model.adjustSpeed(by: 0.5)
        run(model, seconds: 30)
        #expect(model.mph == 9.2)
        run(model, seconds: 60)
        // The cool-down uses the rest speed as it was last set.
        #expect(model.mph == 1.5)
    }

    @Test func pausingTheWatchPausesTheCountdown() {
        let model = makeModel()
        model.handle(status(.recording))
        model.startIntervals(twoReps)
        run(model, seconds: 40)
        model.handle(status(.paused))
        run(model, seconds: 120)
        #expect(model.intervals?.segment.kind == .work)
        #expect(model.intervalRemaining == .seconds(20))
        model.handle(status(.recording))
        run(model, seconds: 20)
        #expect(model.intervals?.segment.kind == .rest)
    }

    @Test func importedWorkoutRunsWarmUpRepsAndCoolDown() throws {
        let plan = try CorosWorkoutImport.plan(from: Data(CorosWorkoutImportTests.subT.utf8), restMph: 1.0)
        let model = makeModel()
        model.handle(status(.recording))
        model.startIntervals(plan)
        #expect(model.mph == 5.8)
        #expect(model.intervalAnnouncement?.text == "Warm up")
        run(model, seconds: 870)
        #expect(model.mph == 8.8)
        #expect(model.intervalAnnouncement?.text == "Rep 1 of 5")
        run(model, seconds: 300)
        // No target on COROS rests, so the rest speed.
        #expect(model.mph == 1.0)
        run(model, seconds: 4 * 360 + 300 + 60)
        #expect(model.intervals?.segment.kind == .coolDown)
        #expect(model.mph == 5.8)
        run(model, seconds: 870)
        #expect(model.intervals == nil)
        #expect(model.intervalAnnouncement?.text == "Workout done")
        // Ends with its own cool-down, so the speed stays.
        #expect(model.mph == 5.8)
    }

    @Test func distanceStepsEndOnDistanceAndOpenStepsOnLap() throws {
        let plan = try CorosWorkoutImport.plan(from: Data(CorosWorkoutImportTests.mileRepeats.utf8), restMph: 1.0)
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        model.startIntervals(plan)
        // Open warm-up: keeps the current speed until LAP.
        run(model, seconds: 600)
        #expect(model.intervals?.segment.kind == .warmUp)
        #expect(model.intervalRemaining == .open)
        model.lap()
        #expect(model.intervals?.segment.kind == .work)
        #expect(model.mph == 9.6)
        // A mile at 9.6 mph is 375 s.
        run(model, seconds: 370)
        #expect(model.intervals?.segment.kind == .work)
        run(model, seconds: 6)
        #expect(model.intervals?.segment.kind == .rest)
    }

    @Test func workoutChosenBeforeTheRunStartsWithIt() {
        let model = makeModel()
        model.startIntervals(twoReps)
        #expect(model.intervals == nil)
        #expect(model.queuedWorkout == twoReps)
        model.handle(status(.recording))
        #expect(model.queuedWorkout == nil)
        #expect(model.intervals?.segment.kind == .work)
        #expect(model.mph == 9.0)
        // No empty lap before the first step.
        #expect(model.laps.count == 1)
    }

    @Test func countsDownTheLastThreeSeconds() {
        let model = makeModel()
        model.handle(status(.recording))
        model.startIntervals(twoReps)
        run(model, seconds: 56)
        #expect(model.intervalCountdown == 0)
        run(model, seconds: 3)
        #expect(model.intervalCountdown == 3)
    }

    @Test func asksToCloseCorosOnceHeartRateArrives() {
        let model = makeModel()
        model.handle(status(.recording))
        #expect(!model.showCloseCorosHint)
        model.corosOpened(automatic: true)
        #expect(!model.showCloseCorosHint)
        model.handle(heartRate(130))
        #expect(model.showCloseCorosHint)
        model.dismissCloseCorosHint()
        #expect(!model.showCloseCorosHint)
        model.corosOpened(automatic: false)
        #expect(model.showCloseCorosHint)
    }

    private func watchData(lapMs: Int? = nil, distanceCm: Int? = nil) -> WatchEvent {
        .update(WatchUpdate(time: clock.now, live: .init(lapTimeMs: lapMs, distanceCm: distanceCm)))
    }

    @Test func lapTimeFollowsTheWatchAfterAWatchLap() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 60)
        model.handle(watchLap(1))
        run(model, seconds: 10)
        // The watch's lap began 3 s earlier than TreadPod noticed.
        model.handle(watchData(lapMs: 13_000))
        #expect(model.currentLap.movingSeconds == 13)
        #expect(model.previousLap?.movingSeconds == 57)
        #expect(model.movingSeconds == 70)
    }

    @Test func lapTimeIgnoresTheWatchAfterAnAppOnlyLap() {
        let model = makeModel()
        model.handle(status(.recording))
        run(model, seconds: 60)
        model.lap()
        run(model, seconds: 10)
        model.handle(watchData(lapMs: 70_000))
        #expect(model.currentLap.movingSeconds == 10)
    }

    @Test func savesTheWatchDistance() throws {
        let model = makeModel()
        model.handle(status(.recording))
        model.handle(watchData(distanceCm: 2_370))
        #expect(model.watchDistanceMeters == 23.7)
        let json = try RunExport.json(for: try #require(model.record))
        #expect(String(decoding: json, as: UTF8.self).contains("\"watchDistanceMiles\""))
    }

    // MARK: Heart-rate details

    @Test func trendComparesWithTenSecondsAgo() {
        let model = makeModel()
        model.handle(status(.recording))
        for bpm in stride(from: 130, through: 150, by: 1) {
            model.handle(heartRate(bpm))
            clock.advance(1)
            model.tick()
        }
        #expect(model.heartRateTrend == .rising)
    }

    @Test func timeInCurrentZone() {
        let model = makeModel()
        let zones = HeartRateZones(maxHeartRate: 200)
        model.handle(status(.recording))
        for bpm in [125, 125, 145, 145, 145, 145] {
            model.handle(heartRate(bpm))
            clock.advance(1)
            model.tick()
        }
        #expect(model.secondsInCurrentZone(zones) == 3)
    }

    @Test func previousLapAfterALap() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        #expect(model.previousLap == nil)
        run(model, seconds: 60)
        model.lap()
        #expect(model.previousLap?.movingSeconds == 60)
    }

    // MARK: Opening COROS

    @Test func opensCorosWhenRecordingWithoutHeartRate() {
        let model = makeModel()
        model.handle(status(.recording))
        #expect(!model.needsCorosOpen)
        run(model, seconds: 3)
        #expect(model.needsCorosOpen)
        model.corosOpened(automatic: true)
        #expect(!model.needsCorosOpen)
        run(model, seconds: 30)
        #expect(model.needsCorosOpen)
        model.corosOpened(automatic: true)
        run(model, seconds: 60)
        #expect(!model.needsCorosOpen)
    }

    @Test func doesNotOpenCorosWithHeartRate() {
        let model = makeModel()
        model.handle(status(.recording))
        for _ in 0..<5 {
            model.handle(heartRate(130))
            clock.advance(1)
            model.tick()
        }
        #expect(!model.needsCorosOpen)
    }

    @Test func liveDataStartsARunJoinedLate() {
        let model = makeModel()
        model.handle(heartRate(120))
        #expect(model.phase == .recording)
        #expect(model.heartRate == 120)
    }

    @Test func tenMinutesAtSixMphIsOneMile() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 600)
        #expect(abs(model.distanceMeters / RunModel.metersPerMile - 1.0) < 0.0001)
        #expect(model.movingSeconds == 600)
    }

    @Test func pausedTimeDoesNotCount() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 60)
        model.handle(status(.paused))
        run(model, seconds: 30)
        #expect(model.movingSeconds == 60)
        model.handle(status(.recording))
        run(model, seconds: 60)
        #expect(model.movingSeconds == 120)
        #expect(model.currentLap.movingSeconds == 120)
    }

    @Test func longGapsAreCapped() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        clock.advance(30)
        model.tick()
        #expect(model.movingSeconds == RunModel.maxTickGap)
    }

    @Test func lapsSplitTimeDistanceAndHeartRate() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        model.handle(heartRate(140))
        model.handle(heartRate(150))
        run(model, seconds: 120)
        model.lap()
        model.setSpeed(8.0)
        model.handle(heartRate(170))
        run(model, seconds: 60)

        #expect(model.laps.count == 2)
        #expect(model.laps[0].averageHeartRate == 145)
        #expect(model.laps[0].movingSeconds == 120)
        #expect(abs((model.laps[0].secondsPerMile ?? 0) - 600) < 0.01)  // 6.0 mph = 10:00 /mi
        #expect(model.currentLap.averageHeartRate == 170)
        #expect(abs((model.currentLap.secondsPerMile ?? 0) - 450) < 0.01)  // 8.0 mph = 7:30 /mi
    }

    @Test func heartRateWhilePausedIsNotAveraged() {
        let model = makeModel()
        model.handle(status(.recording))
        model.handle(heartRate(150))
        model.handle(status(.paused))
        model.handle(heartRate(90))
        #expect(model.currentLap.averageHeartRate == 150)
        #expect(model.heartRate == 90)
    }

    @Test func heartRateGoesStale() {
        let model = makeModel()
        model.handle(status(.recording))
        model.handle(heartRate(150))
        run(model, seconds: 6)
        #expect(model.heartRate == nil)
    }

    @Test func noHeartRateBeforeFirstReading() {
        let model = makeModel()
        model.handle(status(.recording))
        model.handle(heartRate(nil))
        #expect(model.heartRate == nil)
        #expect(model.currentLap.averageHeartRate == nil)
    }

    @Test func finishSavesTheRunWithEvents() throws {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        clock.advance(10)
        model.setSpeed(6.5)
        model.adjustIncline(by: 1.0)
        model.lap()
        model.handle(status(.finished))

        #expect(model.phase == .finished)
        let saved = try #require(store.saved.last)
        #expect(saved.endedAt == clock.now)
        #expect(saved.events.map(\.kind) == [.recording, .speed, .incline, .speed, .incline, .lap, .finished])
        #expect(saved.events[3].value == 6.5)
        #expect(saved.events[4].value == 1.0)
    }

    @Test func endRunFromThePhone() {
        let model = makeModel()
        model.handle(status(.recording))
        model.endRun()
        #expect(model.phase == .finished)
        #expect(store.saved.last?.endedAt != nil)
    }

    @Test func nextRunStartsFresh() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.handle(status(.recording))
        run(model, seconds: 60)
        model.handle(status(.finished))
        let first = model.record?.id

        // The watch keeps sending stateless status messages after a run finishes.
        model.handle(status(nil))
        #expect(model.phase == .finished)

        model.handle(status(.recording))
        #expect(model.phase == .recording)
        #expect(model.record?.id != first)
        #expect(model.distanceMeters == 0)
        #expect(store.saved.count == 2)
    }

    @Test func speedAndInclineStayInRange() {
        let model = makeModel()
        model.setSpeed(6.0)
        model.adjustSpeed(by: 0.1)
        model.adjustSpeed(by: 0.1)
        #expect(model.mph == 6.2)
        model.setSpeed(0.1)
        model.adjustSpeed(by: -0.1)
        model.adjustSpeed(by: -0.1)
        #expect(model.mph == 0)
        model.setSpeed(99)
        #expect(model.mph == RunModel.speedRange.upperBound)
        model.adjustIncline(by: -0.5)
        #expect(model.incline == 0)
        model.adjustIncline(by: 0.5)
        model.adjustIncline(by: 0.5)
        #expect(model.incline == 1.0)
    }

    @Test func restDropsToRestSpeedAndResumes() {
        let model = makeModel()
        model.handle(status(.recording))
        model.setSpeed(8.0)
        model.toggleRest(restSpeed: 1.0)
        #expect(model.mph == 1.0)
        #expect(model.isResting)
        #expect(model.speedBeforeRest == 8.0)
        model.toggleRest(restSpeed: 1.0)
        #expect(model.mph == 8.0)
        #expect(!model.isResting)
        let speeds = model.record?.events.filter { $0.kind == .speed }.compactMap(\.value)
        #expect(speeds == [0, 8.0, 1.0, 8.0])
    }

    @Test func pickingASpeedEndsTheRest() {
        let model = makeModel()
        model.setSpeed(8.0)
        model.toggleRest(restSpeed: 1.0)
        model.setSpeed(9.0)
        #expect(!model.isResting)
        model.toggleRest(restSpeed: 1.0)
        #expect(model.speedBeforeRest == 9.0)
    }

    @Test func lapIgnoredWhenNotRunning() {
        let model = makeModel()
        model.lap()
        #expect(model.laps.count == 1)
    }
}

@MainActor
struct FileRunStoreTests {
    @Test func savesReadableJSON() throws {
        let directory = URL.temporaryDirectory.appending(path: "runs-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileRunStore(directory: directory)
        var run = RunRecord(startedAt: Date(timeIntervalSince1970: 1_800_000_000))
        run.events = [RunEvent(time: run.startedAt, kind: .speed, value: 6.5)]
        try store.save(run)
        run.distanceMeters = 100
        try store.save(run)

        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        #expect(files.count == 1)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let loaded = try decoder.decode(RunRecord.self, from: Data(contentsOf: files[0]))
        #expect(loaded.events == run.events)
        #expect(loaded.distanceMeters == 100)
    }
}
