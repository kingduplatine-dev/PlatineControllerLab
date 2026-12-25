package com.platinelab.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StickMotionProfileComparisonAnalyzerTest {
    private fun profile(
        sampleCount: Int = 600,
        lx: StickMotionProfileAxis = StickMotionProfileAxis(100.0, 98.0, 2.0, 198),
        leftCoverage: Double = 100.0,
        rightCoverage: Double = 100.0,
        median: Double = 4.0,
        p95: Double = 5.0,
        mad: Double = 0.2
    ) = StickMotionProfileSnapshot(
        sampleCount,
        mapOf("LX" to lx, "LY" to lx, "RX" to lx, "RY" to lx),
        leftCoverage, rightCoverage, median, p95, mad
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
            mad = 0.4
        )

        val result = StickMotionProfileComparisonAnalyzer.compare(before, after)

        assertNotNull(result)
        assertEquals(5.0, result.axes.getValue("LX").negativeReachDelta)
        assertEquals(-2.0, result.axes.getValue("LX").positiveReachDelta)
        assertEquals(6.0, result.axes.getValue("LX").imbalancePercentDelta)
        assertEquals(3, result.axes.getValue("LX").spanDelta)
        assertEquals(-6.25, result.leftCoveragePercentDelta)
        assertEquals(0.5, result.medianReportIntervalMsDelta)
        assertEquals(1.0, result.p95ReportIntervalMsDelta)
        assertEquals(0.2, result.reportIntervalMadMsDelta)
    }

    @Test
    fun rejectsMissingOrTooSmallProfiles() {
        assertNull(StickMotionProfileComparisonAnalyzer.compare(null, profile()))
        assertNull(StickMotionProfileComparisonAnalyzer.compare(profile(sampleCount = 59), profile()))
    }
}
