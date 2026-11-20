import Testing
@testable import TreadPod

struct SpeedPresetsTests {
    @Test func standardIsSixToTenAndAHalfByHalves() {
        #expect(SpeedPresets.standard.values == [6.0, 6.5, 7.0, 7.5, 8.0, 8.5, 9.0, 9.5, 10.0, 10.5])
    }

    @Test func everyStepFromMinimumToMaximum() {
        #expect(SpeedPresets(minimum: 6.0, maximum: 8.0, step: 0.5).values == [6.0, 6.5, 7.0, 7.5, 8.0])
        #expect(SpeedPresets(minimum: 3.0, maximum: 4.0, step: 0.2).values == [3.0, 3.2, 3.4, 3.6, 3.8, 4.0])
    }

    @Test func includesMaximumDespiteRounding() {
        #expect(SpeedPresets(minimum: 6.1, maximum: 6.4, step: 0.1).values == [6.1, 6.2, 6.3, 6.4])
    }

    @Test func swappedBoundsStillWork() {
        #expect(SpeedPresets(minimum: 8.0, maximum: 6.0, step: 1.0).values == [6.0, 7.0, 8.0])
    }

    @Test func cappedSoTinyStepsDontFloodTheScreen() {
        #expect(SpeedPresets(minimum: 0.5, maximum: 15, step: 0.1).values.count == SpeedPresets.maxCount)
    }

    @Test func maximumNotOnAStepIsLeftOut() {
        #expect(SpeedPresets(minimum: 6.0, maximum: 7.3, step: 0.5).values == [6.0, 6.5, 7.0])
    }
}

struct HeartRateZonesTests {
    let zones = HeartRateZones(maxHeartRate: 190)

    @Test func zonesByPercentOfMax() {
        #expect(zones.zone(for: 100) == 1)  // 53%
        #expect(zones.zone(for: 114) == 2)  // 60%
        #expect(zones.zone(for: 140) == 3)  // 74%
        #expect(zones.zone(for: 160) == 4)  // 84%
        #expect(zones.zone(for: 171) == 5)  // 90%
        #expect(zones.zone(for: 200) == 5)
    }

    @Test func lowerBounds() {
        #expect(zones.lowerBound(ofZone: 1) == 0)
        #expect(zones.lowerBound(ofZone: 2) == 114)
        #expect(zones.lowerBound(ofZone: 5) == 171)
    }
}
