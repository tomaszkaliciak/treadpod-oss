import SwiftUI

struct SettingsView: View {
    @AppStorage(SettingsKey.presetMinimum) private var presetMinimum = SpeedPresets.standard.minimum
    @AppStorage(SettingsKey.presetMaximum) private var presetMaximum = SpeedPresets.standard.maximum
    @AppStorage(SettingsKey.presetStep) private var presetStep = SpeedPresets.standard.step
    @AppStorage(SettingsKey.maxHeartRate) private var maxHeartRate = HeartRateZones.defaultMaxHeartRate
    @AppStorage(SettingsKey.restSpeed) private var restSpeed = SpeedPresets.defaultRestSpeed
    @AppStorage(SettingsKey.usePiPod) private var usePiPod = false
    @AppStorage(SettingsKey.showIncline) private var showIncline = true
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focusedField: SpeedField?

    private enum SpeedField { case minimum, maximum }
    /// Re-runs the one-time Open COROS shortcut setup.
    let onSetUpShortcut: () -> Void

    private var presets: SpeedPresets { SpeedPresets(minimum: presetMinimum, maximum: presetMaximum, step: presetStep) }
    private var zones: HeartRateZones { HeartRateZones(maxHeartRate: maxHeartRate) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    speedField("Lowest", value: $presetMinimum,
                               range: SpeedPresets.range.lowerBound...presetMaximum, field: .minimum)
                    speedField("Highest", value: $presetMaximum,
                               range: presetMinimum...SpeedPresets.range.upperBound, field: .maximum)
                    Picker("Step", selection: $presetStep) {
                        ForEach(SpeedPresets.steps, id: \.self) { Text(Speed.text($0)).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    Text(presets.values.map(Speed.text).joined(separator: "  ·  "))
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.secondary)
                } header: {
                    Text("Speed buttons")
                } footer: {
                    Text("Up to \(SpeedPresets.maxCount) buttons, five per row. On the run screen, − and + change speed by 0.1 mph.")
                }

                Section {
                    Stepper(value: $restSpeed, in: SpeedPresets.restRange, step: 0.1) {
                        LabeledContent("Rest speed", value: "\(Speed.text(restSpeed)) mph")
                    }
                } header: {
                    Text("Rest intervals")
                } footer: {
                    Text("REST drops to this speed. Tap RESUME to go back to the speed you were running.")
                }

                Section {
                    Toggle("Show incline", isOn: $showIncline)
                } header: {
                    Text("Run screen")
                } footer: {
                    Text("Turn off if your treadmill stays flat, to give the run screen more room.")
                }

                Section {
                    Stepper(value: $maxHeartRate, in: HeartRateZones.maxHeartRateRange) {
                        LabeledContent("Max heart rate", value: "\(maxHeartRate) bpm")
                    }
                    ForEach(1...5, id: \.self) { zone in
                        HStack {
                            Circle().fill(Theme.accent(forZone: zone)).frame(width: 12, height: 12)
                            Text("Zone \(zone)")
                            Spacer()
                            Text(zoneRange(zone)).monospacedDigit().foregroundStyle(.secondary)
                        }
                    }
                } header: {
                    Text("Heart-rate zones")
                } footer: {
                    Text("Zones are 60, 70, 80 and 90% of max heart rate. The run screen's color follows your zone.")
                }

                Section {
                    Toggle("Send speed to Pi footpod", isOn: $usePiPod)
                } header: {
                    Text("Live pace on the watch")
                } footer: {
                    Text("Sends your tapped speed to the TreadPod Raspberry Pi, which the watch reads as a footpod. Pair the watch with the \"TreadPod\" footpod sensor once.")
                }

                Section {
                    Button("Set up Open COROS shortcut again") {
                        dismiss()
                        onSetUpShortcut()
                    }
                } footer: {
                    Text("Use this if Open COROS says the shortcut can't be found.")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { focusedField = nil }
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    /// A speed you can type or step by 0.1. Typed values are rounded to 0.1 and kept in range.
    private func speedField(_ title: String, value: Binding<Double>, range: ClosedRange<Double>,
                            field: SpeedField) -> some View {
        let clamped = Binding<Double>(
            get: { value.wrappedValue },
            set: { value.wrappedValue = min(max(($0 * 10).rounded() / 10, range.lowerBound), range.upperBound) })
        return HStack {
            Text(title)
            Spacer()
            TextField(title, value: clamped, format: .number.precision(.fractionLength(1)))
                .keyboardType(.decimalPad)
                .multilineTextAlignment(.trailing)
                .monospacedDigit()
                .focused($focusedField, equals: field)
                .frame(width: 56)
            Text("mph").foregroundStyle(.secondary)
            Stepper(title, value: clamped, in: range, step: 0.1)
                .labelsHidden()
        }
    }

    private func zoneRange(_ zone: Int) -> String {
        let low = zones.lowerBound(ofZone: zone)
        guard zone < 5 else { return "\(low)+ bpm" }
        let high = zones.lowerBound(ofZone: zone + 1) - 1
        return zone == 1 ? "below \(high + 1) bpm" : "\(low)–\(high) bpm"
    }
}

enum Speed {
    static func text(_ mph: Double) -> String {
        mph.formatted(.number.precision(.fractionLength(1)))
    }
}
