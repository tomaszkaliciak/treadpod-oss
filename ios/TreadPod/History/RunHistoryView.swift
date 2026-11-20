import SwiftUI

/// Saved runs, newest first. Tap one for its summary.
struct RunHistoryView: View {
    let store: RunStore
    @State private var runs: [RunRecord] = []
    @State private var loadError: String?
    @State private var pendingDelete: RunRecord?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if let loadError {
                    Text(loadError).foregroundStyle(Theme.danger)
                }
                ForEach(runs) { run in
                    NavigationLink(value: run.id) {
                        RunRow(run: run, analysis: RunAnalysis(run))
                    }
                    .listRowBackground(Theme.panel)
                    .swipeActions {
                        Button("Delete", systemImage: "trash", role: .destructive) { pendingDelete = run }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .overlay {
                if runs.isEmpty && loadError == nil {
                    ContentUnavailableView(
                        "No runs yet", systemImage: "figure.run.treadmill",
                        description: Text("Runs appear here once the watch starts recording."))
                }
            }
            .navigationTitle("Runs")
            .navigationDestination(for: UUID.self) { id in
                if let run = runs.first(where: { $0.id == id }) {
                    RunSummaryView(run: run)
                }
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .confirmationDialog(
                "Delete this run?", isPresented: .init(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }),
                titleVisibility: .visible
            ) {
                Button("Delete run", role: .destructive) {
                    if let run = pendingDelete { delete(run) }
                }
            } message: {
                Text("The run's file is removed from this phone. This can't be undone.")
            }
        }
        .preferredColorScheme(.dark)
        .task { load() }
    }

    private func load() {
        do {
            runs = try store.loadAll()
            loadError = nil
        } catch {
            loadError = "Couldn't load runs: \(error.localizedDescription)"
        }
    }

    private func delete(_ run: RunRecord) {
        do {
            try store.delete(run)
            runs.removeAll { $0.id == run.id }
        } catch {
            loadError = "Couldn't delete the run: \(error.localizedDescription)"
        }
        pendingDelete = nil
    }
}

private struct RunRow: View {
    let run: RunRecord
    let analysis: RunAnalysis

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(run.startedAt.formatted(.dateTime.weekday(.abbreviated).month().day().hour().minute()))
                .font(.headline)
            HStack(spacing: 16) {
                stat(Format.duration(analysis.movingSeconds), "time")
                stat(Format.miles(analysis.distanceMeters), "mi")
                stat(analysis.averageHeartRate.map(String.init) ?? "--", "avg ♥")
                stat("\(analysis.laps.count)", analysis.laps.count == 1 ? "lap" : "laps")
            }
        }
        .padding(.vertical, 4)
    }

    private func stat(_ value: String, _ label: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 3) {
            Text(value).font(Theme.number(22, weight: .semibold))
            Text(label).font(.caption).foregroundStyle(Theme.secondary)
        }
    }
}

#Preview {
    RunHistoryView(store: InMemoryRunStore(runs: [RunSummaryView.sampleRun]))
}
