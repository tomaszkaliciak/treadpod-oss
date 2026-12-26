package com.treadpod.domain.run

import kotlin.math.roundToInt

/**
 * Quick-tap belt-speed buttons in km/h. Metric counterpart of the iOS mph presets.
 * Standard range approximates the former 6.0–10.5 mph buttons as 10–17 km/h.
 */
data class SpeedPresets(
    val minimum: Double,
    val maximum: Double,
    val step: Double
) {
    /** Button values, lowest first. Capped at [MAX_COUNT] so a tiny step can't flood the screen. */
    val values: List<Double>
        get() {
            val low = minOf(minimum, maximum)
            val high = maxOf(minimum, maximum)
            if (step <= 0) return listOf(low)

            val result = mutableListOf<Double>()
            while (result.size < MAX_COUNT) {
                val value = ((low + result.size * step) * 10).roundToInt() / 10.0
                if (value > high + 0.001) break
                result += value
            }
            return result
        }

    companion object {
        val STEPS: List<Double> = listOf(0.1, 0.2, 0.5, 1.0)
        val RANGE: ClosedFloatingPointRange<Double> = 1.0..24.0

        /** Three rows of five buttons. The default fills two rows. */
        const val MAX_COUNT = 15
        const val COLUMNS = 5

        val STANDARD = SpeedPresets(minimum = 10.0, maximum = 17.0, step = 0.5)
        const val DEFAULT_REST_SPEED_KPH = 1.6
        val REST_RANGE: ClosedFloatingPointRange<Double> = 1.0..8.0
    }
}
