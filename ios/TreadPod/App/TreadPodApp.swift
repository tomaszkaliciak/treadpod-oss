import SwiftUI

@main
struct TreadPodApp: App {
    private let model: RunModel
    private let store: RunStore

    init() {
        (model, store) = Self.makeModel()
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            // Launch with `-demoSummary` to see the run summary screen with sample data.
            if ProcessInfo.processInfo.arguments.contains("-demoSummary") {
                NavigationStack { RunSummaryView(run: RunSummaryView.sampleRun) }.preferredColorScheme(.dark)
            } else {
                RunView(model: model, store: store)
            }
            #else
            RunView(model: model, store: store)
            #endif
        }
    }

    @MainActor
    private static func makeModel() -> (RunModel, RunStore) {
        #if DEBUG
        // Launch with `-demo` to see the run screen with a fake watch (the simulator has no Bluetooth).
        // `-demoReady` stops before the run, `-demoNoHeartRate` runs without heart rate.
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("-demo") || arguments.contains("-demoReady") || arguments.contains("-demoNoHeartRate") {
            let store = InMemoryRunStore(runs: [RunSummaryView.sampleRun])
            let watch = DemoWatchLink(startRun: !arguments.contains("-demoReady"),
                                      sendHeartRate: !arguments.contains("-demoNoHeartRate"))
            let model = RunModel(watch: watch, store: store)
            if arguments.contains("-demoLibrary") {
                var subT = IntervalPlan(name: "Sub-T 6x5 min", segments: [
                    .init(kind: .warmUp, length: .seconds(870), mph: 5.8),
                ] + Array(repeating: [IntervalPlan.Segment(kind: .work, length: .seconds(300), mph: 8.8),
                                      .init(kind: .rest, length: .seconds(60), mph: nil)], count: 5).flatMap { $0 }
                  + [.init(kind: .coolDown, length: .seconds(870), mph: 5.8)], finishMph: nil, restMph: 1.0)
                subT.name = "Sub-T (saved copy)"
                subT.corosProgramID = "123456789012345678"
                var simple = IntervalPlan(reps: 3, workSeconds: 300, workMph: 9.0, restSeconds: 120, restMph: 1.0)
                simple.name = "3 × 5:00 at 9.0"
                WorkoutLibrary.shared.save([subT.numbered(), simple])
            }
            // `-demoIntervals` also starts a short interval plan (3 × 20 s, 10 s rest) a few seconds in.
            if arguments.contains("-demoIntervals") {
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(3))
                    model.startIntervals(IntervalPlan(reps: 3, workSeconds: 20, workMph: 9.0, restSeconds: 10, restMph: 1.0))
                }
            }
            return (model, store)
        }
        #endif
        let store = FileRunStore()
        return (RunModel(watch: CoreBluetoothWatchLink(), store: store, pod: CoreBluetoothPodLink()), store)
    }
}

#if DEBUG
/// Fake watch for the simulator: a run the watch started 42 seconds ago, with heart rate every second.
@MainActor
final class DemoWatchLink: WatchLink {
    let events: AsyncStream<WatchEvent>
    private let continuation: AsyncStream<WatchEvent>.Continuation
    private var task: Task<Void, Never>?
    private let startRun: Bool
    private let sendHeartRate: Bool

    init(startRun: Bool = true, sendHeartRate: Bool = true) {
        (events, continuation) = AsyncStream.makeStream()
        self.startRun = startRun
        self.sendHeartRate = sendHeartRate
    }

    func start() {
        continuation.yield(.state(.attached("COROS APEX Pro")))
        guard startRun else { return }
        let watchStart = Date.now.addingTimeInterval(-42)
        continuation.yield(.update(WatchUpdate(time: .now, status: .init(state: .recording, activityStart: watchStart))))
        guard sendHeartRate else { return }
        task = Task { [continuation] in
            var bpm = 138
            while !Task.isCancelled {
                bpm = min(max(bpm + Int.random(in: -2...3), 120), 175)
                let timerMs = Int(Date.now.timeIntervalSince(watchStart) * 1000)
                continuation.yield(.update(WatchUpdate(time: .now, live: .init(timerMs: timerMs, heartRate: bpm))))
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    func stop() { task?.cancel() }
}
#endif
