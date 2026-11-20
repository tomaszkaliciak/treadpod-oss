@preconcurrency import CoreBluetooth
import Foundation

/// The TreadPod control service on the Raspberry Pi footpod. Mirrors `pi-pod/treadpod_pod/protocol.py`.
enum PodProtocol {
    static let rscService = CBUUID(string: "1814")
    static let controlService = CBUUID(string: "0C4A0001-ED83-436F-9057-82D1F677073A")
    /// Phone writes commands here.
    static let command = CBUUID(string: "0C4A0002-ED83-436F-9057-82D1F677073A")
    /// Pod reports its state here once a second.
    static let state = CBUUID(string: "0C4A0003-ED83-436F-9057-82D1F677073A")

    /// `01 <uint16 LE speed, 1/256 m/s>`: the same units as the RSC Measurement.
    static func setSpeed(metersPerSecond: Double) -> Data {
        let speed = UInt16(clamping: Int((max(metersPerSecond, 0) * 256).rounded()))
        var data = Data([0x01])
        withUnsafeBytes(of: speed.littleEndian) { data.append(contentsOf: $0) }
        return data
    }

    /// `02 <int16 LE incline, 0.1 % grade>`. The Pi passes it to the watch as treadmill data.
    static func setIncline(percent: Double) -> Data {
        let incline = Int16(clamping: Int((percent * 10).rounded()))
        var data = Data([0x02])
        withUnsafeBytes(of: incline.littleEndian) { data.append(contentsOf: $0) }
        return data
    }

    struct State: Equatable, Sendable {
        var watchSubscribed: Bool
        /// The watch is reading the Pi's treadmill data (speed and incline).
        var treadmillSubscribed: Bool = false
        var metersPerSecond: Double
        var totalDistanceMeters: Double
    }

    /// `<version 1> <flags> <uint16 speed, 1/256 m/s> <uint32 distance, 0.1 m>`; flags bit 0 = watch reads the
    /// footpod, bit 1 = watch reads treadmill data.
    static func decodeState(_ data: Data) -> State? {
        let bytes = [UInt8](data)
        guard bytes.count >= 8, bytes[0] == 1 else { return nil }
        let speed = UInt16(bytes[2]) | UInt16(bytes[3]) << 8
        let distance = UInt32(bytes[4]) | UInt32(bytes[5]) << 8 | UInt32(bytes[6]) << 16 | UInt32(bytes[7]) << 24
        return State(
            watchSubscribed: bytes[1] & 0x01 != 0,
            treadmillSubscribed: bytes[1] & 0x02 != 0,
            metersPerSecond: Double(speed) / 256,
            totalDistanceMeters: Double(distance) / 10)
    }
}
