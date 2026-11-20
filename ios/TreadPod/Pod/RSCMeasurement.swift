import Foundation

/// One Running Speed and Cadence measurement (characteristic 0x2A53).
struct RSCMeasurement: Equatable, Sendable {
    static let metersPerSecondPerMph = 0.44704

    var metersPerSecond: Double
    var cadence: UInt8
    var totalDistanceMeters: Double

    /// Little-endian wire format: flags, speed (1/256 m/s), cadence (steps/min), total distance (0.1 m).
    var encoded: Data {
        let flags: UInt8 = 0x02 // total distance present
        let speed = UInt16(clamping: Int((max(metersPerSecond, 0) * 256).rounded()))
        let distance = UInt32(clamping: Int((max(totalDistanceMeters, 0) * 10).rounded(.down)))
        var data = Data([flags])
        withUnsafeBytes(of: speed.littleEndian) { data.append(contentsOf: $0) }
        data.append(cadence)
        withUnsafeBytes(of: distance.littleEndian) { data.append(contentsOf: $0) }
        return data
    }
}
