package com.treadpod.domain.run

import com.treadpod.footpod.MockFootpod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.datetime.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunSessionCoordinatorTest {

    private var nowMs = BASE_MS
    private val footpod = MockFootpod()
    private val coordinator = RunSessionCoordinator(
        footpod = footpod,
        scope = CoroutineScope(Job() + Dispatchers.Unconfined),
        now = { Instant.fromEpochMilliseconds(nowMs) }
    )

    private fun advanceSeconds(seconds: Long) {
        nowMs += seconds * 1_000L
    }

    /** Advances the fake clock in 1 s ticks, like the production 1 Hz ticker. */
    private fun tickSeconds(seconds: Long) {
        repeat(seconds.toInt()) {
            advanceSeconds(1)
            coordinator.tick()
        }
    }

    @Test
    fun `startRun accumulates metric distance and feeds RSC and FTMS footpod`() {
        coordinator.start()
        coordinator.setSpeed(10.0)
        coordinator.setIncline(2.5)
        coordinator.startRun()

        tickSeconds(10)

        val state = coordinator.state.value
        assertEquals(RunSessionState.Phase.RECORDING, state.phase)
        assertEquals(10.0, state.movingSeconds, 0.0001)
        assertEquals(27.777777777777779, state.distanceMeters, 0.0001)
        assertEquals(27.777777777777779, state.currentLap.distanceMeters, 0.0001)
        assertEquals(2.5, state.inclinePercent, 0.0001)

        val rsc = footpod.sent.last()
        assertEquals(10.0 / 3.6, rsc.metersPerSecond, 0.0001)
        assertEquals(0, rsc.cadence)
        assertEquals(27.777777777777779, rsc.totalDistanceMeters, 0.0001)

        val ftms = footpod.sentTreadmill.last()
        assertEquals(10.0 / 3.6, ftms.metersPerSecond, 0.0001)
        assertEquals(27.777777777777779, ftms.totalDistanceMeters, 0.0001)
        assertEquals(2.5, ftms.inclinePercent, 0.0001)
    }

    @Test
    fun `incline clamps to range and steps by half percent`() {
        coordinator.setIncline(-3.0)
        assertEquals(0.0, coordinator.state.value.inclinePercent, 0.0001)

        coordinator.adjustIncline(0.5)
        assertEquals(0.5, coordinator.state.value.inclinePercent, 0.0001)

        coordinator.setIncline(20.0)
        assertEquals(15.0, coordinator.state.value.inclinePercent, 0.0001)
        assertEquals(15.0, footpod.sentTreadmill.last().inclinePercent, 0.0001)
    }

    @Test
    fun `pause stops accumulation and resume continues it`() {
        coordinator.setSpeed(12.0)
        coordinator.startRun()
        tickSeconds(10)

        coordinator.pauseRun()
        tickSeconds(20)
        assertEquals(10.0, coordinator.state.value.movingSeconds, 0.0001)

        coordinator.startRun()
        tickSeconds(5)

        val state = coordinator.state.value
        assertEquals(15.0, state.movingSeconds, 0.0001)
        assertEquals(50.0, state.distanceMeters, 0.0001)
    }

    @Test
    fun `lap adds lap and advances open interval step`() {
        val openPlan = IntervalPlan(
            name = "Open test",
            segments = listOf(
                IntervalPlan.Segment(
                    kind = IntervalPlan.Segment.Kind.WARM_UP,
                    length = IntervalPlan.Segment.Length.Open,
                    speedKph = 9.0
                ),
                IntervalPlan.Segment(
                    kind = IntervalPlan.Segment.Kind.WORK,
                    length = IntervalPlan.Segment.Length.Seconds(60.0),
                    speedKph = 14.0
                )
            ),
            restSpeedKph = 2.0
        )

        coordinator.startIntervals(openPlan)
        assertEquals(9.0, coordinator.state.value.speedKph, 0.0001)
        tickSeconds(5)

        coordinator.lap()
        assertEquals(2, coordinator.state.value.laps.size)
        assertEquals(14.0, coordinator.state.value.speedKph, 0.0001)
    }

    @Test
    fun `startIntervals starts run immediately and advances on tick`() {
        val plan = IntervalPlan(
            reps = 1,
            workSeconds = 10.0,
            workKph = 15.0,
            restSeconds = 60.0,
            restKph = 1.6
        )
        coordinator.startIntervals(plan)

        assertEquals(RunSessionState.Phase.RECORDING, coordinator.state.value.phase)
        assertEquals(15.0, coordinator.state.value.speedKph, 0.0001)
        assertEquals("Go", coordinator.state.value.intervalAnnouncement?.text)

        tickSeconds(10)

        val state = coordinator.state.value
        assertEquals(1.6, state.speedKph, 0.0001)
        assertEquals("Intervals done", state.intervalAnnouncement?.text)
        assertFalse(state.intervalsActive)
    }

    @Test
    fun `rest toggle returns to previous speed`() {
        coordinator.setSpeed(10.0)
        coordinator.toggleRest(restSpeedKph = 2.0)
        assertEquals(2.0, coordinator.state.value.speedKph, 0.0001)
        assertTrue(coordinator.state.value.isResting)

        coordinator.toggleRest(restSpeedKph = 2.0)
        assertEquals(10.0, coordinator.state.value.speedKph, 0.0001)
        assertFalse(coordinator.state.value.isResting)
    }

    @Test
    fun `stopRun resets session counters and clears active intervals`() {
        coordinator.startIntervals(IntervalPlan.STANDARD)
        tickSeconds(5)

        coordinator.stopRun()

        val state = coordinator.state.value
        assertEquals(RunSessionState.Phase.READY, state.phase)
        assertEquals(0.0, state.movingSeconds, 0.0001)
        assertEquals(0.0, state.distanceMeters, 0.0001)
        assertEquals(1, state.laps.size)
        assertFalse(state.intervalsActive)
        assertNull(state.intervalAnnouncement)
    }

    @Test
    fun `start is idempotent and starts footpod`() {
        coordinator.start()
        coordinator.start()
        assertTrue(footpod.started)

        coordinator.stop()
        assertFalse(footpod.started)
    }

    @Test
    fun `heart rate zones and average hr accumulate while recording`() {
        coordinator.setMaxHeartRate(200)
        coordinator.startRun()

        coordinator.updateHeartRate(110) // Z1 (<60%)
        tickSeconds(2)
        coordinator.updateHeartRate(150) // Z3 (70-80%)
        tickSeconds(2)

        val state = coordinator.state.value
        assertEquals(130, state.avgHrBpm)
        assertEquals(2.0, state.zoneSeconds[0], 0.0001)
        assertEquals(0.0, state.zoneSeconds[1], 0.0001)
        assertEquals(2.0, state.zoneSeconds[2], 0.0001)

        coordinator.stopRun()
        assertNull(coordinator.state.value.avgHrBpm)
        assertEquals(0.0, coordinator.state.value.zoneSeconds.sum(), 0.0001)
    }

    @Test
    fun `hr samples are recorded every five seconds of moving time`() {
        coordinator.startRun()

        coordinator.updateHeartRate(100)
        tickSeconds(1) // first sample at 1 s
        coordinator.updateHeartRate(120)
        tickSeconds(4) // 5 s elapsed, only 4 s since the last sample: no new sample
        assertEquals(
            listOf(HrSample(movingSeconds = 1.0, bpm = 100)),
            coordinator.state.value.hrSamples
        )

        tickSeconds(1) // 6 s: 5 s since the last sample
        assertEquals(
            listOf(
                HrSample(movingSeconds = 1.0, bpm = 100),
                HrSample(movingSeconds = 6.0, bpm = 120)
            ),
            coordinator.state.value.hrSamples
        )
    }

    @Test
    fun `hr samples pin a final point on pause and clear on stopRun`() {
        coordinator.startRun()
        coordinator.updateHeartRate(130)
        tickSeconds(3)

        coordinator.pauseRun()
        assertEquals(
            listOf(
                HrSample(movingSeconds = 1.0, bpm = 130),
                HrSample(movingSeconds = 3.0, bpm = 130)
            ),
            coordinator.state.value.hrSamples
        )

        // Paused ticks record nothing, even with a fresh reading.
        coordinator.updateHeartRate(150)
        tickSeconds(10)
        assertEquals(2, coordinator.state.value.hrSamples.size)

        coordinator.stopRun()
        assertTrue(coordinator.state.value.hrSamples.isEmpty())
    }

    @Test
    fun `latest hr is exposed in state for background displays and cleared on stop`() {
        coordinator.startRun()
        coordinator.updateHeartRate(152)
        tickSeconds(1)
        assertEquals(152, coordinator.state.value.latestHrBpm)

        coordinator.updateHeartRate(null)
        tickSeconds(1)
        assertNull(coordinator.state.value.latestHrBpm)

        coordinator.updateHeartRate(140)
        tickSeconds(1)
        coordinator.stopRun()
        assertNull(coordinator.state.value.latestHrBpm)
    }

    @Test
    fun `no hr samples without a strap reading`() {
        coordinator.startRun()
        tickSeconds(10)

        assertTrue(coordinator.state.value.hrSamples.isEmpty())
    }

    private companion object {
        const val BASE_MS = 1_700_000_000_000L
    }
}
