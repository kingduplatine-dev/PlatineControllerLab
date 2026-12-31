package com.platinelab.controller

/** Builds numbered HID Output report packets for Android USB bulk transfers. */
internal object HidOutputTransfer {
    fun buildPacket(reportId: Int, payload: ByteArray): ByteArray? {
        // Report IDs are one byte. Reject invalid values instead of silently
        // truncating them and potentially sending a different valid report.
        if (reportId !in 1..0xff) return null
        return ByteArray(payload.size + 1).also { packet ->
            packet[0] = reportId.toByte()
            payload.copyInto(packet, destinationOffset = 1)
        }
    }
}
