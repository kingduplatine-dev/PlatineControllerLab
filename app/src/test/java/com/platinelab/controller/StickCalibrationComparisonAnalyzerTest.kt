package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationComparisonAnalyzerTest {
    private fun axisComparison(
        offsetImprovement: Double = 0.0,
        noiseImprovement: Double = 0.0,
        beforeRange: Int = 4,
        afterRange: Int = 4
    ) = CalibrationAxisComparison(
        beforeAbsoluteOffset = 3.0,
        afterAbsoluteOffset = 3.0 - offsetImprovement,
        offsetImprovement = offsetImprovement,
        beforeNoiseMad = 2.0,
        afterNoiseMad = 2.0 - noiseImprovement,
        noiseImprovement = noiseImprovement,
        beforeRange = beforeRange,
        afterRange = afterRange
    )

    @Test fun perAxisStatusUsesStrictOffsetAndNoiseThresholds() {
        assertEquals(CalibrationAxisComparisonStatus.UNCHANGED, axisComparison(offsetImprovement = 0.5).status)
        assertEquals(CalibrationAxisComparisonStatus.IMPROVED, axisComparison(offsetImprovement = 0.51).status)
        assertEquals(CalibrationAxisComparisonStatus.UNCHANGED, axisComparison(noiseImprovement = -0.25).status)
        assertEquals(CalibrationAxisComparisonStatus.REGRESSED, axisComparison(noiseImprovement = -0.26).status)
    }

    @Test fun rangeChangeAloneIsDescriptiveAndDoesNotDetermineImprovement() {
        assertEquals(CalibrationAxisComparisonStatus.UNCHANGED, axisComparison(beforeRange = 5, afterRange = 4).status)
        assertEquals(CalibrationAxisComparisonStatus.UNCHANGED, axisComparison(beforeRange = 4, afterRange = 5).status)
        assertTrue(axisComparison(beforeRange = 4, afterRange = 5).recommendation.contains("المدى اتسع"))
        assertTrue(axisComparison(beforeRange = 5, afterRange = 4).recommendation.contains("المدى تقلص"))
        assertEquals(
            CalibrationAxisComparisonStatus.MIXED,
            axisComparison(offsetImprovement = 0.6, noiseImprovement = -0.3).status
        )
    }

    @Test fun perAxisRecommendationMatchesImprovedRegressedMixedAndUnchangedEvidence() {
        assertTrue(axisComparison(offsetImprovement = 0.8).recommendation.contains("تحسن هذا المحور"))
        assertTrue(axisComparison(offsetImprovement = -0.8).recommendation.contains("تراجع هذا المحور"))
        assertTrue(axisComparison(offsetImprovement = 0.8, noiseImprovement = -0.4).recommendation.contains("أحد المقاييس"))
        assertTrue(axisComparison().recommendation.contains("لم يتغير هذا المحور"))
    }
    private fun capture(x: Int, y: Int = 127, count: Int = 120) =
        StickCalibrationAdvisor.analyze(List(count) { DualSenseStickSample(x, y, 128, 127) })

    @Test fun detectsImprovedCenterOffset() {
        val result = StickCalibrationComparisonAnalyzer.analyze(capture(136), capture(129))
        assertEquals(CalibrationComparisonStatus.IMPROVED, result.status)
        assertTrue(result.improvedAxes > 0)
        assertTrue(result.explanation.contains("عدد عينات خط الأساس=120"))
        assertTrue(result.explanation.contains("عدد عينات ما بعد المعايرة=120"))
        assertTrue(result.explanation.contains("الثقة="))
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
        assertTrue(result.explanation.contains("محاور تحسنت="))
        assertTrue(result.explanation.contains("تراجعت="))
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
        assertEquals(3, result.unchangedAxes)
    }

    @Test fun excludesOnlyUnstableAxisAndComparesOtherValidAxes() {
        val movingOneAxis = List(120) { i ->
            DualSenseStickSample(136, if (i == 0) 80 else 127, 128, 127)
        }
        val before = StickCalibrationAdvisor.analyze(movingOneAxis)
        val after = StickCalibrationAdvisor.analyze(movingOneAxis)
        val result = StickCalibrationComparisonAnalyzer.analyze(before, after)
        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(setOf("LX", "RX", "RY"), result.axes.keys)
        assertEquals(listOf("LY"), result.excludedAxes)
        assertTrue(result.explanation.contains("LY"))
    }

    @Test fun rejectsComparisonWhenEveryAxisIsUnstable() {
        val movingAllAxes = List(120) { i ->
            DualSenseStickSample(if (i == 0) 80 else 128, if (i == 0) 80 else 127,
                if (i == 0) 80 else 128, if (i == 0) 80 else 127)
        }
        val bad = StickCalibrationAdvisor.analyze(movingAllAxes)
        val result = StickCalibrationComparisonAnalyzer.analyze(bad, bad)
        assertEquals(CalibrationComparisonStatus.INCOMPARABLE, result.status)
        assertTrue(result.axes.isEmpty())
        assertEquals(4, result.excludedAxes.size)
    }

    @Test fun excludesNonFiniteAxisEstimatesWithoutDiscardingOtherAxes() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(128, 127, 128, 127) }
        )!!
        val invalid = valid.copy(
            leftX = valid.leftX.copy(median = Double.NaN),
            rightX = valid.rightX.copy(offsetFromNominal = Double.POSITIVE_INFINITY)
        )

        val result = StickCalibrationComparisonAnalyzer.analyze(invalid, valid)

        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(setOf("LY", "RY"), result.axes.keys)
        assertEquals(listOf("LX", "RX"), result.excludedAxes)
    }

    @Test fun excludesInvalidAfterCaptureAxesAndKeepsOtherAxesComparable() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(128, 127, 128, 127) }
        )!!
        val invalidAfter = valid.copy(
            leftY = valid.leftY.copy(medianAbsoluteDeviation = Double.NaN),
            rightY = valid.rightY.copy(max = 256)
        )

        val result = StickCalibrationComparisonAnalyzer.analyze(valid, invalidAfter)

        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(setOf("LX", "RX"), result.axes.keys)
        assertEquals(listOf("LY", "RY"), result.excludedAxes)
        assertTrue(result.explanation.contains("LY, RY"))
    }

    @Test fun excludesAxesWithImpossibleRawValuesOrContradictoryOffsets() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(128, 127, 128, 127) }
        )!!
        val invalid = valid.copy(
            leftX = valid.leftX.copy(median = 260.0, min = 260, max = 260, offsetFromNominal = 132.5),
            rightX = valid.rightX.copy(offsetFromNominal = 2.0)
        )

        val result = StickCalibrationComparisonAnalyzer.analyze(invalid, valid)

        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(setOf("LY", "RY"), result.axes.keys)
        assertEquals(listOf("LX", "RX"), result.excludedAxes)
    }

    @Test fun rejectsComparisonWhenConfidenceMetadataIsInvalid() {
        val valid = StickCalibrationAdvisor.analyze(
            List(120) { DualSenseStickSample(128, 127, 128, 127) }
        )!!
        val invalidConfidence = valid.copy(confidence = Double.NaN)
        val excessiveConfidence = valid.copy(confidence = 1.01)
        val inconsistentConfidence = valid.copy(confidence = 0.75)

        assertEquals(
            CalibrationComparisonStatus.INCOMPARABLE,
            StickCalibrationComparisonAnalyzer.analyze(invalidConfidence, valid).status
        )
        assertEquals(
            CalibrationComparisonStatus.INCOMPARABLE,
            StickCalibrationComparisonAnalyzer.analyze(valid, excessiveConfidence).status
        )
        assertEquals(
            CalibrationComparisonStatus.INCOMPARABLE,
            StickCalibrationComparisonAnalyzer.analyze(inconsistentConfidence, valid).status
        )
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
        // Only the noisy LX axis is excluded; the other three stable axes remain comparable.
        val result = StickCalibrationComparisonAnalyzer.analyze(before, after)
        assertEquals(CalibrationComparisonStatus.UNCHANGED, result.status)
        assertEquals(listOf("LX"), result.excludedAxes)
        assertEquals(setOf("LY", "RX", "RY"), result.axes.keys)
    }
}
