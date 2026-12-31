package com.platinelab.controller

/**
 * Pure HID report-descriptor parser. Report lengths exclude the Report-ID byte,
 * matching the payload length expected by WebHID and Android's feature bridge.
 */
internal object HidReportDescriptorParser {
    private data class Globals(val reportSize: Int, val reportCount: Int, val reportId: Int)

    fun parseFeatureReportLengths(descriptor: ByteArray): Map<Int, Int> {
        var reportSize = 0
        var reportCount = 0
        var reportId = 0
        val stack = ArrayDeque<Globals>()
        val bitsById = mutableMapOf<Int, Long>()
        var offset = 0

        while (offset < descriptor.size) {
            val prefix = descriptor[offset++].toInt() and 0xff
            if (prefix == 0xfe) {
                // Long item: prefix, data length, long-item tag, then payload.
                if (offset + 1 >= descriptor.size) break
                val dataLength = descriptor[offset].toInt() and 0xff
                offset += 2
                if (dataLength > descriptor.size - offset) break
                offset += dataLength
                continue
            }

            val sizeCode = prefix and 0x03
            val dataSize = when (sizeCode) { 0 -> 0; 1 -> 1; 2 -> 2; else -> 4 }
            if (offset + dataSize > descriptor.size) break
            var value = 0
            for (i in 0 until dataSize) {
                value = value or ((descriptor[offset + i].toInt() and 0xff) shl (8 * i))
            }
            offset += dataSize

            val itemType = (prefix shr 2) and 0x03
            val itemTag = (prefix shr 4) and 0x0f
            if (itemType == 1) {
                when (itemTag) {
                    7 -> reportSize = value
                    // HID Report IDs are one byte; zero is reserved for unnumbered reports.
                    8 -> reportId = if (value in 1..0xff) value else -1
                    9 -> reportCount = value
                    10 -> stack.addLast(Globals(reportSize, reportCount, reportId))
                    11 -> if (stack.isNotEmpty()) {
                        val previous = stack.removeLast()
                        reportSize = previous.reportSize
                        reportCount = previous.reportCount
                        reportId = previous.reportId
                    }
                }
            } else if (itemType == 0 && itemTag == 11 && reportId in 0..0xff && reportSize > 0 && reportCount > 0) {
                val bits = reportSize.toLong() * reportCount.toLong()
                if (bits <= 65536L) {
                    bitsById[reportId] = (bitsById[reportId] ?: 0L) + bits
                }
            }
        }

        return bitsById.mapValues { (_, bits) -> ((bits + 7L) / 8L).toInt() }
            .filterValues { it > 0 }
    }
}
