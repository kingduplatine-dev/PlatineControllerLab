package com.platinelab.controller

/**
 * Builds USB HID class control transfers for numbered Feature reports.
 * WebHID payloads omit Report ID; USB control data includes it.
 */
internal data class HidControlTransfer(
    val requestType: Int,
    val request: Int,
    val value: Int,
    val index: Int,
    val data: ByteArray
)

internal object HidFeatureTransfer {
    fun buildGetReport(reportId: Int, interfaceId: Int, reportLength: Int): HidControlTransfer {
        require(reportLength > 0)
        val id = reportId and 0xff
        return HidControlTransfer(
            requestType = 0xA1,
            request = 0x01,
            value = (0x03 shl 8) or id,
            index = interfaceId,
            data = ByteArray(reportLength + 1)
        )
    }

    fun buildSetReport(
        reportId: Int,
        interfaceId: Int,
        payload: ByteArray,
        reportLength: Int
    ): HidControlTransfer? {
        require(reportLength > 0)
        if (payload.size > reportLength) return null
        val id = reportId and 0xff
        val data = ByteArray(reportLength + 1)
        data[0] = id.toByte()
        payload.copyInto(data, destinationOffset = 1)
        return HidControlTransfer(
            requestType = 0x21,
            request = 0x09,
            value = (0x03 shl 8) or id,
            index = interfaceId,
            data = data
        )
    }
    /**
     * Android USB stacks may report the Feature SET_REPORT transfer length
     * with or without the leading Report ID byte. Accept only either complete
     * representation; never treat a short transfer as success.
     */
    fun isSetReportSuccess(transferred: Int, reportLength: Int): Boolean {
        require(reportLength > 0)
        return transferred == reportLength || transferred == reportLength + 1
    }

}
