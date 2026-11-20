import Foundation
import Testing
@testable import TreadPod

struct RunAnalysisTests {
    let start = Date(timeIntervalSince1970: 1_800_000_000)
    private func at(_ seconds: Double) -> Date { start.addingTimeInterval(seconds) }

    @Test func lapsFromEvents() {
        var run = RunRecord(startedAt: start)
        run.events = [
            RunEvent(time: at(0), kind: .recording), RunEvent(time: at(0), kind: .speed, value: 6.0),
            RunEvent(time: at(600), kind: .lap), RunEvent(time: at(600), kind: .speed, value: 8.0),
            RunEvent(time: at(900), kind: .finished),
        ]
        run.endedAt = at(900)
        let analysis = RunAnalysis(run)
        #expect(analysis.laps.count == 2)
        #expect(analysis.laps[0].movingSeconds == 600)
        #expect(abs(analysis.laps[0].distanceMeters / RunModel.metersPerMile - 1.0) < 0.0001)
        #expect(abs((analysis.laps[0].secondsPerMile ?? 0) - 600) < 0.01)
        #expect(analysis.laps[1].movingSeconds == 300)
        #expect(abs((analysis.laps[1].secondsPerMile ?? 0) - 450) < 0.01)
        #expect(analysis.movingSeconds == 900)
        #expect(analysis.speedSegments.map(\.mph) == [6.0, 8.0])
    }

    @Test func pausedTimeAndHeartRateAreExcluded() {
        var run = RunRecord(startedAt: start)
        run.events = [
            RunEvent(time: at(0), kind: .recording), RunEvent(time: at(0), kind: .speed, value: 6.0),
            RunEvent(time: at(60), kind: .paused),
            RunEvent(time: at(90), kind: .recording),
            RunEvent(time: at(150), kind: .finished),
        ]
        run.endedAt = at(150)
        run.heartRate = [
            HeartRateSample(time: at(30), bpm: 140),
            HeartRateSample(time: at(75), bpm: 90),  // paused
            HeartRateSample(time: at(120), bpm: 160),
        ]
        let analysis = RunAnalysis(run)
        #expect(analysis.movingSeconds == 120)
        #expect(analysis.averageHeartRate == 150)
        #expect(analysis.maxHeartRate == 160)
        #expect(analysis.heartRate.count == 2)
    }

    @Test func heartRateGoesToTheRightLap() {
        var run = RunRecord(startedAt: start)
        run.events = [
            RunEvent(time: at(0), kind: .recording), RunEvent(time: at(0), kind: .speed, value: 6.0),
            RunEvent(time: at(100), kind: .lap),
            RunEvent(time: at(200), kind: .finished),
        ]
        run.endedAt = at(200)
        run.heartRate = [HeartRateSample(time: at(50), bpm: 140), HeartRateSample(time: at(150), bpm: 170)]
        let laps = RunAnalysis(run).laps
        #expect(laps[0].averageHeartRate == 140)
        #expect(laps[1].averageHeartRate == 170)
    }

    @Test func runStillInProgressEndsAtLastSample() {
        var run = RunRecord(startedAt: start)
        run.events = [RunEvent(time: at(0), kind: .recording), RunEvent(time: at(0), kind: .speed, value: 6.0)]
        run.heartRate = [HeartRateSample(time: at(300), bpm: 150)]
        #expect(RunAnalysis(run).movingSeconds == 300)
    }

    @Test func timeInZones() {
        var run = RunRecord(startedAt: start)
        run.events = [RunEvent(time: at(0), kind: .recording), RunEvent(time: at(10), kind: .finished)]
        run.endedAt = at(10)
        run.heartRate = (0..<10).map { HeartRateSample(time: at(Double($0)), bpm: $0 < 5 ? 120 : 175) }
        let seconds = RunAnalysis(run).secondsInZones(HeartRateZones(maxHeartRate: 190))
        #expect(seconds[2] == 5)
        #expect(seconds[5] == 5)
    }

    @Test func sampleRunMatchesItsDesign() {
        let analysis = RunAnalysis(RunSummaryView.sampleRun)
        #expect(analysis.laps.count == 5)
        #expect(analysis.movingSeconds == 1200)
    }
}

@MainActor
struct RunStoreLoadingTests {
    @Test func loadsNewestFirstAndDeletes() throws {
        let directory = URL.temporaryDirectory.appending(path: "runs-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileRunStore(directory: directory)
        let older = RunRecord(startedAt: Date(timeIntervalSince1970: 1_800_000_000))
        let newer = RunRecord(startedAt: Date(timeIntervalSince1970: 1_800_100_000))
        try store.save(older)
        try store.save(newer)
        try Data("not json".utf8).write(to: directory.appending(path: "broken.json"))

        #expect(try store.loadAll().map(\.id) == [newer.id, older.id])
        try store.delete(newer)
        #expect(try store.loadAll().map(\.id) == [older.id])
    }

    @Test func emptyWhenNothingSaved() throws {
        let store = FileRunStore(directory: URL.temporaryDirectory.appending(path: "none-\(UUID().uuidString)"))
        #expect(try store.loadAll().isEmpty)
    }
}
