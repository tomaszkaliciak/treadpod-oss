package com.treadpod.footpod

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RscMeasurementTest {

    @Test
    fun `encoded measurement has flags speed cadence and distance`() {
        // 10 km/h = 2.777... m/s -> 711 in 1/256 m/s units (711.11 rounds to 711 = 0x02C7).
        // 123.45 m -> 1234 in 0.1 m units (1234 = 0x04D2), floored.
        val measurement = RscMeasurement.fromKph(
            kph = 10.0,
            cadence = 170,
            totalDistanceMeters = 123.45
        )

        val expected = byteArrayOf(
            0x02, // flags: total distance present
            0xC7.toByte(), 0x02, // speed LE
            170.toByte(), // cadence
            0xD2.toByte(), 0x04, 0x00, 0x00 // distance LE, 1234 tenth-metres
        )
        assertArrayEquals(expected, measurement.encoded)
        assertEquals(8, measurement.encoded.size)
    }

    @Test
    fun `encoded measurement clamps negative values`() {
        val measurement = RscMeasurement(
            metersPerSecond = -1.0,
            cadence = -5,
            totalDistanceMeters = -10.0
        )

        val encoded = measurement.encoded
        assertEquals(0x02, encoded[0].toInt())
        assertEquals(0, encoded[1].toInt())
        assertEquals(0, encoded[2].toInt())
        assertEquals(0, encoded[3].toInt())
        assertEquals(0, encoded[4].toInt())
        assertEquals(0, encoded[7].toInt())
    }

    @Test
    fun `tracker integrates distance and stays monotonic`() {
        var nowMs = 0L
        val tracker = FootpodTracker(clockMs = { nowMs })

        tracker.setSpeed(10.0)
        nowMs = 10_000L // 10 s at 10 km/h = 27.777... m
        val first = tracker.measurement()
        assertEquals(27.777777777777779, first.totalDistanceMeters, 0.0001)
        assertEquals(0, first.cadence)
        assertTrue(first.metersPerSecond > 0.0)

        // Speed drop and a backwards clock step must never decrease distance.
        tracker.setSpeed(0.0)
        nowMs = 5_000L
        val stopped = tracker.measurement()
        assertEquals(0, stopped.cadence)
        assertEquals(first.totalDistanceMeters, stopped.totalDistanceMeters, 0.0001)
    }

    @Test
    fun `tracker does not synthesize cadence from belt speed`() {
        var nowMs = 0L
        val tracker = FootpodTracker(clockMs = { nowMs })

        tracker.setSpeed(10.0)
        nowMs = 1_000L

        // 0 tells the watch that the footpod supplies no cadence; the watch
        // must estimate cadence from its own sensors.
        assertEquals(0, tracker.measurement().cadence)
    }

    @Test
    fun `treadmill measurement matches Pi reference vector except ramp flag`() {
        // Pi test vector (pi-pod/tests/test_protocol.py): 6 mph, 1234.5 m, 5% grade.
        // Deliberate divergence from Pi: flags byte 0x1C (bit4 ramp present)
        // instead of Pi's 0x0C -- see TreadmillMeasurement class doc. All
        // other bytes identical to the Pi vector.
        val sixMphInMetersPerSecond = 6.0 * 0.44704
        val measurement = TreadmillMeasurement(
            metersPerSecond = sixMphInMetersPerSecond,
            totalDistanceMeters = 1234.5,
            inclinePercent = 5.0
        )

        val expectedHex = "1c00c603d2040032001d00"
        val actualHex = measurement.encoded.joinToString("") { "%02x".format(it) }
        assertEquals(expectedHex, actualHex)
    }

    @Test
    fun `treadmill measurement encodes incline in tenths of a percent`() {
        val measurement = TreadmillMeasurement(0.0, 0.0, 2.5)

        // Layout: flags uint16 (0..1), speed (2..3), distance uint24 (4..6),
        // inclination sint16 (7..8), ramp sint16 (9..10).
        assertEquals(11, measurement.encoded.size)
        // Flags 0x001C: total distance + inclination + ramp present (bit4
        // set because the ramp field is always appended; see class doc).
        assertEquals(0x1C, measurement.encoded[0].toInt())
        assertEquals(0, measurement.encoded[1].toInt())
        // Inclination sint16 LE: 25 = 0x0019.
        assertEquals(25, measurement.encoded[7].toInt() and 0xFF)
        assertEquals(0, measurement.encoded[8].toInt())
    }

    @Test
    fun `control point response accepts request control reset start stop`() {
        for (opcode in listOf(0x00, 0x01, 0x07, 0x08)) {
            assertArrayEquals(
                byteArrayOf(0x80.toByte(), opcode.toByte(), 0x01),
                TreadmillMeasurement.controlPointResponse(byteArrayOf(opcode.toByte()))
            )
        }
        // Set-target (0x03): no motor control, so not supported.
        assertArrayEquals(
            byteArrayOf(0x80.toByte(), 0x03, 0x02),
            TreadmillMeasurement.controlPointResponse(byteArrayOf(0x03))
        )
        assertEquals(null, TreadmillMeasurement.controlPointResponse(ByteArray(0)))
    }

    @Test
    fun `tracker treadmill measurement shares RSC distance and requested incline`() {
        var nowMs = 0L
        val tracker = FootpodTracker(clockMs = { nowMs })

        tracker.setSpeed(10.0)
        nowMs = 10_000L
        val treadmill = tracker.treadmillMeasurement(inclinePercent = 7.5)

        assertEquals(27.777777777777779, treadmill.totalDistanceMeters, 0.0001)
        assertEquals(7.5, treadmill.inclinePercent, 0.0001)
        assertEquals(
            10.0 * RscMeasurement.METERS_PER_SECOND_PER_KPH,
            treadmill.metersPerSecond,
            0.0001
        )
    }

    @Test
    fun `tracker starts at zero and does not count time before first tick`() {
        var nowMs = 100_000L
        val tracker = FootpodTracker(clockMs = { nowMs })

        tracker.setSpeed(12.0)
        val measurement = tracker.measurement()
        assertEquals(0.0, measurement.totalDistanceMeters, 0.0001)
    }
}
