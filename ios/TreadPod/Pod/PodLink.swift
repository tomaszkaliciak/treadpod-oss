import Foundation

enum PodLinkState: Equatable, Sendable {
    /// The Pi footpod is turned off in Settings.
    case off
    case bluetoothOff
    case unauthorized
    /// Looking for the Pi.
    case searching
    case connecting
    /// Connected to the Pi; `watch` is true once the watch is reading speed from it,
    /// `incline` once it's also reading the Pi's treadmill data.
    case connected(watch: Bool, incline: Bool = false)
    case failed(String)
}

/// The Raspberry Pi footpod. The phone sends it the tapped speed and the Pi relays it to the watch.
@MainActor
protocol PodLink: AnyObject {
    /// State changes. Single consumer.
    var states: AsyncStream<PodLinkState> { get }
    func start()
    func stop()
    /// The speed the Pi should report. Remembered and sent again after a reconnect.
    func setSpeed(mph: Double)
    /// The incline the Pi should report, in percent grade. Remembered like the speed.
    func setIncline(percent: Double)
}

/// Stand-in pod for previews and tests. Records every speed sent.
@MainActor
final class MockPodLink: PodLink {
    let states: AsyncStream<PodLinkState>
    private let continuation: AsyncStream<PodLinkState>.Continuation
    private(set) var started = false
    private(set) var speeds: [Double] = []
    private(set) var inclines: [Double] = []

    init() {
        (states, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(8))
    }

    func start() { started = true }
    func stop() { started = false }
    func setSpeed(mph: Double) { speeds.append(mph) }
    func setIncline(percent: Double) { inclines.append(percent) }
    func emit(_ state: PodLinkState) { continuation.yield(state) }
}
