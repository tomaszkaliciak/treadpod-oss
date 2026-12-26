package com.treadpod.app.run

import com.treadpod.domain.run.HrSample
import com.treadpod.domain.run.Lap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HrChartTest {

    private fun sample(seconds: Double, bpm: Int) = HrSample(movingSeconds = seconds, bpm = bpm)

    @Test
    fun `full mode spans the whole session with a two-minute minimum`() {
        val early = hrChartView(
            samples = listOf(sample(1.0, 100)),
            movingSeconds = 30.0,
            currentBpm = 100,
            hrMax = 190,
            mode = HrChartMode.FULL,
            windowMinutes = 10
        )
        assertEquals(0.0, early.startSeconds, 0.0001)
        assertEquals(120.0, early.endSeconds, 0.0001)
        assertEquals(120.0, early.durationSeconds, 0.0001)

        val later = hrChartView(
            samples = listOf(sample(1.0, 100), sample(600.0, 150)),
            movingSeconds = 600.0,
            currentBpm = 150,
            hrMax = 190,
            mode = HrChartMode.FULL,
            windowMinutes = 10
        )
        assertEquals(600.0, later.endSeconds, 0.0001)
        assertEquals(2, later.visibleSamples.size)
    }

    @Test
    fun `window mode keeps a fixed scale before the window fills`() {
        val view = hrChartView(
            samples = listOf(sample(1.0, 100), sample(180.0, 150)),
            movingSeconds = 180.0,
            currentBpm = 150,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        assertEquals(0.0, view.startSeconds, 0.0001)
        assertEquals(600.0, view.endSeconds, 0.0001)
        assertEquals(600.0, view.durationSeconds, 0.0001)
        assertEquals(2, view.visibleSamples.size)
    }

    @Test
    fun `window mode slides and anchors the line at the left edge`() {
        val samples = listOf(
            sample(590.0, 118),
            sample(600.0, 125),
            sample(900.0, 140),
            sample(1200.0, 148)
        )
        val view = hrChartView(
            samples = samples,
            movingSeconds = 1200.0,
            currentBpm = 148,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        assertEquals(600.0, view.startSeconds, 0.0001)
        assertEquals(1200.0, view.endSeconds, 0.0001)
        assertEquals(600.0, view.durationSeconds, 0.0001)
        // The 600 s sample is the first in-window point; 590 s anchors the edge.
        assertEquals(listOf(590.0, 600.0, 900.0, 1200.0), view.visibleSamples.map { it.movingSeconds })
        assertEquals(listOf(600.0, 900.0, 1200.0), view.inWindowSamples.map { it.movingSeconds })
        assertEquals(125, view.minBpm)
        assertEquals(148, view.maxBpm)
    }

    @Test
    fun `dynamic domain snaps a Z2-Z3 effort to exactly the Z2-Z3 bands`() {
        val view = hrChartView(
            samples = listOf(sample(10.0, 125), sample(20.0, 145)),
            movingSeconds = 20.0,
            currentBpm = 145,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        // 60% and 80% of 190 bpm.
        assertEquals(114.0, view.domainMinBpm.toDouble(), 0.001)
        assertEquals(152.0, view.domainMaxBpm.toDouble(), 0.001)
        assertEquals(listOf(1, 2), view.visibleZones)
    }

    @Test
    fun `dynamic domain keeps neighbouring context for a steady single-zone effort`() {
        val view = hrChartView(
            samples = listOf(sample(10.0, 140), sample(20.0, 146)),
            movingSeconds = 20.0,
            currentBpm = 146,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        // Snapped to Z3 (133-152), then expanded by one 10% step to meet the
        // 20%-of-HRmax minimum span: Z2+Z3, and crucially not Z1 or Z5.
        assertEquals(114.0, view.domainMinBpm.toDouble(), 0.001)
        assertEquals(152.0, view.domainMaxBpm.toDouble(), 0.001)
        assertEquals(listOf(1, 2), view.visibleZones)
    }

    @Test
    fun `empty chart falls back to the full Z1-Z5 domain`() {
        val view = hrChartView(
            samples = emptyList(),
            movingSeconds = 0.0,
            currentBpm = null,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        assertEquals(76.0, view.domainMinBpm.toDouble(), 0.001) // 40% of 190
        assertEquals(190.0, view.domainMaxBpm.toDouble(), 0.001)
        assertEquals(listOf(0, 1, 2, 3, 4), view.visibleZones)
        assertTrue(view.visibleSamples.isEmpty())
    }

    @Test
    fun `live reading extends the domain before its sample is recorded`() {
        val view = hrChartView(
            samples = listOf(sample(10.0, 125), sample(20.0, 130)),
            movingSeconds = 20.0,
            currentBpm = 172, // spike just seen by the strap, no sample yet
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        assertEquals(172, view.maxBpm)
        assertTrue(view.domainMaxBpm >= 171.0) // 90% boundary of Z5
        assertTrue(view.visibleZones.contains(4))
    }

    @Test
    fun `isolated strap spike is filtered out of the chart samples`() {
        val view = hrChartView(
            samples = listOf(
                sample(10.0, 120),
                sample(15.0, 140),
                sample(20.0, 215), // single-sample BLE artifact
                sample(25.0, 145)
            ),
            movingSeconds = 25.0,
            currentBpm = 145,
            hrMax = 190,
            mode = HrChartMode.WINDOW,
            windowMinutes = 10
        )

        // Interior spike becomes the median of (140, 215, 145) = 145 and never
        // reaches the domain, so Z5 stays out of the chart.
        assertEquals(listOf(120, 140, 145, 145), view.visibleSamples.map { it.bpm })
        assertEquals(145, view.maxBpm)
        assertTrue(!view.visibleZones.contains(4))
        assertTrue(view.domainMaxBpm < 171.0)
    }

    @Test
    fun `lap starts are cumulative moving times`() {
        val starts = hrLapStartSeconds(
            listOf(
                Lap(number = 1, movingSeconds = 60.0),
                Lap(number = 2, movingSeconds = 90.0),
                Lap(number = 3, movingSeconds = 30.0)
            )
        )

        assertEquals(listOf(0.0, 60.0, 150.0), starts)
    }
}
