import SwiftUI

/// Picks a workout to run: one from the library (imported from COROS or saved here), or simple reps.
struct IntervalSetupView: View {
    @AppStorage(SettingsKey.intervalReps) private var reps = 3
    @AppStorage(SettingsKey.intervalWorkSeconds) private var workSeconds = 300.0
    @AppStorage(SettingsKey.intervalWorkMph) private var workMph = 9.0
    @AppStorage(SettingsKey.intervalRestSeconds) private var restSeconds = 120.0
    @AppStorage(SettingsKey.intervalRestMph) private var restMph = 1.0
    @AppStorage(SettingsKey.restSpeed) private var restSpeed = SpeedPresets.defaultRestSpeed
    @Environment(\.dismiss) private var dismiss
    @State private var library: [IntervalPlan] = []
    @State private var importing = false
    @State private var importError: String?
    @State private var savedSimple = false
    /// Set while COROS workouts are being re-fetched, and when that failed, so the list says it's a saved copy.
    @State private var refreshing = false
    @State private var refreshFailed = false
    @State private var starting: String?
    /// False before a run: picking a workout then queues it to start with the run.
    var startsNow = true
    let onStart: (IntervalPlan) -> Void

    private var simplePlan: IntervalPlan {
        var plan = IntervalPlan(reps: reps, workSeconds: workSeconds, workMph: workMph, restSeconds: restSeconds,
                                restMph: restMph)
        plan.name = "\(reps) × \(Format.duration(workSeconds)) at \(Speed.text(workMph))"
        return plan
    }

    var body: some View {
        NavigationStack {
            Form {
                librarySection
                corosSection
                simpleSections
            }
            .navigationTitle(startsNow ? "Start workout" : "Choose workout")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                if !library.isEmpty { ToolbarItem(placement: .primaryAction) { EditButton() } }
            }
        }
        .preferredColorScheme(.dark)
        .task {
            library = WorkoutLibrary.shared.load()
            await refreshFromCoros()
        }
    }

    // MARK: Library

    private var librarySection: some View {
        Section {
            if library.isEmpty {
                Text("No saved workouts yet. Add one from COROS below, or save a simple interval set.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
            ForEach(Array(library.enumerated()), id: \.offset) { _, workout in
                Button { Task { await start(workout) } } label: {
                    HStack {
                        LibraryRow(workout: workout)
                        if starting != nil, starting == workout.corosProgramID { ProgressView() }
                    }
                }
                .buttonStyle(.plain)
                .disabled(starting != nil)
            }
            .onDelete { library = WorkoutLibrary.shared.remove(at: $0) }
        } header: {
            Text("Library")
        } footer: {
            if !library.isEmpty {
                let tap = startsNow ? "Tap a workout to start it." : "Tap a workout to use it for this run; it starts when the watch does."
                let status = refreshing ? " Checking COROS for changes…"
                    : refreshFailed ? " Couldn't reach COROS, so COROS workouts are the last saved copies."
                    : " COROS workouts are up to date with COROS."
                let hasCoros = library.contains { $0.corosProgramID != nil }
                Text(tap + (hasCoros ? status : ""))
            }
        }
    }

    /// Re-fetches every COROS workout so the list matches COROS. Keeps the saved copy of any that fail.
    private func refreshFromCoros() async {
        let saved = library.filter { $0.corosProgramID != nil }
        guard !saved.isEmpty else { return }
        refreshing = true
        defer { refreshing = false }
        var failed = false
        for workout in saved {
            if let fresh = await latest(workout) {
                library = WorkoutLibrary.shared.update(fresh)
            } else {
                failed = true
            }
        }
        refreshFailed = failed
    }

    /// The latest version of a COROS workout, or nil if COROS can't be reached.
    private func latest(_ workout: IntervalPlan) async -> IntervalPlan? {
        guard let id = workout.corosProgramID else { return nil }
        return try? await CorosWorkoutImport.fetch(programID: id, region: workout.corosRegion ?? "1", restMph: restSpeed)
    }

    /// Starts a workout, fetching COROS workouts fresh first; falls back to the saved copy when offline.
    private func start(_ workout: IntervalPlan) async {
        var plan = workout
        if workout.corosProgramID != nil {
            starting = workout.corosProgramID
            if let fresh = await latest(workout) {
                plan = fresh
                library = WorkoutLibrary.shared.update(fresh)
            }
            starting = nil
        }
        // Rests without a target follow the rest speed set in TreadPod.
        if plan.corosProgramID != nil { plan.restMph = restSpeed }
        onStart(plan)
        dismiss()
    }

    // MARK: COROS

    private var corosSection: some View {
        Section {
            Button {
                Task { await paste() }
            } label: {
                HStack {
                    Label("Paste COROS workout link", systemImage: "doc.on.clipboard")
                    if importing { Spacer(); ProgressView() }
                }
            }
            .disabled(importing)
            if let importError {
                Text(importError).font(.footnote).foregroundStyle(.red)
            }
        } header: {
            Text("Add from COROS")
        } footer: {
            Text("In COROS, open the workout, tap Share and copy the link, or share it straight to TreadPod. Adding the same workout again updates it. Each step starts at the middle of its pace range; rests without a target use your rest speed. Reps and rests then pick up the speed the last one ended on.")
        }
    }

    private func paste() async {
        importError = nil
        let pasteboard = UIPasteboard.general
        guard let text = pasteboard.url?.absoluteString ?? pasteboard.string, !text.isEmpty else {
            importError = "Nothing to paste. Copy the workout's share link in COROS first."
            return
        }
        importing = true
        defer { importing = false }
        do {
            let plan = try await CorosWorkoutImport.fetch(from: text, restMph: restSpeed)
            library = WorkoutLibrary.shared.add(plan)
        } catch {
            importError = error.localizedDescription
        }
    }

    // MARK: Simple reps

    @ViewBuilder
    private var simpleSections: some View {
        Section {
            Stepper(value: $reps, in: IntervalPlan.repsRange) {
                LabeledContent("Reps", value: "\(reps)")
            }
            Stepper(value: $workSeconds, in: IntervalPlan.secondsRange, step: 15) {
                LabeledContent("Work time", value: Format.duration(workSeconds))
            }
            Stepper(value: $workMph, in: SpeedPresets.range, step: 0.1) {
                LabeledContent("Work speed", value: "\(Speed.text(workMph)) mph")
            }
            Stepper(value: $restSeconds, in: IntervalPlan.secondsRange, step: 15) {
                LabeledContent("Rest time", value: Format.duration(restSeconds))
            }
            Stepper(value: $restMph, in: SpeedPresets.restRange, step: 0.1) {
                LabeledContent("Rest speed", value: "\(Speed.text(restMph)) mph")
            }
            Button {
                library = WorkoutLibrary.shared.add(simplePlan)
                savedSimple = true
            } label: {
                Label(savedSimple ? "Saved to library" : "Save to library", systemImage: savedSimple ? "checkmark" : "plus")
            }
            .disabled(savedSimple)
            .onChange(of: simplePlan) { savedSimple = false }
            Button {
                onStart(simplePlan)
                dismiss()
            } label: {
                Text(startsNow ? "Start \(reps) × \(Format.duration(workSeconds))" : "Use \(reps) × \(Format.duration(workSeconds)) for this run")
                    .font(.headline).frame(maxWidth: .infinity)
            }
        } header: {
            Text("Simple intervals")
        } footer: {
            Text("Starting laps and sets the work speed. Each rep then starts at the speed you ended the last rep on, and each rest at the speed you ended the last rest on. Pausing the watch pauses the countdown.")
        }
    }
}

/// A library entry: name and a short outline of the steps.
private struct LibraryRow: View {
    let workout: IntervalPlan

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(workout.name ?? "Workout").font(.headline)
                if workout.corosProgramID != nil {
                    Text("COROS").font(.caption2.weight(.bold)).padding(.horizontal, 5).padding(.vertical, 2)
                        .background(.quaternary, in: Capsule())
                }
            }
            ForEach(Array(WorkoutSummary.lines(for: workout).enumerated()), id: \.offset) { _, line in
                Text(line).font(.callout.monospacedDigit()).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

/// A short text outline of a workout, grouping repeats: "Warm-up 14:30 · 5.8", "5 × Rep 5:00 · 8.8 / Rest 1:00".
enum WorkoutSummary {
    static func lines(for plan: IntervalPlan) -> [String] {
        var lines: [String] = []
        var index = 0
        let steps = plan.segments
        while index < steps.count {
            // Find the shortest block starting here that repeats back to back (work + rest pairs, usually).
            var matched = false
            for size in stride(from: 1, through: min(4, (steps.count - index) / 2), by: 1) {
                let block = Array(steps[index..<index + size])
                var count = 1
                while index + (count + 1) * size <= steps.count,
                      zip(steps[index + count * size..<index + (count + 1) * size], block)
                          .allSatisfy({ $0.kind == $1.kind && $0.length == $1.length && $0.mph == $1.mph }) {
                    count += 1
                }
                // Also take a trailing partial repeat (the last rep without its rest).
                if count > 1 {
                    lines.append("\(count) × " + block.map(describe).joined(separator: " / "))
                    index += count * size
                    if index < steps.count, size > 1, steps[index].kind == block[0].kind,
                       steps[index].length == block[0].length, steps[index].mph == block[0].mph {
                        lines[lines.count - 1] = "\(count + 1) × " + block.map(describe).joined(separator: " / ")
                        index += 1
                    }
                    matched = true
                    break
                }
            }
            if !matched {
                lines.append(describe(steps[index]))
                index += 1
            }
        }
        return lines
    }

    private static func describe(_ step: IntervalPlan.Segment) -> String {
        let name: String = switch step.kind {
        case .warmUp: "Warm-up"
        case .coolDown: "Cool-down"
        case .rest: "Rest"
        case .work: "Rep"
        }
        let length: String = switch step.length {
        case .seconds(let value): Format.duration(value)
        case .meters(let value): "\(Format.miles(value)) mi"
        case .open: "to LAP"
        }
        return "\(name) \(length)" + (step.mph.map { " · \(Speed.text($0))" } ?? "")
    }
}
