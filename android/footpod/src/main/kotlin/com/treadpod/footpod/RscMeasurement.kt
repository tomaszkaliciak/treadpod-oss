package com.treadpod.footpod

import kotlin.math.atan
import kotlin.math.roundToInt

/**
 * One Running Speed and Cadence measurement (characteristic `0x2A53`).
 *
 * Port of ios/TreadPod/Pod/RSCMeasurement.swift. The wire format is
 * little-endian: flags, speed (1/256 m/s), cadence (steps/min),
 * total distance (0.1 m).
 */
data class RscMeasurement(
    val metersPerSecond: Double,
    val cadence: Int,
    val totalDistanceMeters: Double
) {
    /** Encodes the measurement in the Bluetooth RSC wire format. */
    val encoded: ByteArray
        get() {
            val speed = (maxOf(metersPerSecond, 0.0) * 256).roundToInt().coerceIn(0, 0xFFFF)
            val distance = (maxOf(totalDistanceMeters, 0.0) * 10).toInt().coerceIn(0, Int.MAX_VALUE)
            val cadenceClamped = cadence.coerceIn(0, 0xFF)

            return byteArrayOf(
                FLAGS_TOTAL_DISTANCE_PRESENT,
                (speed and 0xFF).toByte(),
                ((speed shr 8) and 0xFF).toByte(),
                cadenceClamped.toByte(),
                (distance and 0xFF).toByte(),
                ((distance shr 8) and 0xFF).toByte(),
                ((distance shr 16) and 0xFF).toByte(),
                ((distance shr 24) and 0xFF).toByte()
            )
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RscMeasurement) return false
        return metersPerSecond == other.metersPerSecond &&
            cadence == other.cadence &&
            totalDistanceMeters == other.totalDistanceMeters
    }

    override fun hashCode(): Int {
        var result = metersPerSecond.hashCode()
        result = 31 * result + cadence
        result = 31 * result + totalDistanceMeters.hashCode()
        return result
    }

    companion object {
        /** Conversion for the Android UI/domain unit, km/h. RSC wire speed remains m/s. */
        const val METERS_PER_SECOND_PER_KPH = 1.0 / 3.6

        /** Flags byte: total distance present, no running/walking stride length. */
        const val FLAGS_TOTAL_DISTANCE_PRESENT: Byte = 0x02

        fun fromKph(kph: Double, cadence: Int, totalDistanceMeters: Double): RscMeasurement =
            RscMeasurement(
                metersPerSecond = maxOf(kph, 0.0) * METERS_PER_SECOND_PER_KPH,
                cadence = cadence,
                totalDistanceMeters = totalDistanceMeters
            )
    }
}

/**
 * One Fitness Machine treadmill measurement (characteristic `0x2ACD`).
 *
 * Port of `encode_treadmill_data` in pi-pod/treadpod_pod/protocol.py --
 * with one deliberate divergence. Wire format: flags uint16 LE with bit2
 * (total distance) + bit3 (inclination) + bit4 (ramp angle) = 0x001C (two
 * bytes!), instantaneous speed uint16 LE in 0.01 km/h, total distance
 * uint24 LE in whole metres, inclination sint16 LE in 0.1 %, ramp angle
 * sint16 LE in 0.1 degrees. Pi uses flags 0x000C yet still appends the
 * ramp-angle field; a strict FTMS parser then expects a 9-byte packet and
 * rejects the 11-byte one. Hardware evidence (2026-12-11, Pace 4): the
 * watch subscribed to FTMS, received two packets, disconnected after
 * ~3.8 s and reconnected as an RSC footpod -- consistent with rejecting
 * the malformed FTMS data. Setting bit4 makes flags and payload agree.
 * The Pi reference keeps FTMS behind an opt-in experiment flag because it
 * is unknown, per watch model, whether incline is consumed.
 */
data class TreadmillMeasurement(
    val metersPerSecond: Double,
    val totalDistanceMeters: Double,
    val inclinePercent: Double
) {
    val encoded: ByteArray
        get() {
            val speed = (maxOf(metersPerSecond, 0.0) * 3_600 / 1_000 * 100)
                .roundToInt()
                .coerceIn(0, 0xFFFF)
            val distance = maxOf(totalDistanceMeters, 0.0).toInt().coerceIn(0, 0xFFFFFF)
            val inclination = (inclinePercent * 10).roundToInt().coerceIn(-0x7FFF, 0x7FFF)
            val rampAngle = (Math.toDegrees(atan(inclinePercent / 100.0)) * 10)
                .roundToInt()
                .coerceIn(-0x7FFF, 0x7FFF)

            return byteArrayOf(
                // FTMS flags are uint16 LE: 0x1C, 0x00 (see class doc for
                // the bit4/ramp divergence from Pi, and for why the high
                // byte must not be omitted).
                FLAGS_TOTAL_DISTANCE_AND_INCLINATION,
                0x00,
                (speed and 0xFF).toByte(),
                ((speed shr 8) and 0xFF).toByte(),
                (distance and 0xFF).toByte(),
                ((distance shr 8) and 0xFF).toByte(),
                ((distance shr 16) and 0xFF).toByte(),
                (inclination and 0xFF).toByte(),
                ((inclination shr 8) and 0xFF).toByte(),
                (rampAngle and 0xFF).toByte(),
                ((rampAngle shr 8) and 0xFF).toByte()
            )
        }

    companion object {
        /**
         * Low flags byte (of the uint16 LE flags): bit 0 clear (speed
         * present), bit 2 total distance present, bit 3 inclination
         * present, bit 4 ramp angle present (we always send the field).
         */
        const val FLAGS_TOTAL_DISTANCE_AND_INCLINATION: Byte = 0x1C

        /** FTMS Feature value: total distance + inclination + ramp supported, no target settings. */
        val FEATURE_VALUE: ByteArray = byteArrayOf(
            0x1C, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00
        )

        /** Supported speed range: 0.00–35.40 km/h in 0.10 km/h steps. */
        val SUPPORTED_SPEED_RANGE_VALUE: ByteArray = byteArrayOf(
            0x00, 0x00,
            0xD4.toByte(), 0x0D,
            0x0A, 0x00
        )

        /** Supported inclination range: 0.0–15.0 % in 0.5 % steps. */
        val SUPPORTED_INCLINATION_RANGE_VALUE: ByteArray = byteArrayOf(
            0x00, 0x00,
            0x96.toByte(), 0x00,
            0x05, 0x00
        )

        private const val CONTROL_POINT_RESPONSE = 0x80.toByte()
        private const val CONTROL_POINT_SUCCESS: Byte = 0x01
        private const val CONTROL_POINT_NOT_SUPPORTED: Byte = 0x02
        private val CONTROL_POINT_ACCEPTED = setOf(0x00, 0x01, 0x07, 0x08)

        /**
         * FTMS Control Point indication answering [request], or null for an
         * empty write. Only request-control/reset/start/stop are accepted;
         * target-set requests are not supported (no motor control).
         */
        fun controlPointResponse(request: ByteArray): ByteArray? {
            if (request.isEmpty()) return null
            val opcode = request[0]
            val result = if (opcode.toInt() in CONTROL_POINT_ACCEPTED) {
                CONTROL_POINT_SUCCESS
            } else {
                CONTROL_POINT_NOT_SUPPORTED
            }
            return byteArrayOf(CONTROL_POINT_RESPONSE, opcode, result)
        }
    }
}

/**
 * Tracks belt distance from tapped speed over time and produces RSC
 * measurements whose total distance never decreases.
 *
 * Mirrors the Pi footpod's distance accounting (pi-pod/treadpod_pod/protocol.py):
 * distance is integrated from speed while [moving] is true and clamped to be
 * monotonic even if the clock or speed input moves backwards.
 */
class FootpodTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    private var lastTickMs: Long? = null

    /** Current tapped belt speed in kph. */
    var speedKph: Double = 0.0
        private set

    /** Accumulated belt distance in metres. Never decreases. */
    var totalDistanceMeters: Double = 0.0
        private set

    /**
     * Sets the current belt speed and folds elapsed time at the previous
     * speed into the distance total.
     */
    fun setSpeed(kph: Double) {
        advanceTo(clockMs())
        speedKph = maxOf(kph, 0.0)
    }

    /**
     * Returns the measurement to advertise right now, advancing distance first.
     *
     * Cadence is deliberately not synthesized from belt speed. The tracker
     * always sends cadence 0 ("unknown"), leaving cadence estimation to the
     * watch's own sensors/algorithms.
     */
    fun measurement(): RscMeasurement {
        advanceTo(clockMs())
        return RscMeasurement.fromKph(speedKph, UNKNOWN_CADENCE, totalDistanceMeters)
    }

    /**
     * Current FTMS treadmill measurement at [inclinePercent]. Distance is
     * advanced first, exactly as for the RSC measurement, so both channels
     * stay in lock-step. Callers clamp incline to the treadmill UI range.
     */
    fun treadmillMeasurement(inclinePercent: Double): TreadmillMeasurement {
        advanceTo(clockMs())
        return TreadmillMeasurement(
            metersPerSecond = speedKph * RscMeasurement.METERS_PER_SECOND_PER_KPH,
            totalDistanceMeters = totalDistanceMeters,
            inclinePercent = inclinePercent
        )
    }

    private fun advanceTo(nowMs: Long) {
        val last = lastTickMs
        lastTickMs = nowMs
        if (last == null) return
        val elapsedSeconds = (nowMs - last).coerceAtLeast(0L) / 1000.0
        if (elapsedSeconds <= 0.0 || speedKph <= 0.0) return
        val deltaMeters = speedKph * RscMeasurement.METERS_PER_SECOND_PER_KPH * elapsedSeconds
        totalDistanceMeters += deltaMeters
    }

    companion object {
        /**
         * Cadence sent in every measurement. Zero means the footpod does not
         * supply cadence; the watch must estimate it itself. Earlier hardware
         * tests used a dummy 170 and then 85 because Pace 4 doubles footpod
         * cadence in its display (170→340, 85→170), but synthesizing cadence
         * from belt speed is not real footpod data.
         */
        const val UNKNOWN_CADENCE = 0
    }
}
