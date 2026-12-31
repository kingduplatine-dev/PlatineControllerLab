package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualSenseStickSampleTest {
    @Test fun decodesUnsignedRawStickBytesAndTimestamp() {
        val sample = DualSenseStickSample.fromUsbReport(
            byteArrayOf(0x01, 0x00, 0x7f, 0x80.toByte(), 0xff.toByte()),
            length = 5,
            capturedAtNanos = 123456L
        )
        assertEquals(0, sample!!.leftX)
        assertEquals(127, sample.leftY)
        assertEquals(128, sample.rightX)
        assertEquals(255, sample.rightY)
        assertEquals(123456L, sample.capturedAtNanos)
    }

    @Test fun rejectsReportedLengthShorterThanRequiredStickFields() {
        assertNull(DualSenseStickSample.fromUsbReport(byteArrayOf(1, 2, 3, 4, 5), length = 4))
    }

    @Test fun rejectsBackingBufferShorterThanRequiredFields() {
        assertNull(DualSenseStickSample.fromUsbReport(byteArrayOf(1, 2, 3, 4), length = 5))
        assertNull(DualSenseStickSample.fromUsbReport(byteArrayOf(), length = 5))
    }

    @Test fun rejectsReportedLengthLargerThanBackingBuffer() {
        assertNull(DualSenseStickSample.fromUsbReport(byteArrayOf(1, 2, 3, 4, 5), length = 6))
    }

    @Test fun rejectsUnexpectedInputReportId() {
        assertNull(DualSenseStickSample.fromUsbReport(byteArrayOf(2, 2, 3, 4, 5), length = 5))
    }
}
