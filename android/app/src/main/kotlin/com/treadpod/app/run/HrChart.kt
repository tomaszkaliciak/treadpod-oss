package com.treadpod.app.run

import com.treadpod.domain.run.HrSample
import com.treadpod.domain.run.Lap
import kotlin.math.max

/**
 * Pure horizontal/vertical scaling logic for the HR trend chart (no Compose or
 * Android dependencies, so it is unit-testable on the JVM).
 *
 * Horizontal: [HrChartMode.FULL] spans the whole session (with a 2-minute
 * minimum so the first samples do not instantly fill the width);
 * [HrChartMode.WINDOW] is a sliding window of the configured length with a
 * constant scale — before the window fills, its right edge is still in the
 * future, so the line grows into a fixed-scale plot instead of rescaling.
 *
 * Vertical: the domain is derived from the *visible* samples (plus the live
 * reading), padded and snapped outward to HR-zone boundaries, with a minimum
 * span of 20% of HRmax. A steady Z2/Z3 run therefore gets exactly the Z2–Z3
 * bands instead of the full Z1–Z5 range, while a narrow steady effort still
 * shows one neighbouring zone of context instead of magnifying ±3 bpm noise
 * to full height. [visibleZones] are the zone indices (0..4) overlapped by
 * the resulting domain.
 */
data class HrChartView(
    /** Samples to draw, including the pre-window anchor point in WINDOW mode. */
    val visibleSamples: List<HrSample>,
    /** Samples inside the window (excludes the anchor); drives domain and range label. */
    val inWindowSamples: List<HrSample>,
    val startSeconds: Double,
    val endSeconds: Double,
    /** Horizontal span in seconds: end for FULL, the fixed window length for WINDOW. */
    val durationSeconds: Double,
    val domainMinBpm: Float,
    val domainMaxBpm: Float,
    val visibleZones: List<Int>,
    val minBpm: Int?,
    val maxBpm: Int?
)

/** Cumulative moving-time starts of each lap (lap 1 at 0, lap 2 at lap 1's duration, …), for chart lap markers. */
fun hrLapStartSeconds(laps: List<Lap>): List<Double> {
    val starts = mutableListOf<Double>()
    var elapsed = 0.0
    for (lap in laps) {
        starts.add(elapsed)
        elapsed += lap.movingSeconds
    }
    return starts
}

/**
 * Median-of-3 spike filter over contiguous segments (gap ≤ 15 s): an isolated
 * BLE artifact (e.g. a single 215 bpm sample on a 140 bpm effort) is replaced
 * by the median of its neighbours instead of stretching the chart domain for
 * the whole window. Segment endpoints keep their original value — the last
 * point cannot be judged until the next sample arrives.
 */
private fun medianFiltered(samples: List<HrSample>): List<HrSample> {
    if (samples.size < 3) return samples
    val result = samples.toMutableList()
    var segmentStart = 0
    for (i in 1..samples.size) {
        val segmentEnd = if (i == samples.size) samples.size else null
        val boundary = segmentEnd ?: if (samples[i].movingSeconds - samples[i - 1].movingSeconds > 15.0) i else null
        if (boundary != null) {
            for (j in segmentStart + 1 until boundary - 1) {
                val trio = listOf(samples[j - 1].bpm, samples[j].bpm, samples[j + 1].bpm).sorted()
                result[j] = samples[j].copy(bpm = trio[1])
            }
            segmentStart = boundary
        }
    }
    return result
}

fun hrChartView(
    samples: List<HrSample>,
    movingSeconds: Double,
    currentBpm: Int?,
    hrMax: Int,
    mode: HrChartMode,
    windowMinutes: Int
): HrChartView {
    val filteredSamples = medianFiltered(samples)
    val safeHrMax = hrMax.coerceAtLeast(1)
    val now = max(movingSeconds, filteredSamples.lastOrNull()?.movingSeconds ?: 0.0)

    val startSeconds: Double
    val endSeconds: Double
    val durationSeconds: Double
    val inWindow: List<HrSample>
    val visible: List<HrSample>
    when (mode) {
        HrChartMode.FULL -> {
            startSeconds = 0.0
            endSeconds = max(now, FULL_MIN_WINDOW_SECONDS)
            durationSeconds = endSeconds
            inWindow = filteredSamples
            visible = filteredSamples
        }

        HrChartMode.WINDOW -> {
            val windowSeconds = windowMinutes
                .coerceIn(RunSettings.MIN_HR_CHART_WINDOW_MINUTES, RunSettings.MAX_HR_CHART_WINDOW_MINUTES)
                .toDouble() * 60.0
            startSeconds = max(0.0, now - windowSeconds)
            endSeconds = startSeconds + windowSeconds
            durationSeconds = windowSeconds
            inWindow = filteredSamples.filter { it.movingSeconds >= startSeconds && it.movingSeconds <= endSeconds }
            // One point just before the window anchors the line at the left edge
            // instead of starting it in mid-air at the first in-window sample.
            val anchor = filteredSamples.lastOrNull { it.movingSeconds < startSeconds }
            visible = if (anchor != null) listOf(anchor) + inWindow else inWindow
        }
    }

    val values = inWindow.map { it.bpm } + listOfNotNull(currentBpm)
    val (domainMin, domainMax) = chartDomain(values, safeHrMax)
    return HrChartView(
        visibleSamples = visible,
        inWindowSamples = inWindow,
        startSeconds = startSeconds,
        endSeconds = endSeconds,
        durationSeconds = durationSeconds,
        domainMinBpm = domainMin,
        domainMaxBpm = domainMax,
        visibleZones = zonesOverlappedBy(domainMin, domainMax, safeHrMax),
        minBpm = values.minOrNull(),
        maxBpm = values.maxOrNull()
    )
}

private const val FULL_MIN_WINDOW_SECONDS = 120.0

/** Zone lower edges as fractions of HRmax: Z1 starts at 40% by chart convention, Z2..Z5 at 60/70/80/90%. */
private val ZONE_LOWER_FRACTIONS = listOf(0.40f, 0.60f, 0.70f, 0.80f, 0.90f)

/** Internal zone boundaries (bpm fractions of HRmax) the domain snaps outward to. */
private val ZONE_BOUNDARY_FRACTIONS = listOf(0.40f, 0.60f, 0.70f, 0.80f, 0.90f, 1.00f)

private fun chartDomain(values: List<Int>, hrMax: Int): Pair<Float, Float> {
    if (values.isEmpty()) return (0.40f * hrMax) to hrMax.toFloat()

    val pad = max(4f, 0.03f * hrMax)
    var low = values.min() - pad
    var high = values.max() + pad

    // Snap outward to zone boundaries so steady efforts land exactly on zone
    // bands (e.g. 125–145 bpm at HRmax 190 -> 114–152, exactly Z2+Z3). Below
    // the 40% boundary / above HRmax there is no boundary to snap to, so the
    // padded value stands and the chart zooms to the low end instead.
    val boundaries = ZONE_BOUNDARY_FRACTIONS.map { it * hrMax }
    boundaries.filter { it <= low }.maxOrNull()?.let { low = it }
    boundaries.filter { it >= high }.minOrNull()?.let { high = it }

    // Minimum span of two zone widths, expanded in 10%-of-HRmax steps
    // (alternating sides, lower first) so a flat steady effort keeps one
    // neighbouring zone of context rather than filling the height with noise.
    val hrMaxF = hrMax.toFloat()
    val minSpan = 0.20f * hrMaxF
    val step = 0.10f * hrMaxF
    var expandLow = true
    var guard = 0
    while (high - low < minSpan - 0.001f && guard < 12) {
        if (expandLow && low > 0f) {
            low = max(0f, low - step)
        } else {
            high += step
        }
        expandLow = !expandLow
        guard++
    }
    if (high <= low) high = low + minSpan
    return low to high
}

private fun zonesOverlappedBy(domainMin: Float, domainMax: Float, hrMax: Int): List<Int> =
    (0..4).filter { zone ->
        val lower = ZONE_LOWER_FRACTIONS[zone] * hrMax
        val upper = if (zone < 4) ZONE_LOWER_FRACTIONS[zone + 1] * hrMax else hrMax.toFloat()
        upper > domainMin && lower < domainMax
    }
