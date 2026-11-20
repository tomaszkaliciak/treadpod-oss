import Foundation

enum PodStatus: Equatable, Sendable {
    case starting
    case bluetoothOff
    case unauthorized
    case unsupported
    case failed(String)
    case advertising
    case connected
}

/// A Bluetooth running footpod the watch can pair with.
@MainActor
protocol Footpod: AnyObject {
    /// Status changes, starting with the current status. Single consumer.
    var statusUpdates: AsyncStream<PodStatus> { get }
    func start()
    func send(_ measurement: RSCMeasurement)
}
