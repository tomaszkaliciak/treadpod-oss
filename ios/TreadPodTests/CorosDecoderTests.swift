import Foundation
import Testing
@testable import TreadPod

/// Fixtures are real notifications captured from a COROS APEX Pro (firmware V 3.0808.0) on 2026-11-18.
struct CorosDecoderTests {
    private func bytes(_ hex: String) -> Data {
        Data(hex.split(separator: " ").map { UInt8($0, radix: 16)! })
    }

    private func decode(_ parts: String...) -> WatchUpdate? {
        var assembler = CorosFrameAssembler()
        var message: CorosFrameAssembler.Message?
        for part in parts { message = assembler.add(bytes(part)) }
        return message.flatMap(CorosDecoder.decode)
    }

    private func watchTime(_ ms: UInt64) -> Date {
        Date(timeIntervalSince1970: 1_388_534_400 + Double(ms) / 1000)
    }

    /// Dates built two different ways can differ by floating-point rounding.
    private func same(_ a: Date?, _ b: Date) -> Bool {
        guard let a else { return false }
        return abs(a.timeIntervalSince(b)) < 0.001
    }

    private func message(_ hex: String) -> CorosFrameAssembler.Message {
        var assembler = CorosFrameAssembler()
        return assembler.add(bytes(hex))!
    }

    @Test func unrecognizedFilterKeepsLiveDataOnlyWhenItsItemsChange() {
        var filter = UnrecognizedMessageFilter()
        let live = message("0d 00 06 20 08 d4 a0 bb a6 ea 0b 2a 17 08 01 12 06 08 02 10 f0 d4 04 12 05 08 2a 10 9a 01 12 04 08 0c 20 01 7b")
        let kept = (0..<3).map { _ in filter.shouldKeep(live) }
        #expect(kept == [true, false, false])
    }

    @Test func unrecognizedFilterKeepsStatusAndOtherCommands() {
        var filter = UnrecognizedMessageFilter()
        let status = message("0d 00 06 25 08 fc e5 e5 a6 ea 0b 12 15 08 01 10 01 20 f4 e0 e1 a6 ea 0b 42 02 58 01 4a 02 38 0f 52 00 1a 00 4a 03 0a 01 01 3a")
        let kept = [filter.shouldKeep(status), filter.shouldKeep(status), filter.shouldKeep(message("09 00 00"))]
        #expect(kept == [true, true, true])
    }

    /// Captured 2026-11-18 after pressing lap on the watch 45 s into a run.
    @Test func lapPressedOnTheWatch() throws {
        let update = try #require(decode(
            "0d 00 06 23 08 dc 89 ed b8 ea 0b 2a 1a 08 04 22 16 08 08 10 01 18 ba e7 02 22 05 08 07 10 98 2a 22 05 08 0f 10 82 37 a3"))
        #expect(update.live?.lap == WatchUpdate.WatchLap(number: 1, durationMs: 46_010))
        #expect(update.live?.heartRate == nil)
    }

    /// Captured 2026-11-18 with ten fields on the watch's data screen.
    @Test func lapTimeAndDistanceFromTheDataScreen() throws {
        let update = try #require(decode(
            "0d 01 06 4d 08 d4 b5 fb b8 ea 0b 2a 44 08 01 12 05 08 2a 10 8a 01 12 06 08 02 10 cc f1 07 12 04 08 0c 20 01 12 05 08 06 10 84 25 12 04 08 09 20 01 12 07 08 3d 10 e0 ff d5 4f 12 05",
            "0d 00 08 05 10 d0 72 12 04 08 31 20 01 12 04 08 0f 20 01 12 02 08 07 16"))
        #expect(update.live?.heartRate == 69)
        #expect(update.live?.timerMs == 64_614)
        #expect(update.live?.lapTimeMs == 7_336)
        #expect(update.live?.distanceCm == 2_370)
    }

    @Test func plainHeartRateHasNoLap() throws {
        let update = try #require(decode(
            "0d 00 06 12 08 a4 f2 ec b8 ea 0b 2a 09 08 01 12 05 08 2a 10 98 01 7d"))
        #expect(update.live?.lap == nil)
        #expect(update.live?.heartRate == 76)
    }

    @Test func liveSampleWithHeartRateAndTimer() throws {
        let update = try #require(decode(
            "0d 00 06 20 08 d4 a0 bb a6 ea 0b 2a 17 08 01 12 06 08 02 10 f0 d4 04 12 05 08 2a 10 9a 01 12 04 08 0c 20 01 7b"))
        #expect(update.live == WatchUpdate.Live(timerMs: 38_200, heartRate: 77))
        #expect(update.status == nil)
        #expect(same(update.time, watchTime(406_491_942_996)))
    }

    @Test func epochIsStartOf2014UTC() {
        // 406491942996 ms after the epoch was 12:25:43 local (UTC-6) on 2026-11-18.
        let expected = DateComponents(
            calendar: Calendar(identifier: .gregorian), timeZone: TimeZone(identifier: "UTC"),
            year: 2026, month: 11, day: 18, hour: 18, minute: 25, second: 42, nanosecond: 996_000_000).date!
        #expect(abs(CorosDecoder.date(fromWatchMilliseconds: 406_491_942_996).timeIntervalSince(expected)) < 0.001)
    }

    @Test func heartRateIsNilBeforeFirstReading() throws {
        let update = try #require(decode(
            "0d 00 06 1e 08 b4 89 e2 a6 ea 0b 2a 15 08 01 12 05 08 02 10 ac 4f 12 04 08 2a 20 01 12 04 08 0c 20 01 0e"))
        #expect(update.live == WatchUpdate.Live(timerMs: 5_078, heartRate: nil))
    }

    @Test func pausedStatusEvent() throws {
        let update = try #require(decode(
            "0d 00 06 25 08 e4 a6 d3 a6 ea 0b 12 17 08 01 10 01 18 03 20 ad d0 cf a6 ea 0b 42 02 58 01 4a 02 38 0f 52 00 4a 03 0a 01 01 6b"))
        let status = try #require(update.status)
        #expect(status.state == .paused)
        #expect(same(status.activityStart, watchTime(406_492_276_781)))
        // Paused 60.2 s into the run, matching the timed test.
        #expect(abs(update.time.timeIntervalSince(status.activityStart!) - 60.215) < 0.001)
        #expect(update.live == nil)
    }

    @Test func multiPartStatusWithLiveData() throws {
        let update = try #require(decode(
            "0d 01 06 3e 08 dc f4 a9 a7 ea 0b 12 17 08 01 10 01 18 03 20 fa ee a2 a7 ea 0b 42 02 58 01 4a 02 38 0f 52 00 2a 17 08 01 12 06 08 02 10 e2 93 0e 12 05 08 2a 10 a2 01 12 04 08 0c 20",
            "0d 00 01 4a 03 0a 01 01 26"))
        #expect(update.status?.state == .paused)
        #expect(update.live == WatchUpdate.Live(timerMs: 115_953, heartRate: 81))
    }

    @Test func statusWithoutStateAfterFinish() throws {
        let update = try #require(decode(
            "0d 00 06 25 08 fc e5 e5 a6 ea 0b 12 15 08 01 10 01 20 f4 e0 e1 a6 ea 0b 42 02 58 01 4a 02 38 0f 52 00 1a 00 4a 03 0a 01 01 3a"))
        #expect(update.status?.state == nil)
        #expect(same(update.status?.activityStart, watchTime(406_492_573_812)))
    }

    @Test func activityStates() {
        #expect(WatchActivityState(code: 2) == .recording)
        #expect(WatchActivityState(code: 3) == .paused)
        #expect(WatchActivityState(code: 4) == .finished)
        #expect(WatchActivityState(code: 9) == .other(9))
    }

    @Test func badCheckByteIsRejected() {
        #expect(decode(
            "0d 00 06 20 08 d4 a0 bb a6 ea 0b 2a 17 08 01 12 06 08 02 10 f0 d4 04 12 05 08 2a 10 9a 01 12 04 08 0c 20 01 7c") == nil)
    }

    @Test func otherCommandsAreIgnored() {
        var assembler = CorosFrameAssembler()
        let ack = assembler.add(bytes("bd 00 01 01"))
        #expect(ack == CorosFrameAssembler.Message(command: 0xBD, payload: Data([0x01])))
        #expect(ack.flatMap(CorosDecoder.decode) == nil)
        #expect(assembler.add(bytes("09 00")) == nil)
    }

    @Test func outOfOrderPartStartsOver() {
        var assembler = CorosFrameAssembler()
        #expect(assembler.add(bytes("0d 01 06 3e 08 dc")) == nil)
        // A fresh single-part message replaces the unfinished one.
        let message = assembler.add(bytes(
            "0d 00 06 20 08 d4 a0 bb a6 ea 0b 2a 17 08 01 12 06 08 02 10 f0 d4 04 12 05 08 2a 10 9a 01 12 04 08 0c 20 01 7b"))
        #expect(message.flatMap(CorosDecoder.decode)?.live?.heartRate == 77)
    }

    @Test func lostFirstPartDropsOnlyTheBrokenMessage() {
        var assembler = CorosFrameAssembler()
        // Only the second half of a multi-part message arrives: it can't be verified on its own.
        #expect(assembler.add(bytes("0d 00 01 4a 03 0a 01 01 26")) == nil)
        let next = assembler.add(bytes(
            "0d 00 06 20 08 d4 a0 bb a6 ea 0b 2a 17 08 01 12 06 08 02 10 f0 d4 04 12 05 08 2a 10 9a 01 12 04 08 0c 20 01 7b"))
        #expect(next.flatMap(CorosDecoder.decode)?.live?.heartRate == 77)
    }
}
