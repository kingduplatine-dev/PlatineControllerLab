package com.platinelab.controller

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import java.io.IOException

/**
 * DualSense USB HID feature-report transport.
 * Experimental: validate every report against the exact controller revision/firmware.
 * A successful USB transfer is not proof that calibration data was committed to NVS.
 */
class DualSenseProtocol(private val connection: UsbDeviceConnection, private val intf: UsbInterface) {
    companion object {
        const val HID_SET_REPORT = 0x09
        const val HID_GET_REPORT = 0x01
        const val FEATURE_REPORT = 0x03
        const val REPORT_LENGTH = 64
    }

    private fun setFeature(reportId: Int, payload: ByteArray) {
        val data = ByteArray(REPORT_LENGTH)
        payload.copyInto(data, endIndex = minOf(payload.size, data.size))
        val value = (FEATURE_REPORT shl 8) or reportId
        val sent = connection.controlTransfer(0x21, HID_SET_REPORT, value, intf.id, data, data.size, 1200)
        if (sent < 0) throw IOException("تعذر إرسال تقرير HID 0x${reportId.toString(16)}")
    }

    private fun getFeature(reportId: Int): ByteArray {
        val data = ByteArray(REPORT_LENGTH)
        val value = (FEATURE_REPORT shl 8) or reportId
        val received = connection.controlTransfer(0xA1, HID_GET_REPORT, value, intf.id, data, data.size, 1200)
        if (received < 4) throw IOException("لم تصل استجابة HID 0x${reportId.toString(16)}")
        return data
    }

    private fun command(payload: ByteArray, expected: Long): ByteArray {
        setFeature(0x82, payload)
        val response = getFeature(0x83)
        val word = ((response[0].toLong() and 0xff) shl 24) or
            ((response[1].toLong() and 0xff) shl 16) or
            ((response[2].toLong() and 0xff) shl 8) or
            (response[3].toLong() and 0xff)
        if (word != expected) throw IOException("رفضت اليد الأمر (0x${word.toString(16)})")
        return response
    }

    fun beginCenterCalibration() = command(byteArrayOf(1, 1, 1), 0x83010101L)
    fun takeCenterSample() = command(byteArrayOf(3, 1, 1), 0x83010101L)
    fun endCenterCalibration() = command(byteArrayOf(2, 1, 1), 0x83010102L)

    fun queryMemoryStatus(): String {
        setFeature(0x80, byteArrayOf(3, 3))
        val response = getFeature(0x81)
        val ret = ((response[1].toLong() and 0xff) shl 24) or
            ((response[2].toLong() and 0xff) shl 16) or
            ((response[3].toLong() and 0xff) shl 8) or
            (response[4].toLong() and 0xff)
        return when (ret) {
            0x15010100L -> "بانتظار إعادة التشغيل"
            0x03030201L -> "مقفولة — حالة الذاكرة تشير إلى الجاهزية"
            0x03030200L -> "مفتوحة — لا تفصل اليد"
            else -> "حالة غير معروفة (0x${ret.toString(16)})"
        }
    }

    fun saveCalibrationPermanently() {
        setFeature(0x80, byteArrayOf(3, 2, 101, 50, 64, 12))
        getFeature(0x81)
        setFeature(0x80, byteArrayOf(3, 1))
        getFeature(0x81)
    }
}
