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
                AxisCalibrationEstimate(127.5 + lx, lx, 0.0, 127, 128),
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
    @Test fun repeatedSameDirectionOffsetIsDetectedPerAxis() {
        val result = StickCenterOffsetRepeatabilityAnalyzer.analyze(
            listOf(capture(1, 3.0), capture(2, 4.0), capture(3, 0.0))
        )
        assertEquals(CenterOffsetRepeatabilityStatus.REPEATED_OFFSET, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").affectedCaptureCount)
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
