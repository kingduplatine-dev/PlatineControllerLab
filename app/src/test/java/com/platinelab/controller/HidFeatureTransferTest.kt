package com.platinelab.controller

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HidFeatureTransferTest {
    @Test
    fun setReportPrependsReportIdAndPadsToDescriptorLength() {
        val transfer = HidFeatureTransfer.buildSetReport(0x80, 3, byteArrayOf(0x0c, 0x02), 4)!!
        assertEquals(0x21, transfer.requestType)
        assertEquals(0x09, transfer.request)
        assertEquals(0x0380, transfer.value)
        assertEquals(3, transfer.index)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x0c, 0x02, 0, 0), transfer.data)
    }

    @Test
    fun setReportPreservesFullPayloadAndReportId() {
        val payload = ByteArray(63) { it.toByte() }
        val transfer = HidFeatureTransfer.buildSetReport(0x82, 5, payload, 63)!!
        assertEquals(64, transfer.data.size)
        assertEquals(0x82.toByte(), transfer.data[0])
        assertArrayEquals(payload, transfer.data.copyOfRange(1, 64))
        assertEquals(0x0382, transfer.value)
    }

    @Test
    fun setReportRejectsPayloadLargerThanDescriptor() {
        assertNull(HidFeatureTransfer.buildSetReport(0x80, 3, ByteArray(5), 4))
    }

    @Test
    fun getReportUsesClassInterfaceInRequestAndReservesReportIdByte() {
        val transfer = HidFeatureTransfer.buildGetReport(0x81, 3, 63)
        assertEquals(0xA1, transfer.requestType)
        assertEquals(0x01, transfer.request)
        assertEquals(0x0381, transfer.value)
        assertEquals(3, transfer.index)
        assertEquals(64, transfer.data.size)
    }
    @Test
    fun setReportAcceptsCompleteLengthWithOrWithoutReportIdByte() {
        assertEquals(true, HidFeatureTransfer.isSetReportSuccess(63, 63))
        assertEquals(true, HidFeatureTransfer.isSetReportSuccess(64, 63))
    }

    @Test
    fun setReportRejectsShortOrFailedTransfers() {
        assertEquals(false, HidFeatureTransfer.isSetReportSuccess(62, 63))
        assertEquals(false, HidFeatureTransfer.isSetReportSuccess(0, 63))
        assertEquals(false, HidFeatureTransfer.isSetReportSuccess(-1, 63))
    }

    @Test(expected = IllegalArgumentException::class)
    fun getReportRejectsZeroReportId() {
        HidFeatureTransfer.buildGetReport(0, 0, 63)
    }

    @Test(expected = IllegalArgumentException::class)
    fun setReportRejectsReportIdOutsideOneByteRange() {
        HidFeatureTransfer.buildSetReport(256, 0, byteArrayOf(1), 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun getReportRejectsInterfaceNumberOutsideOneByteRange() {
        HidFeatureTransfer.buildGetReport(1, 256, 63)
    }

    @Test(expected = IllegalArgumentException::class)
    fun getReportRejectsControlTransferLengthOverflow() {
        HidFeatureTransfer.buildGetReport(1, 0, 65535)
    }

    @Test(expected = IllegalArgumentException::class)
    fun setReportSuccessRejectsLengthOverflow() {
        HidFeatureTransfer.isSetReportSuccess(1, Int.MAX_VALUE)
    }

    @Test
    fun featureReportLookupRejectsIdsThatWouldAliasAfterByteMasking() {
        val lengths = mapOf(0x81 to 63)
        assertEquals(63, HidFeatureTransfer.findFeatureReportLength(0x81, lengths))
        assertNull(HidFeatureTransfer.findFeatureReportLength(0x181, lengths))
        assertNull(HidFeatureTransfer.findFeatureReportLength(-127, lengths))
        assertNull(HidFeatureTransfer.findFeatureReportLength(0, lengths))
    }

    @Test
    fun featureReportLookupRejectsInvalidDescriptorLengths() {
        assertNull(HidFeatureTransfer.findFeatureReportLength(0x81, mapOf(0x81 to 0)))
        assertNull(HidFeatureTransfer.findFeatureReportLength(0x81, mapOf(0x81 to 65535)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun getReportRejectsReportIdAboveOneByteRange() {
        HidFeatureTransfer.buildGetReport(0x181, 0, 63)
    }

    @Test(expected = IllegalArgumentException::class)
    fun setReportRejectsNegativeInterfaceNumber() {
        HidFeatureTransfer.buildSetReport(0x81, -1, byteArrayOf(1), 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun getReportRejectsNegativePayloadLength() {
        HidFeatureTransfer.buildGetReport(0x81, 0, -1)
    }

}
