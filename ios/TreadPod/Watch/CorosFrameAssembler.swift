import Foundation

/// Reassembles notifications from the COROS command channel into complete messages.
///
/// Each part is `[command][parts remaining][payload...]`. Long messages are split and the parts byte
/// counts down to 0. The last part ends with a check byte: the sum of every payload byte across all
/// parts, mod 256.
struct CorosFrameAssembler {
    struct Message: Equatable, Sendable {
        let command: UInt8
        let payload: Data
    }

    private var pendingCommand: UInt8?
    private var expectedPart: UInt8 = 0
    private var buffer: [UInt8] = []

    /// Adds one notification. Returns a message once it is complete and its check byte is valid.
    mutating func add(_ part: Data) -> Message? {
        let bytes = [UInt8](part)
        guard bytes.count >= 2 else { return nil }
        let command = bytes[0]
        let partsRemaining = bytes[1]
        let body = Array(bytes[2...])
        let continues = pendingCommand == command && partsRemaining == expectedPart

        if partsRemaining > 0 {
            buffer = continues ? buffer + body : body
            pendingCommand = command
            expectedPart = partsRemaining - 1
            return nil
        }

        defer { reset() }
        // A continuation looks the same as a new single-part message (`0d 00 ...`), so if gluing the
        // part onto an unfinished message fails the check, a part was lost: try this part on its own.
        if continues, let message = Self.verified(command: command, buffer + body) {
            return message
        }
        return Self.verified(command: command, body)
    }

    private static func verified(command: UInt8, _ bytes: [UInt8]) -> Message? {
        guard let check = bytes.last else { return nil }
        let payload = bytes.dropLast()
        guard payload.reduce(UInt8(0), { $0 &+ $1 }) == check else { return nil }
        return Message(command: command, payload: Data(payload))
    }

    private mutating func reset() {
        pendingCommand = nil
        expectedPart = 0
        buffer = []
    }
}
