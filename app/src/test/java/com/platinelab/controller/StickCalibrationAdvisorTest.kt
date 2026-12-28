package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationAdvisorTest {
    private fun samples(x: Int = 128, y: Int = 127, count: Int = 120) =
        List(count) { DualSenseStickSample(x, y, 128, 127) }

    @Test fun rejectsRawStickSamplesOutsideUnsignedByteRange() {
        val invalidSamples = listOf(
            DualSenseStickSample(256, 127, 128, 127),
            DualSenseStickSample(128, -1, 128, 127),
            DualSenseStickSample(128, 127, 256, 127),
            DualSenseStickSample(128, 127, 128, -1)
        )

        invalidSamples.forEach { invalid ->
            val data = List(120) { invalid }
            assertNull(StickCalibrationAdvisor.analyze(data))
        }
    }

    @Test fun rejectsOneCorruptedReportEvenWhenTheRestOfTheStationaryCaptureIsValid() {
        val valid = DualSenseStickSample(128, 127, 128, 127)
        val invalidReports = listOf(
            DualSenseStickSample(-1, 127, 128, 127),
            DualSenseStickSample(256, 127, 128, 127),
            DualSenseStickSample(128, -1, 128, 127),
            DualSenseStickSample(128, 256, 128, 127),
            DualSenseStickSample(128, 127, -1, 127),
            DualSenseStickSample(128, 127, 256, 127),
            DualSenseStickSample(128, 127, 128, -1),
            DualSenseStickSample(128, 127, 128, 256)
        )

        invalidReports.forEach { invalid ->
            val capture = List(119) { valid } + invalid
            assertNull(StickCalibrationAdvisor.analyze(capture))
        }
    }

    @Test fun sharedStationaryAxisGateAcceptsBoundaryQualityAndRejectsImpossibleEstimates() {
        val validBoundary = AxisCalibrationEstimate(
            median = 128.0,
            offsetFromNominal = 0.5,
            medianAbsoluteDeviation = 2.0,
            min = 124,
            max = 132
        )
        assertTrue(validBoundary.isTrustworthyStationaryCaptureAxis())

        val invalidEstimates = listOf(
            validBoundary.copy(min = -1),
            validBoundary.copy(min = 129, max = 128),
            validBoundary.copy(median = 133.0, offsetFromNominal = 5.5),
            validBoundary.copy(medianAbsoluteDeviation = -0.1),
            validBoundary.copy(medianAbsoluteDeviation = 2.1),
            validBoundary.copy(min = 123, max = 132, medianAbsoluteDeviation = 0.0),
            validBoundary.copy(median = Double.NaN),
            validBoundary.copy(median = Double.POSITIVE_INFINITY),
            validBoundary.copy(offsetFromNominal = Double.NaN),
            validBoundary.copy(medianAbsoluteDeviation = Double.POSITIVE_INFINITY),
            validBoundary.copy(max = 256)
        )
        invalidEstimates.forEach { estimate ->
            assertTrue(!estimate.isTrustworthyStationaryCaptureAxis())
        }
    }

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

    @Test fun corruptedConfidenceCannotSuggestCenterCorrection() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(140, 127, 128, 127) }
        )!!
        val invalidConfidences = listOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            1.01,
            -0.01
        )

        invalidConfidences.forEach { confidence ->
            assertTrue(!valid.copy(confidence = confidence).centerCorrectionSuggested)
        }
    }

    @Test fun everyAxisMustPassStationaryQualityGateBeforeCorrectionIsSuggested() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(140, 127, 128, 127) }
        )!!
        val invalidAxes = listOf(
            valid.copy(leftX = valid.leftX.copy(median = Double.NaN)),
            valid.copy(leftY = valid.leftY.copy(offsetFromNominal = Double.POSITIVE_INFINITY)),
            valid.copy(rightX = valid.rightX.copy(medianAbsoluteDeviation = Double.NaN)),
            valid.copy(rightY = valid.rightY.copy(max = 256))
        )

        invalidAxes.forEach { advice ->
            assertTrue(!advice.centerCorrectionSuggested)
        }
        assertTrue(valid.centerCorrectionSuggested)
    }

    @Test fun allFourAxisOffsetsEqualTheirMedianMinusNominalCenter() {
        val data = List(120) { DualSenseStickSample(131, 129, 130, 127) }
        val result = StickCalibrationAdvisor.analyze(data)
        assertNotNull(result)
        val advice = result!!
        assertEquals(131.0, advice.leftX.median, 0.001)
        assertEquals(3.5, advice.leftX.offsetFromNominal, 0.001)
        assertEquals(129.0, advice.leftY.median, 0.001)
        assertEquals(1.5, advice.leftY.offsetFromNominal, 0.001)
        assertEquals(130.0, advice.rightX.median, 0.001)
        assertEquals(2.5, advice.rightX.offsetFromNominal, 0.001)
        assertEquals(127.0, advice.rightY.median, 0.001)
        assertEquals(-0.5, advice.rightY.offsetFromNominal, 0.001)
        listOf(advice.leftX, advice.leftY, advice.rightX, advice.rightY).forEach {
            assertEquals(it.median - StickCalibrationAdvice.NOMINAL_CENTER, it.offsetFromNominal, 0.001)
        }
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
