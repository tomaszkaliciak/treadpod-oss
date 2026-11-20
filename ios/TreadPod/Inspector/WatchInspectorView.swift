import SwiftUI

struct WatchInspectorView: View {
    @State private var inspector = WatchInspector()
    @State private var copied = false

    var body: some View {
        NavigationStack {
            List {
                Section("Status") {
                    Text(statusText).font(.callout.monospaced())
                }
                if case .connected = inspector.phase {
                    Section("Listening test") {
                        Button("Listen to all channels") { inspector.listenToAll() }
                        Button("Start live data (sends 1 command)") { inspector.sendStartLiveData() }
                            .tint(.orange)
                        Button("Query 0c (sends 1 command)") { inspector.sendQuery0C() }
                            .tint(.orange)
                        Text("\(inspector.messages.count) messages received")
                            .font(.callout.monospaced())
                        ForEach(Array(inspector.messages.suffix(8).enumerated()), id: \.offset) { _, message in
                            Text(message).font(.caption2.monospaced())
                        }
                    }
                }
                Section("Connected devices") {
                    if inspector.devices.isEmpty {
                        Text("None found. Make sure the watch is connected to the COROS app.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(inspector.devices) { device in
                        Button("Inspect \(device.name)") { inspector.inspect(device) }
                    }
                }
                ForEach(inspector.services) { service in
                    Section("\(service.uuid) \(service.name == service.uuid ? "" : service.name)") {
                        ForEach(service.characteristics) { c in
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(c.uuid) \(c.name == c.uuid ? "" : c.name)").font(.caption.monospaced().bold())
                                Text("[\(c.properties)]\(c.listening.map { "  listening: \($0)" } ?? "")\(c.updates > 0 ? "  updates: \(c.updates)" : "")")
                                    .font(.caption2.monospaced()).foregroundStyle(.secondary)
                                if let value = c.value {
                                    Text(value).font(.caption2.monospaced()).textSelection(.enabled)
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Watch inspector")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Search") { inspector.start() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button(copied ? "Copied" : "Copy report") {
                        UIPasteboard.general.string = inspector.report
                        inspector.logReport()
                        copied = true
                    }
                }
            }
            .onAppear { inspector.start() }
            .onDisappear { inspector.stop() }
        }
    }

    private var statusText: String {
        switch inspector.phase {
        case .idle: "Starting"
        case .bluetoothUnavailable(let message): message
        case .searched: "Searched. Pick a device to inspect."
        case .connecting(let name): "Attaching to \(name)"
        case .connected(let name): "Attached to \(name)"
        case .failed(let message): message
        }
    }
}
