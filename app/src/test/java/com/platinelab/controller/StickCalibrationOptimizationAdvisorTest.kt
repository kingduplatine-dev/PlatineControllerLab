package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickCalibrationOptimizationAdvisorTest {
    private fun axis() = StickSweepAxisRange(0, 255, 127.5, 127.5, 0.0, true, true)
    private fun sweep(left: StickSweepStatus = StickSweepStatus.BALANCED_SWEEP, right: StickSweepStatus = StickSweepStatus.BALANCED_SWEEP) =
        StickSweepRangeAdvice(left, 120, axis(), axis(), axis(), axis(), left, right, "test")
    private fun coverage(status: StickAngularCoverageStatus) = StickAngularCoverage(status, 120, 100, if (status == StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE) 16 else 8, 16, 0.5, List(16) { if (it < 8) 3 else 0 }, (8..15).toList())


    @Test fun singleStableCenterOffsetRemainsReviewUntilIndependentCapturesConfirmIt() {
        val axis = AxisCalibrationEstimate(134.0, 6.5, 0.0, 134, 134)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val center = StickCalibrationAdvice(
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET, 120,
            axis, centered, centered, centered, 1.0, "stable single capture"
        )
        assertTrue(center.centerCorrectionSuggested)
        val finding = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = center
        ).findings.single()
        assertEquals("CENTER_OFFSET", finding.code)
        assertEquals(StickOptimizationPriority.REVIEW, finding.priority)
        assertTrue(finding.evidence.contains("اختبار واحد"))
        assertTrue(finding.evidence.contains("LX: الوسيط=134.0"))
        assertTrue(finding.evidence.contains("الانحراف=6.5"))
        assertTrue(finding.evidence.contains("MAD=0.0"))
        assertTrue(finding.evidence.contains("المدى=0"))
        assertTrue(finding.recommendation.contains("جلسات مستقلة"))
    }

    @Test fun noisyOrMovingAxisDoesNotDiscardTrustworthyCenterEvidenceOnOtherAxes() {
        val stableOffset = AxisCalibrationEstimate(134.0, 6.5, 0.0, 134, 134)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val moving = AxisCalibrationEstimate(128.0, 0.5, 0.0, 100, 156)
        val noisy = AxisCalibrationEstimate(128.0, 0.5, 3.0, 124, 132)
        val center = StickCalibrationAdvice(
            StickAdviceStatus.MOVEMENT_DETECTED, 120,
            stableOffset, moving, centered, noisy, 0.0, "one or more axes unstable"
        )
        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = center
        ).findings
        val offset = findings.single { it.code == "CENTER_OFFSET" }
        val invalid = findings.single { it.code == "CENTER_CAPTURE_NOT_TRUSTWORTHY" }
        assertEquals(listOf("LX"), offset.axes)
        assertEquals(listOf("LY", "RY"), invalid.axes)
        assertEquals(StickOptimizationPriority.REVIEW, offset.priority)
    }

    @Test fun nonFiniteCenterEstimatesAreNeverTrustedForOffsetFindings() {
        val invalidMedian = AxisCalibrationEstimate(Double.NaN, 6.5, 0.0, 134, 134)
        val invalidOffset = AxisCalibrationEstimate(134.0, Double.POSITIVE_INFINITY, 0.0, 134, 134)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val center = StickCalibrationAdvice(
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET, 120,
            invalidMedian, invalidOffset, centered, centered, 1.0, "invalid numeric estimate"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = center
        ).findings

        assertTrue(findings.none { it.code == "CENTER_OFFSET" })
        assertEquals(
            listOf("LX", "LY"),
            findings.single { it.code == "CENTER_CAPTURE_NOT_TRUSTWORTHY" }.axes
        )
    }

    @Test fun impossibleRawCenterAndInconsistentOffsetAreNotTrusted() {
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val outsideRawRange = AxisCalibrationEstimate(260.0, 132.5, 0.0, 260, 260)
        val inconsistentOffset = AxisCalibrationEstimate(134.0, 2.0, 0.0, 134, 134)
        val center = StickCalibrationAdvice(
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET, 120,
            outsideRawRange, inconsistentOffset, centered, centered, 1.0, "contradictory data"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = center
        ).findings

        assertTrue(findings.none { it.code == "CENTER_OFFSET" })
        assertEquals(
            listOf("LX", "LY"),
            findings.single { it.code == "CENTER_CAPTURE_NOT_TRUSTWORTHY" }.axes
        )
    }

    @Test fun unstableAxesAreNotIncludedInCenterOffsetEvidence() {
        val movingOffset = AxisCalibrationEstimate(140.0, 12.5, 0.0, 100, 180)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val center = StickCalibrationAdvice(
            StickAdviceStatus.MOVEMENT_DETECTED, 120,
            movingOffset, centered, centered, centered, 0.0, "movement"
        )
        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = center
        ).findings
        assertTrue(findings.none { it.code == "CENTER_OFFSET" })
        assertEquals(listOf("LX"), findings.single().axes)
    }

    @Test fun repeatedStationaryCenterOffsetIsReviewOnly() {
        val repeatability = StickCenterOffsetRepeatabilityAnalyzer.analyze(listOf(
            CenterOffsetCapture(1, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(134, 127, 128, 127) })!!),
            CenterOffsetCapture(2, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(135, 127, 128, 127) })!!),
            CenterOffsetCapture(3, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(128, 127, 128, 127) })!!)
        ))
        val advice = StickCalibrationOptimizationAdvisor.analyze(null, null, null, centerRepeatability = repeatability)
        val finding = advice.findings.single()
        assertEquals("REPEATED_STATIONARY_CENTER_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertEquals(StickOptimizationPriority.REVIEW, finding.priority)
        assertTrue(finding.evidence.contains("وسيط مقدار الانحراف المطلق=7.0"))
        assertTrue(finding.evidence.contains("تشتت المقدار (أقصى-أدنى)=1.0"))
        assertTrue(finding.evidence.contains("وسيط مقدار الانحراف المطلق=7.0 وحدة محور"))
        assertTrue(finding.evidence.contains("تشتت المقدار (أقصى-أدنى)=1.0 وحدة محور"))
        assertTrue(finding.recommendation.contains("لا تُعدّل القيم تلقائيًا"))
        assertTrue(advice.readOnly)
    }
    @Test fun repeatedOffsetBecomesReviewCandidateOnlyWhenLatestStableCaptureConfirmsSameAxisAndDirection() {
        val repeatability = StickCenterOffsetRepeatabilityAnalyzer.analyze(listOf(
            CenterOffsetCapture(1, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(134, 127, 128, 127) })!!),
            CenterOffsetCapture(2, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(135, 127, 128, 127) })!!),
            CenterOffsetCapture(3, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(128, 127, 128, 127) })!!)
        ))
        val latest = AxisCalibrationEstimate(134.0, 6.5, 0.0, 134, 134)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val current = StickCalibrationAdvice(
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET, 120,
            latest, centered, centered, centered, 1.0, "latest stable capture"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = current, centerRepeatability = repeatability
        ).findings
        val candidate = findings.single { it.code == "CENTER_CALIBRATION_REVIEW_CANDIDATE" }

        assertEquals(listOf("LX"), candidate.axes)
        assertEquals(StickOptimizationPriority.REVIEW, candidate.priority)
        assertTrue(candidate.evidence.contains("الاختبار الثابت الأخير يؤكد الاتجاه نفسه"))
        assertTrue(candidate.recommendation.contains("لا تنفذ تصحيحًا تلقائيًا"))
        assertTrue(findings.none { it.priority == StickOptimizationPriority.ACTION })
    }

    @Test fun oppositeLatestDirectionDoesNotQualifyForCenterCalibrationReviewCandidate() {
        val repeatability = StickCenterOffsetRepeatabilityAnalyzer.analyze(listOf(
            CenterOffsetCapture(1, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(134, 127, 128, 127) })!!),
            CenterOffsetCapture(2, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(135, 127, 128, 127) })!!),
            CenterOffsetCapture(3, StickCalibrationAdvisor.analyze(List(120) { DualSenseStickSample(128, 127, 128, 127) })!!)
        ))
        val opposite = AxisCalibrationEstimate(121.0, -6.5, 0.0, 121, 121)
        val centered = AxisCalibrationEstimate(127.0, -0.5, 0.0, 127, 127)
        val current = StickCalibrationAdvice(
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET, 120,
            opposite, centered, centered, centered, 1.0, "opposite direction"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, center = current, centerRepeatability = repeatability
        ).findings

        assertTrue(findings.none { it.code == "CENTER_CALIBRATION_REVIEW_CANDIDATE" })
        assertTrue(findings.any { it.code == "REPEATED_STATIONARY_CENTER_OFFSET" })
    }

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
    private fun returnCycle(delta: Double): StickReturnResult {
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { name ->
            StickReturnAxisResult(127.0, if (name == "LX") 127.0 + delta else 127.0, if (name == "LX") delta else 0.0)
        }
        val status = if (kotlin.math.abs(delta) >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD) {
            StickReturnStatus.RETURN_OFFSET_DETECTED
        } else {
            StickReturnStatus.CONSISTENT_RETURN
        }
        return StickReturnResult(status, 90, 90, axes, "offset")
    }

    @Test fun repeatedSameAxisReturnOffsetBecomesActionableFinding() {
        val repeatability = StickReturnRepeatabilityAnalyzer.analyze(listOf(returnCycle(3.0), returnCycle(3.5), returnCycle(0.0)))
        val advice = StickCalibrationOptimizationAdvisor.analyze(null, null, null, returnRepeatability = repeatability)
        val finding = advice.findings.single()
        assertEquals("REPEATED_RETURN_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertEquals(StickOptimizationPriority.ACTION, finding.priority)
        assertTrue(finding.evidence.contains("LX: موجب=2/3"))
        assertTrue(finding.evidence.contains("سالب=0/3"))
        assertTrue(finding.evidence.contains("أقصى فرق مطلق=3.5"))
    }

    @Test fun repeatedFindingHighlightsOnlyRepeatedAxesButRetainsOtherAffectedAxisEvidence() {
        fun multiAxisCycle(lx: Double, ly: Double): StickReturnResult {
            val axes = mapOf("LX" to lx, "LY" to ly, "RX" to 0.0, "RY" to 0.0)
                .mapValues { (_, delta) ->
                    StickReturnAxisResult(127.0, 127.0 + delta, delta)
                }
            val hasOffset = axes.values.any {
                kotlin.math.abs(it.delta) >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD
            }
            return StickReturnResult(
                if (hasOffset) StickReturnStatus.RETURN_OFFSET_DETECTED
                else StickReturnStatus.CONSISTENT_RETURN,
                90, 90, axes, "multi-axis"
            )
        }

        val repeatability = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(
                multiAxisCycle(3.0, 0.0),
                multiAxisCycle(3.5, -3.0),
                multiAxisCycle(0.0, 0.0)
            )
        )
        val finding = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, returnRepeatability = repeatability
        ).findings.single()

        assertEquals("REPEATED_RETURN_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertTrue(finding.evidence.contains("LX: موجب=2/3"))
        assertTrue(finding.evidence.contains("LY: موجب=0/3"))
        assertTrue(finding.evidence.contains("LY: موجب=0/3؛ سالب=1/3"))
    }

    @Test fun oppositeDirectionOffsetsDoNotBecomeRepeatedSameDirectionFinding() {
        val repeatability = StickReturnRepeatabilityAnalyzer.analyze(listOf(returnCycle(3.0), returnCycle(-3.0), returnCycle(0.0)))
        val advice = StickCalibrationOptimizationAdvisor.analyze(null, null, null, returnRepeatability = repeatability)
        val finding = advice.findings.single()
        assertEquals("INTERMITTENT_RETURN_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertTrue(finding.evidence.contains("موجب=1/3"))
        assertTrue(finding.evidence.contains("سالب=1/3"))
    }

    @Test fun beforeAfterProfileDeltasAreReportedIndependentlyWithoutACompositeVerdict() {
        val deltas = StickMotionProfileComparison(
            axes = mapOf(
                "LX" to StickMotionProfileAxisDelta(5.0, -2.0, -3.0, 3),
                "RY" to StickMotionProfileAxisDelta(-1.0, 4.0, 2.0, 3)
            ),
            leftCoveragePercentDelta = 6.25,
            rightCoveragePercentDelta = -6.25,
            medianReportIntervalMsDelta = 0.5,
            p95ReportIntervalMsDelta = 1.0,
            reportIntervalMadMsDelta = 0.2
        )
        val advice = StickCalibrationOptimizationAdvisor.analyze(null, null, null, profileComparison = deltas)
        val finding = advice.findings.single()
        assertEquals("BEFORE_AFTER_PROFILE_DELTAS", finding.code)
        assertEquals(listOf("LX", "RY"), finding.axes)
        assertTrue(finding.evidence.contains("LX: مدى سالب=5.0"))
        assertTrue(finding.evidence.contains("RY: مدى سالب=-1.0؛ مدى موجب=4.0"))
        assertTrue(finding.evidence.contains("وسيط خطوة الحركة"))
        assertTrue(finding.recommendation.contains("ليست حكمًا إجماليًا"))
        assertTrue(advice.readOnly)
    }

    @Test fun advisorNeverExposesCompositeScore() {
        assertTrue(StickCalibrationOptimizationAdvisor.analyze(sweep(), null, null).readOnly)
    }


    @Test fun transientCenterOffsetBecomesReviewFindingWithoutAutomaticCalibration() {
        val transient = StickTransientDriftAdvice(
            sampleCount = 600,
            medianReportIntervalMs = 10.0,
            invalidTimestampIntervalCount = 0,
            axes = mapOf(
                "LX" to AxisTransientDrift(6, 1, 128.0, 0.0, 7.0, 1, TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET),
                "LY" to AxisTransientDrift(6, 0, 128.0, 0.0, 0.0, 0, TransientDriftStatus.NO_TRANSIENT_OFFSET)
            ),
            explanation = "test"
        )
        val advice = StickCalibrationOptimizationAdvisor.analyze(null, null, null, transientDrift = transient)
        val finding = advice.findings.single()
        assertEquals("POSSIBLE_TRANSIENT_CENTER_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertEquals(StickOptimizationPriority.REVIEW, finding.priority)
        assertTrue(finding.recommendation.contains("لا تنفذ معايرة تلقائية"))
        assertTrue(advice.readOnly)
    }

    @Test fun recurringTransientOffsetIsAReviewFindingNotAnAutomaticWrite() {
        val repeatability = StickTransientDriftRepeatabilityAdvice(
            captureCount = 3,
            axes = mapOf(
                "LX" to AxisTransientDriftRepeatability(3, 3, 2, TransientDriftRepeatabilityStatus.REPEATED_OFFSET),
                "LY" to AxisTransientDriftRepeatability(3, 3, 0, TransientDriftRepeatabilityStatus.NO_REPEATED_OFFSET)
            ),
            explanation = "test"
        )
        val advice = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, transientDriftRepeatability = repeatability
        )
        val finding = advice.findings.single()
        assertEquals("REPEATED_TRANSIENT_CENTER_OFFSET", finding.code)
        assertEquals(listOf("LX"), finding.axes)
        assertEquals(StickOptimizationPriority.REVIEW, finding.priority)
        assertTrue(finding.recommendation.contains("لا يثبت وحده تلف المستشعر"))
        assertTrue(advice.readOnly)
    }

    @Test fun transientRepeatabilityReportsRepeatedAndIsolatedAxesTogether() {
        val repeatability = StickTransientDriftRepeatabilityAdvice(
            captureCount = 3,
            axes = mapOf(
                "LX" to AxisTransientDriftRepeatability(3, 3, 2, TransientDriftRepeatabilityStatus.REPEATED_OFFSET),
                "LY" to AxisTransientDriftRepeatability(3, 3, 1, TransientDriftRepeatabilityStatus.ISOLATED_OFFSET)
            ),
            explanation = "mixed per-axis evidence"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, transientDriftRepeatability = repeatability
        ).findings

        assertTrue(findings.any { it.code == "REPEATED_TRANSIENT_CENTER_OFFSET" && it.axes == listOf("LX") })
        assertTrue(findings.any { it.code == "ISOLATED_TRANSIENT_CENTER_OFFSET" && it.axes == listOf("LY") })
    }

    @Test fun sessionRepeatabilityReportsRepeatedIsolatedAndInconsistentAxesTogether() {
        val repeatability = StickSessionDriftRepeatabilityAdvice(
            captureCount = 3,
            axes = mapOf(
                "LX" to AxisSessionDriftRepeatability(3, 3, 2, SessionDriftRepeatabilityStatus.REPEATED_SHIFT),
                "LY" to AxisSessionDriftRepeatability(3, 3, 1, SessionDriftRepeatabilityStatus.ISOLATED_SHIFT),
                "RX" to AxisSessionDriftRepeatability(3, 3, 2, SessionDriftRepeatabilityStatus.DIRECTION_INCONSISTENT)
            ),
            explanation = "mixed per-axis session evidence"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, sessionDriftRepeatability = repeatability
        ).findings

        assertTrue(findings.any { it.code == "REPEATED_SESSION_CENTER_SHIFT" && it.axes == listOf("LX") })
        assertTrue(findings.any { it.code == "ISOLATED_SESSION_CENTER_SHIFT" && it.axes == listOf("LY") })
        assertTrue(findings.any { it.code == "DIRECTION_INCONSISTENT_SESSION_CENTER_SHIFT" && it.axes == listOf("RX") })
    }

    @Test fun centerRepeatabilityReportsRepeatedIsolatedAndOppositeDirectionAxesTogether() {
        val repeatability = StickCenterOffsetRepeatabilityAdvice(
            captureCount = 3,
            axes = mapOf(
                "LX" to AxisCenterOffsetRepeatability(3, 3, 2, 2, 0, 3.5, 1.0, CenterOffsetRepeatabilityStatus.REPEATED_OFFSET),
                "LY" to AxisCenterOffsetRepeatability(3, 3, 1, 1, 0, 2.5, 0.0, CenterOffsetRepeatabilityStatus.ISOLATED_OFFSET),
                "RX" to AxisCenterOffsetRepeatability(3, 3, 2, 1, 1, 3.0, 2.0, CenterOffsetRepeatabilityStatus.DIRECTION_INCONSISTENT),
                "RY" to AxisCenterOffsetRepeatability(3, 3, 0, 0, 0, null, null, CenterOffsetRepeatabilityStatus.NO_REPEATED_OFFSET)
            ),
            explanation = "mixed independent center evidence"
        )

        val findings = StickCalibrationOptimizationAdvisor.analyze(
            null, null, null, centerRepeatability = repeatability
        ).findings

        assertEquals(3, findings.size)
        assertTrue(findings.any {
            it.code == "REPEATED_STATIONARY_CENTER_OFFSET" && it.axes == listOf("LX")
        })
        assertTrue(findings.any {
            it.code == "ISOLATED_STATIONARY_CENTER_OFFSET" && it.axes == listOf("LY")
        })
        assertTrue(findings.any {
            it.code == "DIRECTION_INCONSISTENT_STATIONARY_CENTER_OFFSET" && it.axes == listOf("RX")
        })
        assertTrue(findings.none { "RY" in it.axes })
        assertTrue(findings.all { it.priority == StickOptimizationPriority.REVIEW || it.priority == StickOptimizationPriority.INFO })
    }
}
