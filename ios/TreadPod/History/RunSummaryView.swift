import Charts
import SwiftUI

/// One run: totals, heart rate and speed over time, time in zones, and laps.
struct RunSummaryView: View {
    let run: RunRecord
    @AppStorage(SettingsKey.maxHeartRate) private var maxHeartRate = HeartRateZones.defaultMaxHeartRate
    @State private var copied = false

    private var analysis: RunAnalysis { RunAnalysis(run) }
    private var zones: HeartRateZones { HeartRateZones(maxHeartRate: maxHeartRate) }

    var body: some View {
        let analysis = analysis
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                totals(analysis)
                if !analysis.heartRate.isEmpty {
                    section("Heart rate") { heartRateChart(analysis) }
                    section("Time in zones") { zoneBars(analysis) }
                }
                if !analysis.speedSegments.isEmpty {
                    section("Speed") { speedChart(analysis) }
                }
                section("Laps") { lapTable(analysis) }
                Text("Saved in Files › TreadPod › Runs. Merging into the watch's activity comes next.")
                    .font(.footnote)
                    .foregroundStyle(Theme.secondary)
            }
            .padding()
        }
        .background(Theme.background)
        .foregroundStyle(.white)
        .navigationTitle(run.startedAt.formatted(.dateTime.weekday(.wide).month().day()))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { shareMenu }
        }
        .sensoryFeedback(.success, trigger: copied) { _, new in new }
    }

    /// Share the run with the Claude app (or anywhere): the full file, or a readable summary.
    private var shareMenu: some View {
        let summary = RunExport.summaryText(for: run, zones: zones)
        return Menu {
            ShareLink(item: RunFile(run: run), preview: SharePreview(RunExport.fileName(for: run))) {
                Label("Share run file", systemImage: "doc")
            }
            ShareLink(item: summary, preview: SharePreview("Run summary")) {
                Label("Share summary text", systemImage: "text.alignleft")
            }
            Button(copied ? "Copied" : "Copy summary", systemImage: "doc.on.doc") {
                UIPasteboard.general.string = summary
                copied = true
            }
        } label: {
            Image(systemName: "square.and.arrow.up")
        }
    }

    // MARK: Sections

    private func totals(_ analysis: RunAnalysis) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(run.startedAt.formatted(date: .omitted, time: .shortened))
                .font(.subheadline)
                .foregroundStyle(Theme.secondary)
            Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 14) {
                GridRow {
                    Stat(label: "Time", value: Format.duration(analysis.movingSeconds), large: true)
                    Stat(label: "Miles", value: Format.miles(analysis.distanceMeters), large: true)
                }
                GridRow {
                    Stat(label: "Avg pace", value: analysis.secondsPerMile.map { "\(Format.pace($0)) /mi" } ?? "--")
                    Stat(label: "Laps", value: "\(analysis.laps.count)")
                }
                GridRow {
                    Stat(label: "Avg ♥", value: analysis.averageHeartRate.map(String.init) ?? "--")
                    Stat(label: "Max ♥", value: analysis.maxHeartRate.map(String.init) ?? "--")
                }
            }
        }
    }

    private func heartRateChart(_ analysis: RunAnalysis) -> some View {
        Chart(analysis.heartRate, id: \.time) { sample in
            LineMark(x: .value("Time", sample.time), y: .value("bpm", sample.bpm))
                .foregroundStyle(Theme.accent(forZone: 5))
                .interpolationMethod(.monotone)
        }
        .chartYScale(domain: .automatic(includesZero: false))
        .frame(height: 160)
    }

    private func zoneBars(_ analysis: RunAnalysis) -> some View {
        let seconds = analysis.secondsInZones(zones)
        let total = max(seconds.values.reduce(0, +), 1)
        return VStack(spacing: 8) {
            ForEach((1...5).reversed(), id: \.self) { zone in
                let value = seconds[zone] ?? 0
                HStack(spacing: 10) {
                    Text("Z\(zone)").font(Theme.label).foregroundStyle(Theme.accent(forZone: zone)).frame(width: 30, alignment: .leading)
                    GeometryReader { proxy in
                        Capsule().fill(Theme.raised)
                            .overlay(alignment: .leading) {
                                Capsule().fill(Theme.accent(forZone: zone))
                                    .frame(width: proxy.size.width * value / total)
                            }
                    }
                    .frame(height: 10)
                    Text(Format.duration(value)).font(Theme.number(18, weight: .semibold)).frame(width: 54, alignment: .trailing)
                }
            }
        }
    }

    private func speedChart(_ analysis: RunAnalysis) -> some View {
        Chart {
            ForEach(Array(analysis.speedSegments.enumerated()), id: \.offset) { _, segment in
                RectangleMark(
                    xStart: .value("Start", segment.start), xEnd: .value("End", segment.end),
                    yStart: .value("mph", 0), yEnd: .value("mph", segment.mph))
                    .foregroundStyle(Theme.accent(forZone: 1).opacity(0.75))
            }
        }
        .frame(height: 120)
    }

    private func lapTable(_ analysis: RunAnalysis) -> some View {
        Grid(alignment: .trailing, horizontalSpacing: 12, verticalSpacing: 10) {
            GridRow {
                FieldLabel("Lap").gridColumnAlignment(.leading)
                FieldLabel("Time")
                FieldLabel("Mi")
                FieldLabel("Pace")
                FieldLabel("Avg ♥")
            }
            ForEach(analysis.laps) { lap in
                GridRow {
                    Text("\(lap.number)").foregroundStyle(Theme.secondary)
                    Text(Format.duration(lap.movingSeconds))
                    Text(Format.miles(lap.distanceMeters))
                    Text(lap.secondsPerMile.map(Format.pace) ?? "--")
                    Text(lap.averageHeartRate.map(String.init) ?? "--")
                        .foregroundStyle(lap.averageHeartRate.map { Theme.accent(forZone: zones.zone(for: $0)) } ?? .white)
                }
                .font(Theme.number(22, weight: .semibold))
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func section(_ title: String, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            FieldLabel(title)
            content()
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Theme.panel, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }
}

private struct Stat: View {
    let label: String
    let value: String
    var large = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            FieldLabel(label)
            Text(value).font(Theme.number(large ? 56 : 32, weight: large ? .bold : .semibold))
        }
    }
}

extension RunSummaryView {
    /// A 20-minute interval run for previews.
    nonisolated static var sampleRun: RunRecord {
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        var run = RunRecord(startedAt: start)
        func at(_ seconds: Double) -> Date { start.addingTimeInterval(seconds) }
        run.events = [
            RunEvent(time: at(0), kind: .recording), RunEvent(time: at(0), kind: .speed, value: 6.5),
            RunEvent(time: at(300), kind: .lap), RunEvent(time: at(300), kind: .speed, value: 9.0),
            RunEvent(time: at(480), kind: .lap), RunEvent(time: at(480), kind: .speed, value: 1.0),
            RunEvent(time: at(600), kind: .lap), RunEvent(time: at(600), kind: .speed, value: 9.0),
            RunEvent(time: at(780), kind: .lap), RunEvent(time: at(780), kind: .speed, value: 6.0),
            RunEvent(time: at(1200), kind: .finished),
        ]
        run.endedAt = at(1200)
        run.heartRate = stride(from: 0.0, to: 1200, by: 5).map { t in
            let effort = (t > 300 && t < 480) || (t > 600 && t < 780) ? 172.0 : (t > 480 && t < 600 ? 128 : 148)
            return HeartRateSample(time: at(t), bpm: Int(effort + 4 * sin(t / 40)))
        }
        return run
    }
}

#Preview {
    NavigationStack { RunSummaryView(run: RunSummaryView.sampleRun) }
}
