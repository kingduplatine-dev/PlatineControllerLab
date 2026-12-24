package com.platinelab.controller

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import java.io.IOException

/**
 * Experimental DualSense USB HID feature-report transport.
 * Command sequence follows the public dualshock-tools reference implementation.
 * The exact controller firmware/revision still requires real-device validation.
 */
class DualSenseProtocol(private val connection: UsbDeviceConnection, private val intf: UsbInterface) {
    companion object {
        private const val HID_SET_REPORT = 0x09
        private const val HID_GET_REPORT = 0x01
        private const val FEATURE_REPORT = 0x03
    }

    private fun setFeature(reportId: Int, payload: ByteArray) {
        require(payload.size <= 62) { "تقرير HID أطول من الحد المسموح" }
        // HID SET_REPORT carries the report ID as the first data byte.
        val data = ByteArray(payload.size + 1)
        data[0] = reportId.toByte()
        payload.copyInto(data, destinationOffset = 1)
        val value = (FEATURE_REPORT shl 8) or reportId
        val sent = connection.controlTransfer(0x21, HID_SET_REPORT, value, intf.id, data, data.size, 1500)
        if (sent != data.size) throw IOException("فشل إرسال تقرير HID 0x${reportId.toString(16)} (sent=$sent)")
    }

    private fun getFeature(reportId: Int, payloadLength: Int): ByteArray {
        // DualSense GET feature transfer includes the report-ID byte before the payload.
        val data = ByteArray(payloadLength + 1)
        val value = (FEATURE_REPORT shl 8) or reportId
        val received = connection.controlTransfer(0xA1, HID_GET_REPORT, value, intf.id, data, data.size, 1500)
        if (received != data.size) throw IOException("استجابة HID غير مكتملة للتقرير 0x${reportId.toString(16)}")
        return data.copyOfRange(1, received)
    }

    private fun sendAndVerifyCenter(mode: Int) {
        setFeature(0x82, byteArrayOf(mode.toByte(), 1, 1))
        if (mode == 2) return // The reference tool does not request a response after finalizing.
        val response = getFeature(0x83, 4)
        val expected = byteArrayOf(1, 1, 1, 0xff.toByte())
        if (!response.contentEquals(expected)) {
            throw IOException("رد غير متوقع من اليد: " + response.joinToString(" ") { "%02X".format(it) })
        }
    }

    fun beginCenterCalibration() = sendAndVerifyCenter(1)
    fun takeCenterSample() = sendAndVerifyCenter(3)
    fun endCenterCalibration() = sendAndVerifyCenter(2)

    /**
     * Read-only NVS status query referenced by the upstream DualShock Calibration GUI.
     * This does not unlock NVS or write calibration data.
     */
    fun queryMemoryStatus(): String {
        setFeature(0x80, byteArrayOf(3, 3))
        val response = getFeature(0x81, 63)
        if (response.size < 4) throw IOException("استجابة حالة الذاكرة أقصر من المتوقع")
        val code = ((response[0].toInt() and 0xff) shl 24) or
            ((response[1].toInt() and 0xff) shl 16) or
            ((response[2].toInt() and 0xff) shl 8) or
            (response[3].toInt() and 0xff)
        return when (code) {
            0x15010100 -> "تغييرات بانتظار إعادة تشغيل اليد (pending reboot) — لم يتم حفظها بشكل دائم."
            0x03030201 -> "الذاكرة مقفلة (locked)."
            0x03030200 -> "الذاكرة مفتوحة (unlocked) — لا تكتب أي بيانات."
            1, 2 -> "حالة الذاكرة غير معروفة (code=$code)."
            else -> "رد غير معروف من الذاكرة: 0x%08X".format(code)
        }
    }


    /**
     * Read-only request for the in-memory stick-module calibration block.
     * Mirrors the upstream GET command (device 12, action 2); no write/unlock is performed.
     * Values are returned raw because their semantic mapping is not fully documented here.
     */
    fun readInMemoryCalibration(): IntArray {
        setFeature(0x80, byteArrayOf(12, 2))
        Thread.sleep(100)
        val response = getFeature(0x81, 63)
        if (response.size < 28 ||
            (response[0].toInt() and 0xff) != 0x81 ||
            (response[1].toInt() and 0xff) != 12 ||
            ((response[2].toInt() and 0xff) != 2 && (response[2].toInt() and 0xff) != 4) ||
            (response[3].toInt() and 0xff) != 2
        ) {
            throw IOException("لم تُرجع اليد بيانات معايرة داخلية معروفة؛ لم يتم تعديل أي شيء.")
        }
        return IntArray(12) { index ->
            val offset = 4 + index * 2
            (response[offset].toInt() and 0xff) or
                ((response[offset + 1].toInt() and 0xff) shl 8)
        }
    }

    fun saveCalibrationPermanently(): Nothing =
        throw IOException("الحفظ الدائم معطّل مؤقتاً حتى اختبار قفل/فتح NVS والتحقق من Firmware اليد.")
}
