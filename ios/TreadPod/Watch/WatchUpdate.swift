import Foundation

enum WatchActivityState: Equatable, Sendable {
    case recording
    case paused
    case finished
    case other(Int)

    init(code: UInt64) {
        switch code {
        case 2: self = .recording
        case 3: self = .paused
        case 4: self = .finished
        default: self = .other(Int(code))
        }
    }
}

/// One decoded `0d` message from the watch. It can carry live data, a status event, or both.
struct WatchUpdate: Equatable, Sendable {
    struct Live: Equatable, Sendable {
        /// Activity timer in milliseconds, if the message includes it.
        var timerMs: Int?
        /// Nil until the watch has a heart-rate reading.
        var heartRate: Int?
        /// The watch's lap time, when Lap Time is on its data screen.
        var lapTimeMs: Int?
        /// The watch's own distance estimate in cm, when Distance is on its data screen.
        var distanceCm: Int?
        /// Set when a lap was just pressed (or auto-lapped) on the watch.
        var lap: WatchLap?
    }

    /// A lap the watch just finished.
    struct WatchLap: Equatable, Sendable {
        /// The finished lap's number, from 1.
        var number: Int
        var durationMs: Int?
    }

    struct Status: Equatable, Sendable {
        /// Nil in the once-a-second messages the watch sends after a run finishes.
        var state: WatchActivityState?
        var activityStart: Date?
    }

    var time: Date
    var live: Live?
    var status: Status?
}

/// Picks out watch messages TreadPod doesn't fully understand, to save with the run.
/// Keeps every message that isn't live data, every status event (they only come on changes), and a live
/// message only when its set of items changes, so the once-a-second stream isn't saved over and over.
struct UnrecognizedMessageFilter {
    static let knownFields: Set<Int> = [1, 2, 5]
    private var lastLiveItems: Set<Int>?

    mutating func shouldKeep(_ message: CorosFrameAssembler.Message) -> Bool {
        guard message.command == CorosDecoder.liveDataCommand else { return true }
        let payload = [UInt8](message.payload)
        guard payload.count >= 2, let proto = ProtoMessage(Data(payload[2...])) else { return true }
        if proto.fields.contains(where: { !Self.knownFields.contains($0.number) }) { return true }
        if proto.message(2) != nil { return true }
        guard let live = proto.message(5) else { return false }
        let items = Set(live.messages(2).compactMap { $0.varint(1).map(Int.init) })
        defer { lastLiveItems = items }
        return items != lastLiveItems
    }
}

/// Decodes COROS `0d` messages (live data and status events).
/// See docs/coros-protocol.md for the format.
enum CorosDecoder {
    /// Watch timestamps count milliseconds from 2014-01-01 00:00 UTC.
    static let epoch = Date(timeIntervalSince1970: 1_388_534_400)
    static let liveDataCommand: UInt8 = 0x0D

    /// Live message types (field 1 of the live message).
    private enum LiveType {
        static let lap = 4
    }

    private enum Item {
        static let timer = 2
        static let lapTime = 5
        static let distance = 6
        static let heartRate = 42
    }

    static func date(fromWatchMilliseconds ms: UInt64) -> Date {
        epoch.addingTimeInterval(Double(ms) / 1000)
    }

    static func decode(_ message: CorosFrameAssembler.Message) -> WatchUpdate? {
        let payload = [UInt8](message.payload)
        guard message.command == liveDataCommand,
              payload.count >= 2, payload[0] == 0x06,
              Int(payload[1]) == payload.count - 2,
              let proto = ProtoMessage(Data(payload[2...])),
              let timestamp = proto.varint(1)
        else { return nil }

        var update = WatchUpdate(time: date(fromWatchMilliseconds: timestamp))

        if let liveMessage = proto.message(5) {
            var live = WatchUpdate.Live()
            if liveMessage.varint(1) == UInt64(LiveType.lap), let lap = liveMessage.message(4), let number = lap.varint(2) {
                live.lap = WatchUpdate.WatchLap(number: Int(number), durationMs: lap.varint(3).map(Int.init))
            }
            for item in liveMessage.messages(2) {
                guard let id = item.varint(1), let value = item.signed(2) else { continue }
                switch Int(id) {
                case Item.timer: live.timerMs = Int(value)
                case Item.heartRate: live.heartRate = Int(value)
                case Item.lapTime: live.lapTimeMs = Int(value)
                case Item.distance: live.distanceCm = Int(value)
                default: break
                }
            }
            update.live = live
        }

        if let statusMessage = proto.message(2) {
            update.status = WatchUpdate.Status(
                state: statusMessage.varint(3).map(WatchActivityState.init(code:)),
                activityStart: statusMessage.varint(4).map(date(fromWatchMilliseconds:)))
        }

        return update
    }
}
