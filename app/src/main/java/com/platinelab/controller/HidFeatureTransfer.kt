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
    fun findFeatureReportLength(reportId: Int, lengths: Map<Int, Int>): Int? {
        if (reportId !in 1..0xff) return null
        return lengths[reportId]?.takeIf { it in 1..0xfffe }
    }

    private fun validateTransfer(reportId: Int, interfaceId: Int, reportLength: Int) {
        require(reportId in 1..0xff) { "HID Feature Report ID must be in 1..255" }
        require(interfaceId in 0..0xff) { "USB interface number must be in 0..255" }
        // USB control-transfer wLength is 16-bit and includes the Report ID byte.
        require(reportLength in 1..0xfffe) { "Feature report payload length must be in 1..65534" }
    }

    fun buildGetReport(reportId: Int, interfaceId: Int, reportLength: Int): HidControlTransfer {
        validateTransfer(reportId, interfaceId, reportLength)
        val id = reportId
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
        validateTransfer(reportId, interfaceId, reportLength)
        if (payload.size > reportLength) return null
        val id = reportId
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
        require(reportLength in 1..0xfffe) { "Feature report payload length must be in 1..65534" }
        return transferred == reportLength || transferred == reportLength + 1
    }

}
