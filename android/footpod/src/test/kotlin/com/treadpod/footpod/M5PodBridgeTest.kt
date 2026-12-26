package com.treadpod.footpod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M5PodBridgeTest {

    @Test
    fun parseStatusReturnsNullForShortPayload() {
        assertNull(M5PodBridge.parseStatus(byteArrayOf()))
        assertNull(M5PodBridge.parseStatus(byteArrayOf(0x01, 0x00)))
    }

    @Test
    fun parseStatusDecodesWatchSubscribedAndSpeed() {
        // 12.50 km/h = 1250 = 0x04E2 -> LE: 0xE2, 0x04
        val status = M5PodBridge.parseStatus(byteArrayOf(0x01, 0xE2.toByte(), 0x04))
        assertTrue(status!!.watchSubscribed)
        assertEquals(1250, status.speedCentiKph)
    }

    @Test
    fun parseStatusDecodesWaitingForWatchAndZeroSpeed() {
        val status = M5PodBridge.parseStatus(byteArrayOf(0x00, 0x00, 0x00))
        assertFalse(status!!.watchSubscribed)
        assertEquals(0, status.speedCentiKph)
    }
}
