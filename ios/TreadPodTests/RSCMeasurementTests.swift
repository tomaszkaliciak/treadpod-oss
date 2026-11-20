import Foundation
import Testing
@testable import TreadPod

struct RSCMeasurementTests {
    @Test func encodesLittleEndianFields() {
        // 6.0 mph = 2.68224 m/s -> 686.65 -> 687 = 0x02AF; 1234.5 m -> 12345 = 0x00003039
        let value = RSCMeasurement(metersPerSecond: 6.0 * 0.44704, cadence: 170, totalDistanceMeters: 1234.5)
        #expect([UInt8](value.encoded) == [0x02, 0xAF, 0x02, 170, 0x39, 0x30, 0x00, 0x00])
    }

    @Test func stoppedEncodesZeros() {
        let value = RSCMeasurement(metersPerSecond: 0, cadence: 0, totalDistanceMeters: 0)
        #expect([UInt8](value.encoded) == [0x02, 0, 0, 0, 0, 0, 0, 0])
    }

    @Test func clampsOutOfRangeValues() {
        let value = RSCMeasurement(metersPerSecond: 1000, cadence: 0, totalDistanceMeters: -5)
        #expect([UInt8](value.encoded) == [0x02, 0xFF, 0xFF, 0, 0, 0, 0, 0])
    }
}
