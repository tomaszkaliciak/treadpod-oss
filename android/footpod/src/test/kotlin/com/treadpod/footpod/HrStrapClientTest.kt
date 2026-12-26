package com.treadpod.footpod

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HrStrapClientTest {

    @Test
    fun `parses 8-bit heart rate`() {
        val bytes = byteArrayOf(0x00, 148.toByte())
        assertEquals(148, HrStrapClient.parseHeartRateMeasurement(bytes))
    }

    @Test
    fun `parses 16-bit heart rate`() {
        val bytes = byteArrayOf(0x01, 0x04, 0x01) // 260 bpm
        assertEquals(260, HrStrapClient.parseHeartRateMeasurement(bytes))
    }

    @Test
    fun `returns null for truncated payloads`() {
        assertNull(HrStrapClient.parseHeartRateMeasurement(byteArrayOf()))
        assertNull(HrStrapClient.parseHeartRateMeasurement(byteArrayOf(0x00)))
        assertNull(HrStrapClient.parseHeartRateMeasurement(byteArrayOf(0x01, 0x64)))
    }
}
