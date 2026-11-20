import CoreTransferable
import Foundation
import UniformTypeIdentifiers

/// A run packaged for sharing (for example with the Claude app): raw events plus computed totals and laps,
/// with units in the field names so it reads without this app's code.
struct ExportedRun: Codable, Equatable, Sendable {
    struct Totals: Codable, Equatable, Sendable {
        var movingSeconds: Double
        var distanceMiles: Double
        var averagePaceSecondsPerMile: Double?
        var averageHeartRateBpm: Int?
        var maxHeartRateBpm: Int?
        var lapCount: Int

        // Explicit so missing values are written as null rather than left out.
        func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(movingSeconds, forKey: .movingSeconds)
            try c.encode(distanceMiles, forKey: .distanceMiles)
            try c.encode(averagePaceSecondsPerMile, forKey: .averagePaceSecondsPerMile)
            try c.encode(averageHeartRateBpm, forKey: .averageHeartRateBpm)
            try c.encode(maxHeartRateBpm, forKey: .maxHeartRateBpm)
            try c.encode(lapCount, forKey: .lapCount)
        }
    }

    struct LapExport: Codable, Equatable, Sendable {
        var number: Int
        var movingSeconds: Double
        var distanceMiles: Double
        var paceSecondsPerMile: Double?
        var averageHeartRateBpm: Int?
        var maxHeartRateBpm: Int?

        func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(number, forKey: .number)
            try c.encode(movingSeconds, forKey: .movingSeconds)
            try c.encode(distanceMiles, forKey: .distanceMiles)
            try c.encode(paceSecondsPerMile, forKey: .paceSecondsPerMile)
            try c.encode(averageHeartRateBpm, forKey: .averageHeartRateBpm)
            try c.encode(maxHeartRateBpm, forKey: .maxHeartRateBpm)
        }
    }

    var format = "treadpod-run-v1"
    var notes = "Times are ISO 8601. Speeds are mph; incline is percent grade. Only time while the watch was recording counts toward totals and laps. Distance comes from the speeds tapped in TreadPod, not the watch."
    var startedAt: Date
    var endedAt: Date?
    var watchActivityStart: Date?
    /// The watch's own distance estimate (from the wrist), for comparison. Null if the watch didn't send it.
    var watchDistanceMiles: Double?
    var totals: Totals
    var laps: [LapExport]
    var events: [RunEvent]
    var heartRate: [HeartRateSample]
    /// Raw watch messages TreadPod didn't fully understand, for working out new watch events.
    var watchMessages: [WatchMessage]

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(format, forKey: .format)
        try c.encode(notes, forKey: .notes)
        try c.encode(startedAt, forKey: .startedAt)
        try c.encode(endedAt, forKey: .endedAt)
        try c.encode(watchActivityStart, forKey: .watchActivityStart)
        try c.encode(watchDistanceMiles, forKey: .watchDistanceMiles)
        try c.encode(totals, forKey: .totals)
        try c.encode(laps, forKey: .laps)
        try c.encode(events, forKey: .events)
        try c.encode(heartRate, forKey: .heartRate)
        try c.encode(watchMessages, forKey: .watchMessages)
    }

    init(_ run: RunRecord) {
        let analysis = RunAnalysis(run)
        startedAt = run.startedAt
        endedAt = run.endedAt
        watchActivityStart = run.watchActivityStart
        watchMessages = run.watchMessages ?? []
        watchDistanceMiles = run.watchDistanceMeters.map { $0 / RunModel.metersPerMile }
        totals = Totals(
            movingSeconds: analysis.movingSeconds,
            distanceMiles: analysis.distanceMeters / RunModel.metersPerMile,
            averagePaceSecondsPerMile: analysis.secondsPerMile,
            averageHeartRateBpm: analysis.averageHeartRate,
            maxHeartRateBpm: analysis.maxHeartRate,
            lapCount: analysis.laps.count)
        laps = analysis.laps.map {
            LapExport(
                number: $0.number, movingSeconds: $0.movingSeconds,
                distanceMiles: $0.distanceMeters / RunModel.metersPerMile,
                paceSecondsPerMile: $0.secondsPerMile,
                averageHeartRateBpm: $0.averageHeartRate, maxHeartRateBpm: $0.maxHeartRate)
        }
        events = run.events
        heartRate = run.heartRate
    }
}

enum RunExport {
    static func fileName(for run: RunRecord) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd-HHmm"
        return "treadpod-run-\(formatter.string(from: run.startedAt)).json"
    }

    static func json(for run: RunRecord) throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return try encoder.encode(ExportedRun(run))
    }

    /// Writes the export to a temporary file for the share sheet.
    static func writeFile(for run: RunRecord) throws -> URL {
        let url = URL.temporaryDirectory.appending(path: fileName(for: run))
        try json(for: run).write(to: url, options: .atomic)
        return url
    }

    /// A readable Markdown summary for pasting into a chat.
    static func summaryText(for run: RunRecord, zones: HeartRateZones) -> String {
        let analysis = RunAnalysis(run)
        var lines: [String] = []
        lines.append("# Treadmill run, \(run.startedAt.formatted(date: .abbreviated, time: .shortened))")
        lines.append("")
        lines.append("- Time: \(Format.duration(analysis.movingSeconds)) (moving)")
        lines.append("- Distance: \(Format.miles(analysis.distanceMeters)) mi (from tapped speeds)")
        if let pace = analysis.secondsPerMile { lines.append("- Average pace: \(Format.pace(pace)) /mi") }
        if let average = analysis.averageHeartRate, let max = analysis.maxHeartRate {
            lines.append("- Heart rate: average \(average) bpm, max \(max) bpm")
        }
        lines.append("- Laps: \(analysis.laps.count)")
        lines.append("")
        lines.append("## Laps")
        lines.append("")
        lines.append("| Lap | Time | Miles | Pace /mi | Avg HR | Max HR |")
        lines.append("|---|---|---|---|---|---|")
        for lap in analysis.laps {
            lines.append("| \(lap.number) | \(Format.duration(lap.movingSeconds)) | \(Format.miles(lap.distanceMeters)) | "
                + "\(lap.secondsPerMile.map(Format.pace) ?? "-") | \(lap.averageHeartRate.map(String.init) ?? "-") | "
                + "\(lap.maxHeartRate.map(String.init) ?? "-") |")
        }
        if !analysis.heartRate.isEmpty {
            let seconds = analysis.secondsInZones(zones)
            lines.append("")
            lines.append("## Time in heart-rate zones (max HR \(zones.maxHeartRate))")
            lines.append("")
            for zone in 1...5 {
                lines.append("- Zone \(zone): \(Format.duration(seconds[zone] ?? 0))")
            }
        }
        let speedChanges = run.events.filter { $0.kind == .speed || $0.kind == .incline }
        if !speedChanges.isEmpty {
            lines.append("")
            lines.append("## Speed and incline changes")
            lines.append("")
            for event in speedChanges {
                let elapsed = Format.duration(max(event.time.timeIntervalSince(run.startedAt), 0))
                let value = event.value.map { $0.formatted(.number.precision(.fractionLength(1))) } ?? "?"
                lines.append("- \(elapsed): \(event.kind == .speed ? "\(value) mph" : "incline \(value)%")")
            }
        }
        return lines.joined(separator: "\n")
    }
}

/// Lets ShareLink create the JSON file only when the runner actually shares.
struct RunFile: Transferable {
    let run: RunRecord

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(exportedContentType: .json) { file in
            SentTransferredFile(try RunExport.writeFile(for: file.run))
        }
        .suggestedFileName { RunExport.fileName(for: $0.run) }
    }
}
