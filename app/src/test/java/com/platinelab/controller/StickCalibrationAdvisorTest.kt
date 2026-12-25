package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationAdvisorTest {
    private fun samples(x: Int = 128, y: Int = 127, count: Int = 120) =
        List(count) { DualSenseStickSample(x, y, 128, 127) }

    @Test fun requiresEnoughSamples() {
        assertNull(StickCalibrationAdvisor.analyze(samples(count = 29)))
    }

    @Test fun identifiesStableCenteredSticks() {
        val result = StickCalibrationAdvisor.analyze(samples())
        assertNotNull(result)
        assertEquals(StickAdviceStatus.CENTERED, result!!.status)
        assertTrue(result.confidence > 0.9)
    }

    @Test fun detectsPossibleCenterOffsetWithoutApplyingCorrection() {
        val result = StickCalibrationAdvisor.analyze(samples(x = 134))
        assertNotNull(result)
        assertEquals(StickAdviceStatus.POSSIBLE_CENTER_OFFSET, result!!.status)
        assertEquals(6.5, result.leftX.offsetFromNominal, 0.001)
        assertTrue(result.centerCorrectionSuggested)
    }

    @Test fun weakCaptureDoesNotRecommendCenterCalibration() {
        val data = List(30) { DualSenseStickSample(140, 127, 128, 127) }
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertEquals(StickAdviceStatus.POSSIBLE_CENTER_OFFSET, result!!.status)
        assertTrue(result.confidence < StickCalibrationAdvice.MIN_CORRECTION_CONFIDENCE)
        assertTrue(!result.centerCorrectionSuggested)
        assertTrue(result.explanation.contains("confidence is too low"))
    }

    @Test fun strongStableCaptureCanRecommendSupportedCenterCalibration() {
        val data = List(120) { DualSenseStickSample(140, 127, 128, 127) }
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertTrue(result!!.centerCorrectionSuggested)
        assertTrue(result.confidence >= StickCalibrationAdvice.MIN_CORRECTION_CONFIDENCE)
    }

    @Test fun rawMedian127HasOffsetMinusHalfNotMinusTenPointFive() {
        val data = List(120) { DualSenseStickSample(131, 129, 130, 127) }
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertEquals(127.0, result!!.rightY.median, 0.001)
        assertEquals(-0.5, result.rightY.offsetFromNominal, 0.001)
    }

    @Test fun movementTakesPriorityOverOffset() {
        val data = samples().toMutableList()
        data[0] = DualSenseStickSample(100, 127, 128, 127)
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertEquals(StickAdviceStatus.MOVEMENT_DETECTED, result!!.status)
        assertTrue(!result.centerCorrectionSuggested)
    }

    @Test fun robustMedianIgnoresAnIsolatedSpikeButReportsCaptureMovement() {
        val data = samples().toMutableList()
        data[0] = DualSenseStickSample(255, 127, 128, 127)
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertEquals(StickAdviceStatus.MOVEMENT_DETECTED, result!!.status)
        assertEquals(128.0, result.leftX.median, 0.001)
    }

    @Test fun reportsExcessiveNoiseWhenCaptureRangeIsSmallButJitterIsHigh() {
        val data = List(120) { i ->
            val x = if (i % 2 == 0) 124 else 132
            DualSenseStickSample(x, 127, 128, 127)
        }
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        assertEquals(StickAdviceStatus.EXCESSIVE_NOISE, result!!.status)
    }
}
