import Foundation

enum WatchLinkState: Equatable, Sendable {
    case starting
    case bluetoothOff
    case unauthorized
    /// Looking for a COROS watch connected to this phone.
    case searching
    case attaching(String)
    case attached(String)
    case failed(String)
}

enum WatchEvent: Equatable, Sendable {
    case state(WatchLinkState)
    case update(WatchUpdate)
    /// A message TreadPod doesn't fully understand yet, kept with the run to work out new events.
    case unrecognized(WatchMessage)
}

/// Reads live data from the COROS watch over its existing connection to the phone. Listen only.
@MainActor
protocol WatchLink: AnyObject {
    /// Link state changes and decoded watch messages. Single consumer.
    var events: AsyncStream<WatchEvent> { get }
    func start()
    func stop()
}

/// Stand-in watch for previews and tests.
@MainActor
final class MockWatchLink: WatchLink {
    let events: AsyncStream<WatchEvent>
    private let continuation: AsyncStream<WatchEvent>.Continuation
    private(set) var started = false

    init(state: WatchLinkState = .attached("COROS APEX PRO")) {
        (events, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(32))
        continuation.yield(.state(state))
    }

    func start() { started = true }
    func stop() { started = false }
    func emit(_ event: WatchEvent) { continuation.yield(event) }
}
