package com.platinelab.controller

/**
 * Decoder for the standard DualSense USB input report (report ID 0x01).
 * Stick bytes are kept raw: no deadzone, smoothing, or center correction is applied.
 */
data class DualSenseStickSample(
    val leftX: Int,
    val leftY: Int,
    val rightX: Int,
    val rightY: Int,
    // Monotonic host timestamp captured when the USB input report is received.
    // Zero means timing was not recorded (keeps synthetic/legacy samples compatible).
    val capturedAtNanos: Long = 0L
) {
    companion object {
        fun fromUsbReport(report: ByteArray, length: Int = report.size, capturedAtNanos: Long = 0L): DualSenseStickSample? {
            // Validate both the caller-reported byte count and the backing buffer before indexing.
            if (report.size < 5 || length < 5 || length > report.size || (report[0].toInt() and 0xff) != 0x01) return null
            return DualSenseStickSample(
                leftX = report[1].toInt() and 0xff,
                leftY = report[2].toInt() and 0xff,
                rightX = report[3].toInt() and 0xff,
                rightY = report[4].toInt() and 0xff,
                capturedAtNanos = capturedAtNanos
            )
        }
    }
}
