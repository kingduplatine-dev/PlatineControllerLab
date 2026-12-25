package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationComparisonAnalyzerTest {
    private fun capture(x: Int, y: Int = 127, count: Int = 120) =
        StickCalibrationAdvisor.analyze(List(count) { DualSenseStickSample(x, y, 128, 127) })

    @Test fun detectsImprovedCenterOffset() {
        val result = StickCalibrationComparisonAnalyzer.analyze(capture(136), capture(129))
        assertEquals(CalibrationComparisonStatus.IMPROVED, result.status)
        assertTrue(result.improvedAxes > 0)
        assertEquals(8.5, result.axes.getValue("LX").beforeAbsoluteOffset, 0.001)
        assertEquals(1.5, result.axes.getValue("LX").afterAbsoluteOffset, 0.001)
    }

    @Test fun detectsRegressedCenterOffset() {
        val result = StickCalibrationComparisonAnalyzer.analyze(capture(129), capture(136))
        assertEquals(CalibrationComparisonStatus.REGRESSED, result.status)
        assertTrue(result.regressedAxes > 0)
    }

    @Test fun reportsMixedWhenOneAxisImprovesAndAnotherRegresses() {
        val result = StickCalibrationComparisonAnalyzer.analyze(
            capture(136, 127), capture(129, 135)
        )
        assertEquals(CalibrationComparisonStatus.MIXED, result.status)
        assertTrue(result.improvedAxes > 0)
        assertTrue(result.regressedAxes > 0)
    }

    @Test fun reportsTradeoffWithinSameAxisAsMixedNotUnchanged() {
        val before = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(136, 127, 128, 127) }
        )
        val after = StickCalibrationAdvisor.analyze(
            List(120) { i ->
                DualSenseStickSample(if (i % 2 == 0) 128 else 130, 127, 128, 127)
            }
        )
        val result = StickCalibrationComparisonAnalyzer.analyze(before, after)
        assertEquals(CalibrationComparisonStatus.MIXED, result.status)
        assertEquals(1, result.mixedAxes)
        assertEquals(0, result.unchangedAxes)
    }

    @Test fun rejectsMovingCaptureInsteadOfComparingBadData() {
        val moving = List(120) { i ->
            DualSenseStickSample(if (i == 0) 80 else 128, 127, 128, 127)
        }
        val bad = StickCalibrationAdvisor.analyze(moving)
        val result = StickCalibrationComparisonAnalyzer.analyze(capture(128), bad)
        assertEquals(CalibrationComparisonStatus.INCOMPARABLE, result.status)
        assertTrue(result.axes.isEmpty())
    }

    @Test fun recognizesEquivalentCapturesAsUnchanged() {
        val result = StickCalibrationComparisonAnalyzer.analyze(capture(130), capture(130))
        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(4, result.unchangedAxes)
    }

    @Test fun reportsNoiseAndRangeChangesPerAxis() {
        val beforeSamples = List(120) { i ->
            val x = if (i % 2 == 0) 125 else 131
            DualSenseStickSample(x, 127, 128, 127)
        }
        val afterSamples = List(120) { DualSenseStickSample(128, 127, 128, 127) }
        val before = StickCalibrationAdvisor.analyze(beforeSamples)
        val after = StickCalibrationAdvisor.analyze(afterSamples)
        // The noisy capture is intentionally not eligible for comparison.
        val result = StickCalibrationComparisonAnalyzer.analyze(before, after)
        assertEquals(CalibrationComparisonStatus.INCOMPARABLE, result.status)
    }
}
