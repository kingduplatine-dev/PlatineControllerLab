package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StickMotionProfileComparisonAnalyzerTest {
    private fun profile(
        sampleCount: Int = 600,
        lx: StickMotionProfileAxis = StickMotionProfileAxis(100.0, 98.0, 2.0, 198),
        leftCoverage: Double = 100.0,
        rightCoverage: Double = 100.0,
        median: Double = 4.0,
        p95: Double = 5.0,
        mad: Double = 0.2,
        capturedAt: Long = 1_000L
    ) = StickMotionProfileSnapshot(
        sampleCount,
        mapOf("LX" to lx, "LY" to lx, "RX" to lx, "RY" to lx),
        leftCoverage, rightCoverage, median, p95, mad, capturedAt
    )

    @Test
    fun reportsIndependentMetricDeltasWithoutCompositeScore() {
        val before = profile()
        val after = profile(
            lx = StickMotionProfileAxis(105.0, 96.0, 8.0, 201),
            leftCoverage = 93.75,
            rightCoverage = 100.0,
            median = 4.5,
            p95 = 6.0,
            mad = 0.4,
            capturedAt = 2_000L
        )

        val result = StickMotionProfileComparisonAnalyzer.compare(before, after)
            ?: throw AssertionError("Comparable profiles should produce metric deltas")

        assertEquals(5.0, result.axes.getValue("LX").negativeReachDelta, 0.0001)
        assertEquals(-2.0, result.axes.getValue("LX").positiveReachDelta, 0.0001)
        assertEquals(6.0, result.axes.getValue("LX").imbalancePercentDelta, 0.0001)
        assertEquals(3, result.axes.getValue("LX").spanDelta)
        assertEquals(-6.25, result.leftCoveragePercentDelta, 0.0001)
        assertEquals(0.5, result.medianReportIntervalMsDelta, 0.0001)
        assertEquals(1.0, result.p95ReportIntervalMsDelta, 0.0001)
        assertEquals(0.2, result.reportIntervalMadMsDelta, 0.0001)
    }

    @Test
    fun rejectsNonFiniteOrOutOfRangeMetrics() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.compare(
                profile(median = Double.NaN),
                profile(capturedAt = 2_000L)
            )
        )
        assertNull(
            StickMotionProfileComparisonAnalyzer.compare(
                profile(leftCoverage = 101.0),
                profile(capturedAt = 2_000L)
            )
        )
    }

    @Test
    fun rejectsComparingTheSameCaptureTwice() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.compare(
                profile(capturedAt = 1_000L),
                profile(capturedAt = 1_000L)
            )
        )
    }

    @Test
    fun rejectsMissingOrTooSmallProfiles() {
        assertNull(StickMotionProfileComparisonAnalyzer.compare(null, profile()))
        assertNull(StickMotionProfileComparisonAnalyzer.compare(profile(sampleCount = 59), profile(capturedAt = 2_000L)))
    }

    private fun validRange(status: StickSweepStatus = StickSweepStatus.BALANCED_SWEEP) =
        StickSweepRangeAdvice(
            status = status,
            sampleCount = 600,
            leftX = StickSweepAxisRange(20, 235, 107.5, 107.5, 0.0, false, false),
            leftY = StickSweepAxisRange(20, 235, 107.5, 107.5, 0.0, false, false),
            rightX = StickSweepAxisRange(20, 235, 107.5, 107.5, 0.0, false, false),
            rightY = StickSweepAxisRange(20, 235, 107.5, 107.5, 0.0, false, false),
            leftStatus = status,
            rightStatus = status,
            explanation = "test"
        )

    private fun validAngular(status: StickAngularCoverageStatus = StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE) =
        StickAngularCoverage(
            status = status,
            sampleCount = 600,
            movingSampleCount = 600,
            coveredSectorCount = if (status == StickAngularCoverageStatus.ANGULAR_GAPS) 12 else 16,
            sectorCount = 16,
            coverageRatio = if (status == StickAngularCoverageStatus.ANGULAR_GAPS) 0.75 else 1.0,
            sectorSamples = List(16) { 10 },
            missingSectorIndices = if (status == StickAngularCoverageStatus.ANGULAR_GAPS) listOf(1, 3, 5, 7) else emptyList()
        )

    private fun validMotion(status: StickTransitionStatus = StickTransitionStatus.REGULAR_TRANSITIONS) = StickMotionQualityAdvice(
        status = status,
        sampleCount = 600,
        leftX = AxisTransitionQuality(1.0, 3.0, 0.5, 0, 0.0, 599),
        leftY = AxisTransitionQuality(1.0, 3.0, 0.5, 0, 0.0, 599),
        rightX = AxisTransitionQuality(1.0, 3.0, 0.5, 0, 0.0, 599),
        rightY = AxisTransitionQuality(1.0, 3.0, 0.5, 0, 0.0, 599),
        sampleTiming = StickSampleTimingQuality(599, 4.0, 5.0, 0.2),
        explanation = "test"
    )

    @Test
    fun createsSnapshotOnlyFromCompleteQualityGatedCapture() {
        val snapshot = StickMotionProfileComparisonAnalyzer.createSnapshot(
            validRange(),
            DualStickAngularCoverageAdvice(validAngular(), validAngular()),
            validMotion(),
            captureStartedAtEpochMs = 1_000L
        ) ?: throw AssertionError("A complete, quality-gated capture should produce a snapshot")
        assertEquals(600, snapshot.sampleCount)
        assertEquals(100.0, snapshot.leftCoveragePercent, 0.0001)
    }

    @Test
    fun rejectsMotionProfilesWithIrregularOrMissingMovement() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.createSnapshot(
                validRange(),
                DualStickAngularCoverageAdvice(validAngular(), validAngular()),
                validMotion(StickTransitionStatus.IRREGULAR_TRANSITIONS),
                captureStartedAtEpochMs = 1_000L
            )
        )
        assertNull(
            StickMotionProfileComparisonAnalyzer.createSnapshot(
                validRange(),
                DualStickAngularCoverageAdvice(validAngular(), validAngular()),
                validMotion(StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT),
                captureStartedAtEpochMs = 1_000L
            )
        )
    }

    @Test
    fun rejectsSnapshotWithoutCaptureTimestampOrImpossibleAxisMetrics() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.createSnapshot(
                validRange(),
                DualStickAngularCoverageAdvice(validAngular(), validAngular()),
                validMotion()
            )
        )
        val impossible = profile(
            lx = StickMotionProfileAxis(140.0, 98.0, 2.0, 198),
            capturedAt = 2_000L
        )
        assertNull(StickMotionProfileComparisonAnalyzer.compare(profile(), impossible))
    }

    @Test
    fun rejectsCapturesWithMateriallyDifferentSampleCounts() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.compare(
                profile(sampleCount = 600),
                profile(sampleCount = 479, capturedAt = 2_000L)
            )
        )
    }

    @Test
    fun rejectsIncompleteDirectionalOrAngularCapture() {
        assertNull(
            StickMotionProfileComparisonAnalyzer.createSnapshot(
                validRange(StickSweepStatus.INCOMPLETE_SWEEP),
                DualStickAngularCoverageAdvice(validAngular(), validAngular()),
                validMotion()
            )
        )
        assertNull(
            StickMotionProfileComparisonAnalyzer.createSnapshot(
                validRange(),
                DualStickAngularCoverageAdvice(
                    validAngular(StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE),
                    validAngular()
                ),
                validMotion()
            )
        )
    }

    @Test fun comparesPerAxisTransitionShapeMetrics() {
        val before = profile(lx = StickMotionProfileAxis(100.0, 98.0, 2.0, 198, 2.0, 4.0, 1.0, 0.02), capturedAt = 1000L)
        val after = before.copy(captureStartedAtEpochMs = 2000L, axes = before.axes.mapValues { (_, axis) -> axis.copy(medianStep = axis.medianStep + 1.5, p95Step = axis.p95Step + 2.0, stepMad = axis.stepMad + 0.5, spikeRatio = (axis.spikeRatio + 0.01).coerceAtMost(1.0)) })
        val delta = StickMotionProfileComparisonAnalyzer.compare(before, after)!!.axes.getValue("LX")
        assertEquals(1.5, delta.medianStepDelta, 0.0001)
        assertEquals(2.0, delta.p95StepDelta, 0.0001)
        assertEquals(0.5, delta.stepMadDelta, 0.0001)
        assertEquals(0.01, delta.spikeRatioDelta, 0.0001)
    }
}
