package com.treadpod.domain.run

import kotlinx.serialization.Serializable

/**
 * A workout as a list of steps. Metric port of ios/TreadPod/Run/Intervals.swift:
 * all planned speeds are km/h here (the iOS model uses mph).
 */
@Serializable
data class IntervalPlan(
    val name: String? = null,
    /** COROS program this was imported from, so re-import updates instead of duplicating. */
    val corosProgramID: String? = null,
    /** COROS server region for that program ("1" is global), needed to fetch it again. */
    val corosRegion: String? = null,
    val segments: List<Segment>,
    /** Speed after the last step, or null to keep the current speed. km/h. */
    val finishSpeedKph: Double? = null,
    /** Speed for rests that have no target of their own. km/h. */
    val restSpeedKph: Double
) {
    @Serializable
    data class Segment(
        val kind: Kind,
        val length: Length,
        /** Planned speed in km/h, or null when this step has no speed target. */
        val speedKph: Double? = null,
        /** For work steps, which rep this is, from 1. Rests carry the rep before them. */
        val rep: Int = 0
    ) {
        @Serializable
        enum class Kind { WARM_UP, WORK, REST, COOL_DOWN }

        @Serializable
        sealed class Length {
            @Serializable
            data class Seconds(val seconds: Double) : Length()

            @Serializable
            data class Meters(val meters: Double) : Length()

            /** Ends when LAP is pressed (COROS "lap button" steps). */
            @Serializable
            data object Open : Length()
        }

        val seconds: Double?
            get() = (length as? Length.Seconds)?.seconds
    }

    val reps: Int get() = segments.count { it.kind == Segment.Kind.WORK }

    constructor(
        reps: Int,
        workSeconds: Double,
        workKph: Double,
        restSeconds: Double,
        restKph: Double
    ) : this(
        segments = buildSimpleSegments(reps, workSeconds, workKph, restSeconds, restKph),
        finishSpeedKph = restKph,
        restSpeedKph = restKph
    )

    /** Numbers the work steps 1, 2, 3 and gives each rest the rep before it. */
    fun numbered(): IntervalPlan {
        var rep = 0
        val numberedSegments = segments.map { segment ->
            if (segment.kind == Segment.Kind.WORK) rep += 1
            segment.copy(rep = rep)
        }
        return copy(segments = numberedSegments)
    }

    companion object {
        /** About 3 × 5 min at 14.5 km/h (≈9 mph), rests at 1.6 km/h (≈1 mph). */
        val STANDARD = IntervalPlan(
            reps = 3,
            workSeconds = 300.0,
            workKph = 14.5,
            restSeconds = 120.0,
            restKph = 1.6
        )

        val REPS_RANGE = 1..20
        val SECONDS_RANGE: ClosedFloatingPointRange<Double> = 15.0..3600.0

        private fun buildSimpleSegments(
            reps: Int,
            workSeconds: Double,
            workKph: Double,
            restSeconds: Double,
            restKph: Double
        ): List<Segment> {
            val count = maxOf(reps, 1)
            return (1..count).flatMap { rep ->
                val work = Segment(
                    kind = Segment.Kind.WORK,
                    length = Segment.Length.Seconds(workSeconds),
                    speedKph = workKph,
                    rep = rep
                )
                if (rep < count) {
                    listOf(
                        work,
                        Segment(
                            kind = Segment.Kind.REST,
                            length = Segment.Length.Seconds(restSeconds),
                            speedKph = restKph,
                            rep = rep
                        )
                    )
                } else {
                    listOf(work)
                }
            }
        }
    }
}

/**
 * An interval plan in progress, timed on the run's recorded time and distance,
 * so a pause on the watch pauses it too. All speeds are km/h.
 */
class IntervalProgress(
    val plan: IntervalPlan,
    movingSeconds: Double,
    meters: Double = 0.0
) {
    var index: Int = 0
        private set

    /** The run's recorded seconds when the current segment began. */
    var segmentStart: Double = movingSeconds
        private set

    var segmentStartMeters: Double = meters
        private set

    /** Speed each kind of segment last ended on, in km/h. */
    var lastWorkKph: Double? = null
        private set

    var lastRestKph: Double? = null
        private set

    sealed class Remaining {
        data class Seconds(val seconds: Double) : Remaining()
        data class Meters(val meters: Double) : Remaining()
        data object Open : Remaining()
    }

    val segment: IntervalPlan.Segment get() = plan.segments[index]
    val next: IntervalPlan.Segment?
        get() = if (index + 1 < plan.segments.size) plan.segments[index + 1] else null

    /**
     * Speed a segment starts at. Work and rest pick up where the last one of
     * their kind ended; otherwise the planned speed, the plan's rest speed
     * for a targetless rest, or null to keep the current speed.
     */
    fun speedFor(segment: IntervalPlan.Segment): Double? = when (segment.kind) {
        IntervalPlan.Segment.Kind.WORK -> lastWorkKph ?: segment.speedKph
        IntervalPlan.Segment.Kind.REST -> lastRestKph ?: segment.speedKph ?: plan.restSpeedKph
        IntervalPlan.Segment.Kind.WARM_UP,
        IntervalPlan.Segment.Kind.COOL_DOWN -> segment.speedKph
    }

    /** Speed after the last step, or null to keep the current one. */
    val finishSpeed: Double?
        get() = if (plan.finishSpeedKph == null) null else (lastRestKph ?: plan.finishSpeedKph)

    fun remaining(movingSeconds: Double, meters: Double): Remaining =
        when (val length = segment.length) {
            is IntervalPlan.Segment.Length.Seconds ->
                Remaining.Seconds(maxOf(length.seconds - (movingSeconds - segmentStart), 0.0))

            is IntervalPlan.Segment.Length.Meters ->
                Remaining.Meters(maxOf(length.meters - (meters - segmentStartMeters), 0.0))

            IntervalPlan.Segment.Length.Open -> Remaining.Open
        }

    /** Compatibility for time-only callers. */
    fun remainingAt(movingSeconds: Double): Double =
        (remaining(movingSeconds = movingSeconds, meters = segmentStartMeters) as? Remaining.Seconds)
            ?.seconds ?: 0.0

    fun isFinished(movingSeconds: Double, meters: Double): Boolean =
        when (val remaining = remaining(movingSeconds = movingSeconds, meters = meters)) {
            is Remaining.Seconds -> remaining.seconds <= 0.0
            is Remaining.Meters -> remaining.meters <= 0.0
            Remaining.Open -> false
        }

    /**
     * Moves to the next segment and returns it, or null when finished.
     * Timed segments start exactly where the last one ended, so a late tick
     * doesn't add drift; distance/open segments start where the run is now.
     */
    fun advance(endingKph: Double, movingSeconds: Double, meters: Double): IntervalPlan.Segment? {
        when (segment.kind) {
            IntervalPlan.Segment.Kind.WORK -> lastWorkKph = endingKph
            IntervalPlan.Segment.Kind.REST -> lastRestKph = endingKph
            IntervalPlan.Segment.Kind.WARM_UP,
            IntervalPlan.Segment.Kind.COOL_DOWN -> Unit
        }

        segmentStart = (segment.length as? IntervalPlan.Segment.Length.Seconds)?.let { segmentStart + it.seconds }
            ?: movingSeconds
        segmentStartMeters = meters
        index += 1
        return if (index < plan.segments.size) segment else null
    }
}

/** What to say/feel at a segment change. [id] changes every time so repeat words still trigger. */
data class IntervalAnnouncement(
    val id: Int,
    val text: String
)
