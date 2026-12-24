package com.platinelab.controller

/**
 * Decoder for the standard DualSense USB input report (report ID 0x01).
 * Stick bytes are kept raw: no deadzone, smoothing, or center correction is applied.
 */
data class DualSenseStickSample(
    val leftX: Int,
    val leftY: Int,
    val rightX: Int,
    val rightY: Int
) {
    companion object {
        fun fromUsbReport(report: ByteArray, length: Int = report.size): DualSenseStickSample? {
            if (length < 5 || (report[0].toInt() and 0xff) != 0x01) return null
            return DualSenseStickSample(
                leftX = report[1].toInt() and 0xff,
                leftY = report[2].toInt() and 0xff,
                rightX = report[3].toInt() and 0xff,
                rightY = report[4].toInt() and 0xff
            )
        }
    }
}
