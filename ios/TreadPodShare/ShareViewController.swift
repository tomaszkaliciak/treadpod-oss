import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// "TreadPod" in the share sheet: takes a COROS workout link, shows the workout, and saves it for TreadPod's
/// workout setup (through the app group).
@MainActor
final class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        let model = ShareModel(close: { [weak self] in
            self?.extensionContext?.completeRequest(returningItems: nil)
        })
        let host = UIHostingController(rootView: ShareView(model: model))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        Task { await model.load(from: providers) }
    }
}

@MainActor
@Observable
final class ShareModel {
    enum State {
        case loading
        case loaded(IntervalPlan)
        case failed(String)
    }

    private(set) var state: State = .loading
    let close: () -> Void

    init(close: @escaping () -> Void) {
        self.close = close
    }

    func load(from providers: [NSItemProvider]) async {
        guard let text = await sharedText(from: providers) else {
            state = .failed("TreadPod couldn't find a link in what was shared.")
            return
        }
        do {
            // Rests without a target use the rest speed set in TreadPod when the workout starts.
            state = .loaded(try await CorosWorkoutImport.fetch(from: text, restMph: 1.0))
        } catch CorosWorkoutImport.ImportError.notACorosLink {
            // Show what arrived, so a different link format from COROS can be added.
            let received = text.replacingOccurrences(of: "\n", with: " ").prefix(200)
            state = .failed("\(CorosWorkoutImport.ImportError.notACorosLink.localizedDescription)\n\nReceived: \(received)")
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    func save() {
        if case .loaded(let plan) = state { WorkoutLibrary.shared.add(plan) }
        close()
    }

    /// Everything shared as a link or text, joined. COROS shares the workout picture, its name as text and the
    /// link as separate items, so stopping at the first text found only gets the name.
    private func sharedText(from providers: [NSItemProvider]) async -> String? {
        var parts: [String] = []
        for provider in providers {
            for type in [UTType.url, UTType.plainText] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
                guard let item = try? await provider.loadItem(forTypeIdentifier: type.identifier) else { continue }
                if let url = item as? URL { parts.append(url.absoluteString) }
                else if let string = item as? String { parts.append(string) }
                else if let data = item as? Data { parts.append(String(decoding: data, as: UTF8.self)) }
            }
        }
        return parts.isEmpty ? nil : parts.joined(separator: "\n")
    }
}

struct ShareView: View {
    let model: ShareModel

    var body: some View {
        NavigationStack {
            Group {
                switch model.state {
                case .loading:
                    ProgressView("Getting the workout from COROS")
                case .failed(let message):
                    ContentUnavailableView("Couldn't import", systemImage: "exclamationmark.triangle",
                                           description: Text(message))
                case .loaded(let plan):
                    List {
                        Section {
                            ForEach(Array(plan.segments.enumerated()), id: \.offset) { _, step in
                                HStack {
                                    Text(Self.name(step))
                                    Spacer()
                                    Text(Self.detail(step)).monospacedDigit().foregroundStyle(.secondary)
                                }
                            }
                        } header: {
                            Text(plan.name ?? "COROS workout")
                        } footer: {
                            Text("Saves to your TreadPod workout library, under Choose a workout. Sharing it again later updates it.")
                        }
                    }
                }
            }
            .navigationTitle("Add to TreadPod")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.close() } }
                ToolbarItem(placement: .confirmationAction) {
                    if case .loaded = model.state { Button("Save") { model.save() } }
                }
            }
        }
    }

    private static func name(_ step: IntervalPlan.Segment) -> String {
        switch step.kind {
        case .warmUp: "Warm-up"
        case .coolDown: "Cool-down"
        case .rest: "Rest"
        case .work: "Rep \(step.rep)"
        }
    }

    private static func detail(_ step: IntervalPlan.Segment) -> String {
        let length: String = switch step.length {
        case .seconds(let value): String(format: "%d:%02d", Int(value) / 60, Int(value) % 60)
        case .meters(let value): String(format: "%.2f mi", value / 1609.344)
        case .open: "to lap"
        }
        return step.mph.map { length + String(format: " · %.1f mph", $0) } ?? length
    }
}
