import Foundation
import Testing
@testable import TreadPod

/// Fixtures are trimmed copies of real responses from COROS's program endpoint (2026-11-19).
struct CorosWorkoutImportTests {
    static let subT = """
    {"result":"0000","message":"OK","data":{"name":"Sub-T 6x5 min","exercises":[
    {"id":"100000000000000041","groupId":"0","isGroup":false,"sortNo":16777216,"exerciseType":1,"sets":1,"targetType":2,"targetValue":870,"intensityType":3,"intensityValue":347968,"intensityValueExtend":423154},
    {"id":"100000000000000042","groupId":"0","isGroup":true,"sortNo":33554432,"exerciseType":0,"sets":5,"targetType":2,"targetValue":360,"intensityType":0,"intensityValue":0,"intensityValueExtend":0},
    {"id":"100000000000000044","groupId":"100000000000000042","isGroup":false,"sortNo":33619968,"exerciseType":2,"sets":1,"targetType":2,"targetValue":300,"intensityType":3,"intensityValue":239228,"intensityValueExtend":270296},
    {"id":"100000000000000045","groupId":"100000000000000042","isGroup":false,"sortNo":33685504,"exerciseType":4,"sets":1,"targetType":2,"targetValue":60,"intensityType":0,"intensityValue":0,"intensityValueExtend":0},
    {"id":"100000000000000043","groupId":"0","isGroup":false,"sortNo":50331648,"exerciseType":3,"sets":1,"targetType":2,"targetValue":870,"intensityType":3,"intensityValue":347968,"intensityValueExtend":423154}]}}
    """

    static let mileRepeats = """
    {"result":"0000","message":"OK","data":{"name":"5 x mile","exercises":[
    {"id":"200000000000000044","groupId":"0","isGroup":false,"sortNo":1,"exerciseType":1,"sets":1,"targetType":1,"targetValue":0,"intensityType":0},
    {"id":"200000000000000045","groupId":"0","isGroup":true,"sortNo":2,"exerciseType":0,"sets":5,"targetType":0,"targetValue":0,"intensityType":0},
    {"id":"200000000000000047","groupId":"200000000000000045","isGroup":false,"sortNo":3,"exerciseType":2,"sets":1,"targetType":5,"targetValue":160934,"intensityType":3,"intensityValue":223072,"intensityValueExtend":242335},
    {"id":"200000000000000048","groupId":"200000000000000045","isGroup":false,"sortNo":4,"exerciseType":4,"sets":1,"targetType":2,"targetValue":135,"intensityType":0},
    {"id":"200000000000000046","groupId":"0","isGroup":false,"sortNo":5,"exerciseType":3,"sets":1,"targetType":1,"targetValue":0,"intensityType":0}]}}
    """

    @Test func readsBothLinkForms() throws {
        let share = try #require(CorosWorkoutImport.programID(
            in: "https://globalsharepage.coros.com/share/training/program/123456789012345678/region-1-time-1700000000"))
        #expect(share.id == "123456789012345678")
        #expect(share.region == "1")
        let hub = try #require(CorosWorkoutImport.programID(
            in: "Sub-T https://t.coros.com/workout-program?programId=123456789012345678&region=2"))
        #expect(hub.id == "123456789012345678")
        #expect(hub.region == "2")
        #expect(CorosWorkoutImport.programID(in: "https://example.com/nothing") == nil)
    }

    @Test func convertsTimedWorkoutWithRepeats() throws {
        let plan = try CorosWorkoutImport.plan(from: Data(Self.subT.utf8), restMph: 1.0)
        #expect(plan.name == "Sub-T 6x5 min")
        #expect(plan.segments.count == 12)  // warm-up, 5 × (rep, rest), cool-down
        #expect(plan.reps == 5)
        let warmUp = plan.segments[0]
        #expect(warmUp.kind == .warmUp && warmUp.length == .seconds(870) && warmUp.mph == 5.8)
        let rep = plan.segments[1]
        #expect(rep.kind == .work && rep.length == .seconds(300) && rep.mph == 8.8 && rep.rep == 1)
        #expect(plan.segments[2].kind == .rest && plan.segments[2].mph == nil)
        #expect(plan.segments[9].rep == 5)
        #expect(plan.segments.last?.kind == .coolDown)
        #expect(plan.finishMph == nil)
        #expect(plan.segments.reduce(0) { $0 + ($1.seconds ?? 0) } == 3540)  // COROS estimate: 59:00
    }

    @Test func convertsDistanceAndLapButtonSteps() throws {
        let plan = try CorosWorkoutImport.plan(from: Data(Self.mileRepeats.utf8), restMph: 1.2)
        #expect(plan.segments.first?.length == .open)
        #expect(plan.segments[1].length == .meters(1609.34))
        #expect(plan.segments[1].mph == 9.6)
        #expect(plan.segments[2].length == .seconds(135))
        #expect(plan.segments.last?.length == .open)
        #expect(plan.restMph == 1.2)
    }

    @Test func reportsCorosErrors() {
        let failure = #"{"result":"1019","message":"not exist","data":null}"#
        #expect(throws: CorosWorkoutImport.ImportError.notFound("not exist")) {
            try CorosWorkoutImport.plan(from: Data(failure.utf8), restMph: 1.0)
        }
    }

    @Test func summarizesRepeats() throws {
        let plan = try CorosWorkoutImport.plan(from: Data(Self.subT.utf8), restMph: 1.0)
        #expect(WorkoutSummary.lines(for: plan) == [
            "Warm-up 14:30 · 5.8", "5 × Rep 5:00 · 8.8 / Rest 1:00", "Cool-down 14:30 · 5.8",
        ])
        let simple = IntervalPlan(reps: 3, workSeconds: 300, workMph: 9.0, restSeconds: 120, restMph: 1.0)
        #expect(WorkoutSummary.lines(for: simple) == ["3 × Rep 5:00 · 9.0 / Rest 2:00 · 1.0"])
    }
}
