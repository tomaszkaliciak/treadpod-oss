package com.treadpod.app.run

import java.util.Locale

/** Display formatting for the metric (km/h) run UI. */
object Format {
    /** Speed in km/h with one decimal, e.g. "10.0". */
    fun speedKph(kph: Double): String = String.format(Locale.US, "%.1f", kph)

    /** Incline percent with one decimal, e.g. "1.5". */
    fun inclinePercent(percent: Double): String = String.format(Locale.US, "%.1f", percent)

    /** Duration as h:mm:ss (or m:ss under an hour). */
    fun duration(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val secs = total % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, secs)
        }
    }

    /** Pace from seconds per kilometre, e.g. "5:37 /km". */
    fun pace(secondsPerKm: Double?): String {
        if (secondsPerKm == null || secondsPerKm <= 0 || !secondsPerKm.isFinite()) return "—"
        val total = Math.round(secondsPerKm).toInt()
        return String.format(Locale.US, "%d:%02d /km", total / 60, total % 60)
    }

    /** Distance in km with two decimals, e.g. "5.25 km". */
    fun distanceKm(meters: Double): String =
        String.format(Locale.US, "%.2f km", meters / 1000.0)

    /** Remaining interval text for the run screen. */
    fun remaining(remaining: com.treadpod.domain.run.IntervalProgress.Remaining?): String =
        when (remaining) {
            is com.treadpod.domain.run.IntervalProgress.Remaining.Seconds ->
                duration(remaining.seconds)

            is com.treadpod.domain.run.IntervalProgress.Remaining.Meters ->
                String.format(Locale.US, "%.0f m", remaining.meters)

            com.treadpod.domain.run.IntervalProgress.Remaining.Open -> "open"
            null -> ""
        }

    /** Interval plan one-line summary, e.g. "3 × 5:00 at 14.5 km/h". */
    fun planSummary(plan: com.treadpod.domain.run.IntervalPlan): String {
        val work = plan.segments.firstOrNull { it.kind == com.treadpod.domain.run.IntervalPlan.Segment.Kind.WORK }
            ?: return plan.name ?: "Workout"
        val length = when (val l = work.length) {
            is com.treadpod.domain.run.IntervalPlan.Segment.Length.Seconds -> duration(l.seconds)
            is com.treadpod.domain.run.IntervalPlan.Segment.Length.Meters ->
                String.format(Locale.US, "%.0f m", l.meters)
            com.treadpod.domain.run.IntervalPlan.Segment.Length.Open -> "open"
        }
        val speed = work.speedKph?.let { " at ${speedKph(it)} km/h" } ?: ""
        val reps = if (plan.reps > 1) "${plan.reps} × " else ""
        return "$reps$length$speed"
    }
}
