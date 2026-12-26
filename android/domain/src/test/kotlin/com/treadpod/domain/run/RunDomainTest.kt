package com.treadpod.domain.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunDomainTest {

    @Test
    fun `speed presets are metric and capped`() {
        val values = SpeedPresets.STANDARD.values

        assertEquals(15, values.size)
        assertEquals(10.0, values.first(), 0.0001)
        assertEquals(17.0, values.last(), 0.0001)
        assertEquals(0.5, values[1] - values[0], 0.0001)
        assertTrue(SpeedPresets.RANGE.contains(20.0))
    }

    @Test
    fun `interval progress resumes last work and rest speeds`() {
        val plan = IntervalPlan.STANDARD
        assertEquals(3, plan.reps)
        assertEquals(5, plan.segments.size)

        val progress = IntervalProgress(plan, movingSeconds = 0.0, meters = 0.0)
        assertEquals(14.5, progress.speedFor(progress.segment)!!, 0.0001)
        assertEquals(300.0, progress.remainingAt(0.0), 0.0001)

        val rest = progress.advance(endingKph = 15.0, movingSeconds = 0.0, meters = 0.0)!!
        assertEquals(IntervalPlan.Segment.Kind.REST, rest.kind)
        assertEquals(1.6, progress.speedFor(rest)!!, 0.0001)

        val secondWork = progress.advance(endingKph = 2.0, movingSeconds = 120.0, meters = 0.0)!!
        assertEquals(IntervalPlan.Segment.Kind.WORK, secondWork.kind)
        // First work segment was manually sped up to 15 km/h, so rep 2 resumes there.
        assertEquals(15.0, progress.speedFor(secondWork)!!, 0.0001)
        assertEquals(2.0, progress.finishSpeed!!, 0.0001)
    }
}
