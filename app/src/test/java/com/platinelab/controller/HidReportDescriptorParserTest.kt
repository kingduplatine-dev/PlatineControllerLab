package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HidReportDescriptorParserTest {
    private fun item(prefix: Int, vararg data: Int): List<Byte> =
        listOf(prefix.toByte()) + data.map { it.toByte() }

    private fun featureReport(reportId: Int, reportSize: Int, reportCount: Int): List<Byte> =
        item(0x85, reportId) + item(0x75, reportSize) + item(0x95, reportCount) + item(0xB1, 0x02)

    @Test
    fun parsesDualSenseFeatureReportLengths() {
        val descriptor = featureReport(0x80, 8, 63) +
            featureReport(0x81, 8, 63) +
            featureReport(0x82, 8, 63) +
            featureReport(0x83, 8, 4) +
            featureReport(0x20, 8, 63)

        assertEquals(
            mapOf(0x80 to 63, 0x81 to 63, 0x82 to 63, 0x83 to 4, 0x20 to 63),
            HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray())
        )
    }

    @Test
    fun roundsNonByteAlignedFeatureReportsUp() {
        val descriptor = item(0x85, 7) + item(0x75, 5) + item(0x95, 3) + item(0xB1, 0x02)
        assertEquals(mapOf(7 to 2), HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray()))
    }

    @Test
    fun honorsGlobalPushAndPop() {
        val descriptor = item(0x85, 1) + item(0x75, 8) + item(0x95, 2) +
            item(0xA4) + // Push globals
            item(0x85, 2) + item(0x95, 4) + item(0xB1, 0x02) +
            item(0xB4) + // Pop globals
            item(0xB1, 0x02)

        assertEquals(
            mapOf(1 to 2, 2 to 4),
            HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray())
        )
    }

    @Test
    fun skipsLongItemsAndIgnoresInputAndOutputItems() {
        val descriptor = item(0x85, 9) + item(0x75, 8) + item(0x95, 2) +
            item(0xFE, 2, 0x77, 0x11, 0x22) +
            item(0x81, 0x02) + // Input, not Feature
            item(0x91, 0x02) + // Output, not Feature
            item(0xB1, 0x02)

        assertEquals(mapOf(9 to 2), HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray()))
    }

    @Test
    fun rejectsReportIdsOutsideTheOneByteHidRange() {
        val descriptor = item(0x87, 0x00, 0x01, 0x00, 0x00) + // Four-byte Report ID = 256
            item(0x75, 8) + item(0x95, 2) + item(0xB1, 0x02) +
            item(0x85, 5) + item(0xB1, 0x02)

        assertEquals(mapOf(5 to 2), HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray()))
    }

    @Test
    fun malformedTrailingItemsDoNotCrashOrInventReports() {
        val descriptor = item(0x85, 4) + item(0x75, 8) + item(0x95, 2) +
            item(0xB1, 0x02) + listOf(0x75.toByte(), 0x08.toByte(), 0x95.toByte())

        assertEquals(mapOf(4 to 2), HidReportDescriptorParser.parseFeatureReportLengths(descriptor.toByteArray()))
        assertTrue(HidReportDescriptorParser.parseFeatureReportLengths(byteArrayOf(0xFE.toByte(), 0x05)) .isEmpty())
    }
}
