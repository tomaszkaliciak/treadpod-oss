import Foundation

/// Stand-in footpod for previews and tests. Records everything sent to it.
@MainActor
final class MockFootpod: Footpod {
    let statusUpdates: AsyncStream<PodStatus>
    private let continuation: AsyncStream<PodStatus>.Continuation
    private(set) var started = false
    private(set) var sent: [RSCMeasurement] = []

    init(status: PodStatus = .connected) {
        (statusUpdates, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(8))
        continuation.yield(status)
    }

    func start() { started = true }
    func send(_ measurement: RSCMeasurement) { sent.append(measurement) }
    func emit(_ status: PodStatus) { continuation.yield(status) }
}
