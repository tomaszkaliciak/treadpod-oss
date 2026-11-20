import Foundation
import Testing
@testable import TreadPod

/// Byte layouts must match `pi-pod/tests/test_protocol.py`.
struct PodProtocolTests {
    @Test func encodesSetSpeed() {
        // 6.0 mph = 2.68224 m/s -> 687 = 0x02AF
        #expect([UInt8](PodProtocol.setSpeed(metersPerSecond: 6.0 * 0.44704)) == [0x01, 0xAF, 0x02])
    }

    @Test func clampsSetSpeed() {
        #expect([UInt8](PodProtocol.setSpeed(metersPerSecond: -1)) == [0x01, 0, 0])
        #expect([UInt8](PodProtocol.setSpeed(metersPerSecond: 1000)) == [0x01, 0xFF, 0xFF])
    }

    @Test func decodesState() throws {
        let state = try #require(PodProtocol.decodeState(Data([0x01, 0x01, 0xAF, 0x02, 0x39, 0x30, 0x00, 0x00])))
        #expect(state.watchSubscribed)
        #expect(abs(state.metersPerSecond - 2.68359375) < 0.0001)
        #expect(state.totalDistanceMeters == 1234.5)
    }

    @Test func rejectsShortOrUnknownState() {
        #expect(PodProtocol.decodeState(Data([0x01, 0x00, 0x00])) == nil)
        #expect(PodProtocol.decodeState(Data([0x02, 0, 0, 0, 0, 0, 0, 0])) == nil)
    }
}

struct PodInclineTests {
    @Test func encodesSetIncline() {
        #expect(PodProtocol.setIncline(percent: 2.5) == Data([0x02, 0x19, 0x00]))
        #expect(PodProtocol.setIncline(percent: -1) == Data([0x02, 0xF6, 0xFF]))
    }

    @Test func decodesTreadmillSubscribed() throws {
        let state = try #require(PodProtocol.decodeState(Data([0x01, 0x03, 0, 0, 0, 0, 0, 0])))
        #expect(state.watchSubscribed)
        #expect(state.treadmillSubscribed)
    }
}

@MainActor
struct RunModelPodTests {
    @Test func sendsInclineChangesToThePod() {
        let pod = MockPodLink()
        let model = RunModel(watch: MockWatchLink(), store: InMemoryRunStore(), pod: pod)
        model.setPodEnabled(true)
        model.adjustIncline(by: 0.5)
        model.adjustIncline(by: 0.5)
        #expect(pod.inclines == [0, 0.5, 1.0])
    }

    @Test func sendsSpeedChangesToThePod() {
        let pod = MockPodLink()
        let model = RunModel(watch: MockWatchLink(), store: InMemoryRunStore(), pod: pod)
        model.setSpeed(6.0)
        model.adjustSpeed(by: 0.1)
        model.toggleRest(restSpeed: 1.0)
        model.toggleRest(restSpeed: 1.0)
        #expect(pod.speeds == [6.0, 6.1, 1.0, 6.1])
    }

    @Test func enablingStartsThePodWithTheCurrentSpeed() {
        let pod = MockPodLink()
        let model = RunModel(watch: MockWatchLink(), store: InMemoryRunStore(), pod: pod)
        model.setSpeed(7.5)
        model.setPodEnabled(true)
        #expect(pod.started)
        #expect(pod.speeds.last == 7.5)
        model.setPodEnabled(false)
        #expect(!pod.started)
    }
}
