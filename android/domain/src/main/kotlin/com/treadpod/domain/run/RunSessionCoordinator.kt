package com.treadpod.domain.run

import com.treadpod.footpod.Footpod
import com.treadpod.footpod.FootpodTracker
import com.treadpod.footpod.PodStatus
import com.treadpod.footpod.RscMeasurement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Live stats for one manual or interval lap. */
data class Lap(
    val number: Int,
    var movingSeconds: Double = 0.0,
    var distanceMeters: Double = 0.0
) {
    /** Pace in seconds per kilometre. */
    val secondsPerKm: Double?
        get() = if (distanceMeters > 0) {
            movingSeconds / (distanceMeters / METERS_PER_KILOMETER)
        } else {
            null
        }

    companion object {
        const val METERS_PER_KILOMETER: Double = 1_000.0
    }
}

/** One heart-rate reading on the session's moving-time axis, for the HR trend chart. */
data class HrSample(
    val movingSeconds: Double,
    val bpm: Int
)

/** Immutable snapshot of the treadmill controller and optional interval session. */
data class RunSessionState(
    val podState: PodStatus? = null,
    val phase: Phase = Phase.READY,
    val speedKph: Double = 0.0,
    val inclinePercent: Double = 0.0,
    val movingSeconds: Double = 0.0,
    val distanceMeters: Double = 0.0,
    val laps: List<Lap> = listOf(Lap(number = 1)),
    /** Most recent strap reading, for the background notification and floating bubble. */
    val latestHrBpm: Int? = null,
    val avgHrBpm: Int? = null,
    val zoneSeconds: List<Double> = List(5) { 0.0 },
    /** Downsampled HR history (see [RunSessionCoordinator.HR_SAMPLE_INTERVAL_SECONDS]) for the trend chart. */
    val hrSamples: List<HrSample> = emptyList(),
    val maxHeartRateBpm: Int = 190,
    val intervalsActive: Boolean = false,
    val intervalRemaining: IntervalProgress.Remaining? = null,
    val currentIntervalSegment: IntervalPlan.Segment? = null,
    val nextIntervalSegment: IntervalPlan.Segment? = null,
    val intervalTotalReps: Int = 0,
    val intervalAnnouncement: IntervalAnnouncement? = null,
    val intervalCountdown: Int = 0,
    val speedBeforeRestKph: Double? = null
) {
    enum class Phase { READY, RECORDING, PAUSED }

    val currentLap: Lap get() = laps.last()
    val isResting: Boolean get() = speedBeforeRestKph != null
    val secondsPerKm: Double? get() = if (speedKph > 0) 3600.0 / speedKph else null
}

/**
 * Coordinates the treadmill controller: the user taps speed/incline and
 * optional interval plans or manual laps, and the phone footpod advertises
 * RSC speed/distance plus FTMS treadmill speed/distance/incline.
 *
 * Call [start] once from the owning scope, [tick] once per second, and
 * [stop] when the service ends.
 */
class RunSessionCoordinator(
    private val footpod: Footpod? = null,
    private val scope: CoroutineScope,
    private val now: () -> Instant = { Clock.System.now() }
) {
    private val _state = MutableStateFlow(RunSessionState())
    val state: StateFlow<RunSessionState> = _state.asStateFlow()

    private val tracker = FootpodTracker(clockMs = { now().toEpochMilliseconds() })

    private var podState: PodStatus? = null
    private var phase = RunSessionState.Phase.READY
    private var speedKph = 0.0
    private var inclinePercent = 0.0
    private var movingSeconds = 0.0
    private var distanceMeters = 0.0
    private val laps = mutableListOf(Lap(number = 1))
    private var latestHrBpm: Int? = null
    private var maxHeartRateBpm: Int = DEFAULT_MAX_HR_BPM
    private var hrWeightedSum: Double = 0.0
    private var hrWeightedSeconds: Double = 0.0
    private val zoneSeconds = DoubleArray(5)
    private val hrSamples = mutableListOf<HrSample>()

    private var lastTick: Instant? = null

    private var intervals: IntervalProgress? = null
    private var intervalAnnouncement: IntervalAnnouncement? = null
    private var intervalCountdown = 0
    private var lastCountdownSecond: Int? = null

    private var speedBeforeRestKph: Double? = null

    private var podJob: Job? = null
    private var started = false

    val currentLap: Lap get() = laps.last()

    // MARK: Lifecycle

    fun start() {
        if (started) return
        started = true
        if (footpod != null) {
            podJob = scope.launch {
                footpod.statusUpdates.collect {
                    podState = it
                    emitState()
                }
            }
        }
        footpod?.start()
        sendFootpodMeasurement()
    }

    fun stop() {
        if (!started) return
        started = false
        podJob?.cancel()
        podJob = null
        footpod?.stop()
    }

    private fun sendFootpodMeasurement() {
        val pod = footpod ?: return
        tracker.setSpeed(speedKph)
        pod.send(tracker.measurement())
        pod.sendTreadmill(tracker.treadmillMeasurement(inclinePercent))
    }

    // MARK: Runner input

    fun updateHeartRate(bpm: Int?) {
        latestHrBpm = bpm
    }

    fun setMaxHeartRate(hrMax: Int) {
        val clamped = hrMax.coerceIn(MIN_HR_MAX_BPM, MAX_HR_MAX_BPM)
        if (clamped == maxHeartRateBpm) return
        maxHeartRateBpm = clamped
        emitState()
    }

    fun setSpeed(valueKph: Double) {
        speedBeforeRestKph = null
        applySpeed(valueKph)
    }

    fun adjustSpeed(byDeltaKph: Double) = setSpeed(speedKph + byDeltaKph)

    fun setIncline(valuePercent: Double) {
        val new = clamped(valuePercent, INCLINE_RANGE, step = INCLINE_STEP)
        if (new == inclinePercent) return
        inclinePercent = new
        sendFootpodMeasurement()
        emitState()
    }

    fun adjustIncline(byDeltaPercent: Double) = setIncline(inclinePercent + byDeltaPercent)

    /** Drops to the rest speed, or goes back to the speed before the rest. */
    fun toggleRest(restSpeedKph: Double) {
        val resume = speedBeforeRestKph
        if (resume != null) {
            speedBeforeRestKph = null
            applySpeed(resume)
        } else {
            speedBeforeRestKph = speedKph
            applySpeed(restSpeedKph)
        }
    }

    private fun applySpeed(valueKph: Double) {
        val new = clamped(valueKph, SPEED_RANGE, step = SPEED_STEP)
        if (new == speedKph) return
        speedKph = new
        sendFootpodMeasurement()
        emitState()
    }

    fun startRun() {
        when (phase) {
            RunSessionState.Phase.READY -> {
                resetSessionCounters()
                phase = RunSessionState.Phase.RECORDING
                lastTick = now()
                emitState()
            }
            RunSessionState.Phase.PAUSED -> {
                phase = RunSessionState.Phase.RECORDING
                lastTick = now()
                emitState()
            }
            RunSessionState.Phase.RECORDING -> Unit
        }
    }

    fun pauseRun() {
        if (phase != RunSessionState.Phase.RECORDING) return
        // Pin the chart's last point to the pause moment instead of the last 5 s sample.
        latestHrBpm?.let { recordHrSample(it, force = true) }
        phase = RunSessionState.Phase.PAUSED
        emitState()
    }

    /**
     * Appends a chart sample at most once per [HR_SAMPLE_INTERVAL_SECONDS] of moving
     * time — 1 Hz chart data would copy thousands of points into every state emission
     * on a long run, and a 5 s trend reads just as well. [force] (pause) always appends
     * when the moving clock has advanced past the last sample.
     */
    private fun recordHrSample(bpm: Int, force: Boolean = false) {
        val last = hrSamples.lastOrNull()
        if (last == null && movingSeconds <= 0.0) return
        if (last != null && movingSeconds <= last.movingSeconds) return
        if (!force && last != null && movingSeconds - last.movingSeconds < HR_SAMPLE_INTERVAL_SECONDS) return
        hrSamples += HrSample(movingSeconds = movingSeconds, bpm = bpm)
    }

    fun stopRun() {
        intervals = null
        intervalAnnouncement = null
        intervalCountdown = 0
        lastCountdownSecond = null
        speedBeforeRestKph = null
        phase = RunSessionState.Phase.READY
        resetSessionCounters()
        emitState()
    }

    /** Adds a lap while recording or paused, and advances an open interval step. */
    fun lap() {
        if (phase != RunSessionState.Phase.RECORDING && phase != RunSessionState.Phase.PAUSED) return
        if (laps.size > 1 && currentLap.movingSeconds < MIN_LAP_SECONDS) return
        addLap()
        if (intervals?.segment?.length == IntervalPlan.Segment.Length.Open) {
            nextIntervalStep()
        }
        emitState()
    }

    // MARK: Intervals

    /** Starts the interval plan immediately (starting the run if currently ready or paused). */
    fun startIntervals(plan: IntervalPlan) {
        if (plan.segments.isEmpty()) return
        if (phase == RunSessionState.Phase.READY) {
            resetSessionCounters()
        }
        phase = RunSessionState.Phase.RECORDING
        lastTick = now()

        val progress = IntervalProgress(
            plan = plan.numbered(),
            movingSeconds = movingSeconds,
            meters = distanceMeters
        )
        intervals = progress
        lastCountdownSecond = null
        autoLap()
        beginSegment(progress.segment, progress)
        emitState()
    }

    fun endIntervals() {
        intervals = null
        lastCountdownSecond = null
        emitState()
    }

    private fun advanceIntervals() {
        val progress = intervals ?: return
        if (phase != RunSessionState.Phase.RECORDING) return

        val remaining = progress.remaining(
            movingSeconds = movingSeconds,
            meters = distanceMeters
        )
        if (remaining is IntervalProgress.Remaining.Seconds) {
            val second = ceil(remaining.seconds).toInt()
            if (second in 1..3 && second != lastCountdownSecond) {
                lastCountdownSecond = second
                intervalCountdown += 1
            }
        }

        if (!progress.isFinished(
                movingSeconds = movingSeconds,
                meters = distanceMeters
            )
        ) {
            return
        }
        autoLap()
        nextIntervalStep()
    }

    private fun nextIntervalStep() {
        val progress = intervals ?: return
        lastCountdownSecond = null
        val segment = progress.advance(
            endingKph = speedKph,
            movingSeconds = movingSeconds,
            meters = distanceMeters
        )
        if (segment == null) {
            intervals = null
            progress.finishSpeed?.let { applySpeed(it) }
            announce(if (progress.plan.name == null) "Intervals done" else "Workout done")
            emitState()
            return
        }
        intervals = progress
        beginSegment(segment, progress)
        emitState()
    }

    private fun beginSegment(segment: IntervalPlan.Segment, progress: IntervalProgress) {
        progress.speedFor(segment)?.let { applySpeed(it) }
        announce(
            when (segment.kind) {
                IntervalPlan.Segment.Kind.WARM_UP -> "Warm up"
                IntervalPlan.Segment.Kind.COOL_DOWN -> "Cool down"
                IntervalPlan.Segment.Kind.REST -> "Rest"
                IntervalPlan.Segment.Kind.WORK ->
                    if (progress.plan.reps > 1) "Rep ${segment.rep} of ${progress.plan.reps}" else "Go"
            }
        )
    }

    private fun autoLap() {
        if (currentLap.movingSeconds >= MIN_LAP_SECONDS) {
            addLap()
        }
    }

    private fun addLap() {
        laps += Lap(number = laps.size + 1)
    }

    private fun announce(text: String) {
        intervalAnnouncement = IntervalAnnouncement(
            id = (intervalAnnouncement?.id ?: 0) + 1,
            text = text
        )
    }

    private fun resetSessionCounters() {
        latestHrBpm = null
        movingSeconds = 0.0
        distanceMeters = 0.0
        laps.clear()
        laps += Lap(number = 1)
        hrWeightedSum = 0.0
        hrWeightedSeconds = 0.0
        zoneSeconds.fill(0.0)
        hrSamples.clear()
    }

    // MARK: Clock

    /**
     * Advances session timer/distance while recording, advances intervals,
     * and pushes a fresh RSC + FTMS footpod measurement once per second.
     */
    fun tick() {
        val time = now()
        val previousTick = lastTick
        lastTick = time

        if (phase == RunSessionState.Phase.RECORDING && previousTick != null) {
            val seconds = ((time - previousTick).inWholeMilliseconds / 1000.0)
                .coerceIn(0.0, MAX_TICK_GAP_SECONDS)
            val meters = speedKph * RscMeasurement.METERS_PER_SECOND_PER_KPH * seconds
            movingSeconds += seconds
            distanceMeters += meters
            laps[laps.lastIndex].movingSeconds += seconds
            laps[laps.lastIndex].distanceMeters += meters
            latestHrBpm?.let { bpm ->
                hrWeightedSum += bpm * seconds
                hrWeightedSeconds += seconds
                zoneSeconds[zoneIndexFor(bpm, maxHeartRateBpm)] += seconds
                recordHrSample(bpm)
            }
            advanceIntervals()
        }
        sendFootpodMeasurement()
        emitState()
    }

    private fun emitState() {
        _state.value = RunSessionState(
            podState = podState,
            phase = phase,
            speedKph = speedKph,
            inclinePercent = inclinePercent,
            movingSeconds = movingSeconds,
            distanceMeters = distanceMeters,
            laps = laps.map { it.copy() },
            latestHrBpm = latestHrBpm,
            avgHrBpm = if (hrWeightedSeconds > 0.0) (hrWeightedSum / hrWeightedSeconds).roundToInt() else null,
            zoneSeconds = zoneSeconds.toList(),
            hrSamples = hrSamples.toList(),
            maxHeartRateBpm = maxHeartRateBpm,
            intervalsActive = intervals != null,
            intervalRemaining = intervals?.remaining(
                movingSeconds = movingSeconds,
                meters = distanceMeters
            ),
            currentIntervalSegment = intervals?.segment,
            nextIntervalSegment = intervals?.next,
            intervalTotalReps = intervals?.plan?.reps ?: 0,
            intervalAnnouncement = intervalAnnouncement,
            intervalCountdown = intervalCountdown,
            speedBeforeRestKph = speedBeforeRestKph
        )
    }

    companion object {
        val SPEED_RANGE: ClosedFloatingPointRange<Double> = 0.0..24.0
        const val SPEED_STEP: Double = 0.1

        val INCLINE_RANGE: ClosedFloatingPointRange<Double> = 0.0..15.0
        const val INCLINE_STEP: Double = 0.5
        val INCLINE_PRESETS: List<Double> = listOf(0.0, 1.0, 2.0, 3.0, 5.0)

        /** Longest gap counted toward distance, so a stalled app doesn't add a jump. */
        const val MAX_TICK_GAP_SECONDS = 2.0

        /** Spacing of HR chart samples on the moving-time axis (avg/zone stats still use every tick). */
        const val HR_SAMPLE_INTERVAL_SECONDS = 5.0

        /** A lap tapped with less recorded time than this in the lap is ignored (double taps). */
        const val MIN_LAP_SECONDS = 1.0

        const val DEFAULT_MAX_HR_BPM = 190
        const val MIN_HR_MAX_BPM = 120
        const val MAX_HR_MAX_BPM = 230

        /** Returns 0..4 for Z1 (<60%), Z2 (60-70%), Z3 (70-80%), Z4 (80-90%), Z5 (>=90% HRmax). */
        fun zoneIndexFor(bpm: Int, hrMax: Int): Int {
            val safeMax = hrMax.coerceAtLeast(1)
            val ratio = bpm.toDouble() / safeMax
            return when {
                ratio < 0.60 -> 0
                ratio < 0.70 -> 1
                ratio < 0.80 -> 2
                ratio < 0.90 -> 3
                else -> 4
            }
        }

        private fun clamped(value: Double, range: ClosedFloatingPointRange<Double>, step: Double): Double {
            val rounded = ((round(value / step) * step) * 100.0).roundToLong() / 100.0
            return rounded.coerceIn(range.start, range.endInclusive)
        }
    }
}
