package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Test

class StickTransientDriftRepeatabilityAnalyzerTest {
    private fun capture(id: Long, affectedAxis: String? = null, insufficientAxis: String? = null): TransientDriftCapture {
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
            AxisTransientDrift(
                stableWindowCount = if (axis == insufficientAxis) 0 else 6,
                outlierWindowCount = if (axis == affectedAxis) 1 else 0,
                baselineMedian = 128.0,
                windowMad = 0.0,
                maximumDeviation = if (axis == affectedAxis) 7.0 else 0.0,
                timingExcludedWindowCount = 0,
                status = when {
                    axis == insufficientAxis -> TransientDriftStatus.INSUFFICIENT_DATA
                    axis == affectedAxis -> TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET
                    else -> TransientDriftStatus.NO_TRANSIENT_OFFSET
                }
            )
        }
        return TransientDriftCapture(
            id,
            StickTransientDriftAdvice(600, 10.0, 0, axes, "test")
        )
    }

    @Test fun sameAxisAcrossIndependentCapturesIsMarkedRepeated() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            listOf(capture(1000, "LX"), capture(2000), capture(3000, "LX"))
        )
        assertEquals(TransientDriftRepeatabilityStatus.REPEATED_OFFSET, result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").affectedCaptureCount)
        assertEquals(TransientDriftRepeatabilityStatus.NO_REPEATED_OFFSET, result.axes.getValue("LY").status)
    }

    @Test fun singleAffectedCaptureIsNotCalledRepeated() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            listOf(capture(1000, "RX"), capture(2000), capture(3000))
        )
        assertEquals(TransientDriftRepeatabilityStatus.ISOLATED_OFFSET, result.axes.getValue("RX").status)
    }

    @Test fun requiresThreeDistinctCompletedCaptures() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            listOf(capture(1000, "RY"), capture(1000, "RY"), capture(2000, "RY"))
        )
        assertEquals(2, result.captureCount)
        assertEquals(TransientDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("RY").status)
    }

    @Test fun requiresThreeValidCapturesForEachAxis() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            listOf(capture(1000, "LX"), capture(2000, insufficientAxis = "LX"), capture(3000, "LX"))
        )
        assertEquals(3, result.captureCount)
        assertEquals(2, result.axes.getValue("LX").validCaptureCount)
        assertEquals(TransientDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES, result.axes.getValue("LX").status)
    }

    @Test fun ignoresInsufficientAxisCapturesWhenCountingValidEvidence() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            listOf(capture(1000, "LX"), capture(2000), capture(3000, "LX"), capture(4000, insufficientAxis = "LX"))
        )
        assertEquals(TransientDriftRepeatabilityStatus.REPEATED_OFFSET, result.axes.getValue("LX").status)
        assertEquals(3, result.axes.getValue("LX").validCaptureCount)
    }

    @Test fun keepsOnlyFiveMostRecentIndependentCaptures() {
        val result = StickTransientDriftRepeatabilityAnalyzer.analyze(
            (1L..7L).map { capture(it * 1000L, if (it <= 2L) "LX" else null) }
        )
        assertEquals(5, result.captureCount)
        assertEquals(TransientDriftRepeatabilityStatus.NO_REPEATED_OFFSET, result.axes.getValue("LX").status)
    }
}
