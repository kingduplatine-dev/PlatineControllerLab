package com.platinelab.controller

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HidOutputTransferTest {
    @Test
    fun packetPrependsReportIdToPayload() {
        assertArrayEquals(
            byteArrayOf(0x02, 0x01, 0x02, 0x03),
            HidOutputTransfer.buildPacket(0x02, byteArrayOf(1, 2, 3))
        )
    }

    @Test
    fun packetAllowsHighestOneByteReportId() {
        assertArrayEquals(
            byteArrayOf(0xff.toByte(), 0x55),
            HidOutputTransfer.buildPacket(0xff, byteArrayOf(0x55))
        )
    }

    @Test
    fun packetRejectsInvalidReportIdsInsteadOfAliasing() {
        assertNull(HidOutputTransfer.buildPacket(0, byteArrayOf(1)))
        assertNull(HidOutputTransfer.buildPacket(-1, byteArrayOf(1)))
        assertNull(HidOutputTransfer.buildPacket(0x102, byteArrayOf(1)))
    }
}
