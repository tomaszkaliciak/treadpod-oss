import Foundation
import Testing
@testable import TreadPod

struct RunExportTests {
    let run = RunSummaryView.sampleRun

    @Test func jsonHasTotalsLapsAndRawData() throws {
        let data = try RunExport.json(for: run)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let exported = try decoder.decode(ExportedRun.self, from: data)
        #expect(exported.format == "treadpod-run-v1")
        #expect(exported.laps.count == 5)
        #expect(exported.totals.movingSeconds == 1200)
        #expect(abs(exported.laps[1].distanceMiles - 9.0 * 180 / 3600) < 0.0001)  // 3 min at 9 mph
        #expect(exported.events == run.events)
        #expect(exported.heartRate.count == run.heartRate.count)
    }

    @Test func missingValuesAreWrittenAsNull() throws {
        // A run with no speed tapped has no pace; lap and recording events have no value.
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var run = RunRecord(startedAt: start)
        run.events = [RunEvent(time: start, kind: .recording), RunEvent(time: start, kind: .speed, value: 0)]
        let json = try #require(String(data: try RunExport.json(for: run), encoding: .utf8))
        #expect(json.contains("\"averagePaceSecondsPerMile\" : null"))
        #expect(json.contains("\"paceSecondsPerMile\" : null"))
        #expect(json.contains("\"endedAt\" : null"))
        #expect(json.contains("\"value\" : null"))
        #expect(json.contains("\"averageHeartRateBpm\" : null"))
    }

    @Test func savedRunsWithNullsStillLoad() throws {
        let data = Data("""
        {"id":"7F1C2C2E-0000-4000-8000-000000000000","startedAt":"2026-11-18T19:42:49Z","endedAt":null,
         "watchActivityStart":null,"events":[{"time":"2026-11-18T19:42:49Z","kind":"lap","value":null}],
         "heartRate":[],"distanceMeters":0,"movingSeconds":0}
        """.utf8)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let run = try decoder.decode(RunRecord.self, from: data)
        #expect(run.events.first?.value == nil)
        #expect(run.endedAt == nil)
    }

    @Test func fileIsWrittenWithADatedName() throws {
        let url = try RunExport.writeFile(for: run)
        defer { try? FileManager.default.removeItem(at: url) }
        #expect(url.lastPathComponent.hasPrefix("treadpod-run-"))
        #expect(url.pathExtension == "json")
        #expect(FileManager.default.fileExists(atPath: url.path()))
    }

    @Test func summaryTextHasLapTableAndZones() {
        let text = RunExport.summaryText(for: run, zones: HeartRateZones(maxHeartRate: 190))
        #expect(text.contains("| Lap | Time | Miles | Pace /mi | Avg HR | Max HR |"))
        #expect(text.contains("| 2 | 3:00 | 0.45 | 6:40 |"))
        #expect(text.contains("Zone 5:"))
        #expect(text.contains("9.0 mph"))
    }
}
