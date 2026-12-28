package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCenterOffsetRepeatabilityAnalyzerTest {
    private fun capture(at: Long, lx: Double, status: StickAdviceStatus = StickAdviceStatus.POSSIBLE_CENTER_OFFSET) =
        CenterOffsetCapture(
            at,
            StickCalibrationAdvice(
                status, 120,
                AxisCalibrationEstimate(
                    median = 127.5 + lx,
                    offsetFromNominal = lx,
                    medianAbsoluteDeviation = 0.0,
                    min = kotlin.math.floor(127.5 + lx).toInt(),
                    max = kotlin.math.ceil(127.5 + lx).toInt()
                ),
                AxisCalibrationEstimate(127.5, 0.0, 0.0, 127, 128),
                AxisCalibrationEstimate(127.5, 0.0, 0.0, 127, 128),
                AxisCalibrationEstimate(127.5, 0.0, 0.0, 127, 128),
                1.0, "test"
            )
        )

    @Test fun requiresThreeValidIndependentCapturesPerAxis() {
        val unstableLeftX = capture(3, 3.0).copy(advice = capture(3, 3.0).advice.copy(
            leftX = AxisCalibrationEstimate(130.0, 2.5, 3.0, 110, 145),
            status = StickAdviceStatus.MOVEMENT_DETECTED
        ))
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 3.0), unstableLeftX)
        )
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").validCaptureCount)
        assertEquals(3, result.axes.getValue("LY").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.NO_REPEATED_OFFSET, result.axes.getValue("LY").status)
    }

    @Test fun lowGlobalConfidenceDoesNotDiscardStableAxisEvidence() {
        val noisyOtherAxis = capture(3, 3.0).copy(advice = capture(3, 3.0).advice.copy(
            rightY = AxisCalibrationEstimate(127.5, 0.0, 3.0, 110, 145),
            confidence = 0.2,
            status = StickAdviceStatus.EXCESSIVE_NOISE
        ))
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 3.0), noisyOtherAxis)
        )
        assertEquals(3, result.axes.getValue("LX").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.REPEATED_OFFSET, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("RY").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("RY").status)
    }
    @Test fun excludesCorruptedAxisEstimatesWithoutCountingThemAsValidCaptures() {
        val corrupted = capture(3, 3.0).copy(advice = capture(3, 3.0).advice.copy(
            leftX = AxisCalibrationEstimate(Double.NaN, 3.0, 0.0, 130, 131),
            rightX = AxisCalibrationEstimate(128.0, Double.POSITIVE_INFINITY, 0.0, 127, 128)
        ))
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 3.0), corrupted)
        )
        assertEquals(2, result.axes.getValue("LX").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("RX").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("RX").status)
        assertEquals(3, result.axes.getValue("LY").validCaptureCount)
    }

    @Test fun rejectsImpossibleAxisRangesInRepeatabilityEvidence() {
        val impossible = capture(3, 3.0).copy(advice = capture(3, 3.0).advice.copy(
            leftX = AxisCalibrationEstimate(130.5, 3.0, 0.0, 0, 255)
        ))
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 3.0), impossible)
        )
        assertEquals(2, result.axes.getValue("LX").validCaptureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("LX").status)
    }

    @Test fun repeatedSameDirectionOffsetIsDetectedPerAxis() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 4.0), capture(3, 0.0))
        )
        assertEquals(CenterOffsetRepeatabilityStatus.REPEATED_OFFSET, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").affectedCaptureCount)
        assertEquals(3.5, result.axes.getValue("LX").medianAbsoluteOffset!!, 0.001)
        assertEquals(1.0, result.axes.getValue("LX").absoluteOffsetRange!!, 0.001)
        assertEquals(null, result.axes.getValue("LY").medianAbsoluteOffset)
        assertEquals(null, result.axes.getValue("LY").absoluteOffsetRange)
        assertEquals(CenterOffsetRepeatabilityStatus.NO_REPEATED_OFFSET, result.axes.getValue("LY").status)
    }

    @Test fun opposingDirectionsAreNotReportedAsRepeatedOffset() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, -3.0), capture(3, 0.0))
        )
        assertEquals(CenterOffsetRepeatabilityStatus.DIRECTION_INCONSISTENT, result.axes.getValue("LX").status)
    }

    @Test fun oneOffOffsetIsIsolatedNotRepeated() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 0.0), capture(3, 0.0))
        )
        assertEquals(CenterOffsetRepeatabilityStatus.ISOLATED_OFFSET, result.axes.getValue("LX").status)
    }

    @Test fun duplicateTimestampsDoNotInflateCaptureCount() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(1, 4.0), capture(2, 0.0))
        )
        assertEquals(2, result.captureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("LX").status)
    }

    @Test fun onlyLastFiveDistinctCapturesAreUsed() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            (1L..7L).map { capture(it, if (it < 3) 3.0 else 0.0) }
        )
        assertEquals(5, result.captureCount)
        assertEquals(CenterOffsetRepeatabilityStatus.NO_REPEATED_OFFSET, result.axes.getValue("LX").status)
    }
}
