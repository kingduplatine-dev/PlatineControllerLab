package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationOptimizationAdvisorTest {
    private fun axis() = StickSweepAxisRange(0, 255, 127.5, 127.5, 0.0, true, true)
    private fun sweep(left: StickSweepStatus = StickSweepStatus.BALANCED_SWEEP, right: StickSweepStatus = StickSweepStatus.BALANCED_SWEEP) =
        StickSweepRangeAdvice(left, 120, axis(), axis(), axis(), axis(), left, right, "test")
    private fun coverage(status: StickAngularCoverageStatus) = StickAngularCoverage(status, 120, 100, if (status == StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE) 16 else 8, 16, 0.5, List(16) { if (it < 8) 3 else 0 }, (8..15).toList())

    @Test fun incompleteSweepMeansRecaptureNotHardwareFailure() {
        val f = StickCalibrationOptimizationAdvisor.analyze(sweep(StickSweepStatus.INCOMPLETE_SWEEP), null, null).findings.single()
        assertEquals("INCOMPLETE_RANGE_CAPTURE", f.code)
        assertTrue(f.recommendation.contains("لا يثبت وجود عطل"))
    }
    @Test fun leftAndRightAngularFindingsAreIndependent() {
        val a = StickCalibrationOptimizationAdvisor.analyze(null, DualStickAngularCoverageAdvice(coverage(StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE), coverage(StickAngularCoverageStatus.ANGULAR_GAPS)), null)
        assertEquals(listOf("RX", "RY"), a.findings.single().axes)
    }
    @Test fun balancedCaptureHasNoFalseFindings() {
        assertTrue(StickCalibrationOptimizationAdvisor.analyze(sweep(), null, null).findings.isEmpty())
    }
    @Test fun timingIsLabeledHostSideOnly() {
        val q = AxisTransitionQuality(1.0, 2.0, 0.0, 0, 0.0, 119)
        val motion = StickMotionQualityAdvice(StickTransitionStatus.REGULAR_TRANSITIONS, 120, q, q, q, q, StickSampleTimingQuality(119, 4.0, 6.0, 0.5), "ok")
        val f = StickCalibrationOptimizationAdvisor.analyze(null, null, motion).findings.single()
        assertEquals("USB_REPORT_TIMING_CONTEXT", f.code)
        assertTrue(f.recommendation.contains("لا تقيس زمن استجابة اليد"))
    }
    @Test fun advisorNeverExposesCompositeScore() {
        assertTrue(StickCalibrationOptimizationAdvisor.analyze(sweep(), null, null).readOnly)
    }
}
