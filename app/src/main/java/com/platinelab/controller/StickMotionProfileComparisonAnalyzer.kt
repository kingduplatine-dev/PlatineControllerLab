package com.platinelab.controller

/**
 * A comparable, read-only snapshot of a completed guided stick sweep.
 * Metrics remain separate: no synthetic score hides trade-offs between reach,
 * angular coverage, and host-side USB report cadence.
 */
data class StickMotionProfileAxis(
    val negativeReach: Double,
    val positiveReach: Double,
    val imbalancePercent: Double,
    val span: Int,
    val medianStep: Double = 0.0,
    val p95Step: Double = 0.0,
    val stepMad: Double = 0.0,
    val spikeRatio: Double = 0.0
)

data class StickMotionProfileSnapshot(
    val sampleCount: Int,
    val axes: Map<String, StickMotionProfileAxis>,
    val leftCoveragePercent: Double,
    val rightCoveragePercent: Double,
    val medianReportIntervalMs: Double,
    val p95ReportIntervalMs: Double,
    val reportIntervalMadMs: Double,
    val captureStartedAtEpochMs: Long = 0L
)

data class StickMotionProfileAxisDelta(
    val negativeReachDelta: Double,
    val positiveReachDelta: Double,
    val imbalancePercentDelta: Double,
    val spanDelta: Int,
    val medianStepDelta: Double = 0.0,
    val p95StepDelta: Double = 0.0,
    val stepMadDelta: Double = 0.0,
    val spikeRatioDelta: Double = 0.0
)

data class StickMotionProfileComparison(
    val axes: Map<String, StickMotionProfileAxisDelta>,
    val leftCoveragePercentDelta: Double,
    val rightCoveragePercentDelta: Double,
    val medianReportIntervalMsDelta: Double,
    val p95ReportIntervalMsDelta: Double,
    val reportIntervalMadMsDelta: Double
)

object StickMotionProfileComparisonAnalyzer {
    const val MIN_SAMPLES = 60
    const val MIN_TIMING_INTERVALS = 30
    private const val MAX_SAMPLE_COUNT_RELATIVE_DIFFERENCE = 0.20

    /**
     * Only full, sufficiently sampled captures are eligible. A capture with
     * incomplete directional or angular coverage must not become a baseline.
     */
    fun createSnapshot(
        range: StickSweepRangeAdvice?,
        angular: DualStickAngularCoverageAdvice?,
        motion: StickMotionQualityAdvice?,
        captureStartedAtEpochMs: Long = 0L
    ): StickMotionProfileSnapshot? {
        if (range == null || angular == null || motion == null) return null
        if (range.sampleCount < MIN_SAMPLES || angular.left.sampleCount < MIN_SAMPLES ||
            angular.right.sampleCount < MIN_SAMPLES || motion.sampleCount < MIN_SAMPLES) return null
        if (range.leftStatus == StickSweepStatus.INCOMPLETE_SWEEP ||
            range.rightStatus == StickSweepStatus.INCOMPLETE_SWEEP) return null
        if (!hasUsableCoverage(angular.left) || !hasUsableCoverage(angular.right)) return null
        if (!hasUsableMotion(motion)) return null
        val timing = motion.sampleTiming ?: return null
        if (timing.intervalCount < MIN_TIMING_INTERVALS) return null

        val snapshot = StickMotionProfileSnapshot(
            sampleCount = minOf(range.sampleCount, angular.left.sampleCount, angular.right.sampleCount, motion.sampleCount),
            axes = mapOf(
                "LX" to range.leftX.toProfileAxis(motion.leftX),
                "LY" to range.leftY.toProfileAxis(motion.leftY),
                "RX" to range.rightX.toProfileAxis(motion.rightX),
                "RY" to range.rightY.toProfileAxis(motion.rightY)
            ),
            leftCoveragePercent = angular.left.coverageRatio * 100.0,
            rightCoveragePercent = angular.right.coverageRatio * 100.0,
            medianReportIntervalMs = timing.medianIntervalMs,
            p95ReportIntervalMs = timing.p95IntervalMs,
            reportIntervalMadMs = timing.medianAbsoluteDeviationMs,
            captureStartedAtEpochMs = captureStartedAtEpochMs
        )
        return snapshot.takeIf(::isValidSnapshot)
    }

    fun compare(
        before: StickMotionProfileSnapshot?,
        after: StickMotionProfileSnapshot?
    ): StickMotionProfileComparison? {
        if (before == null || after == null ||
            !isValidSnapshot(before) || !isValidSnapshot(after) ||
            before.captureStartedAtEpochMs <= 0L ||
            after.captureStartedAtEpochMs <= before.captureStartedAtEpochMs ||
            kotlin.math.abs(after.sampleCount - before.sampleCount).toDouble() /
                before.sampleCount.toDouble() > MAX_SAMPLE_COUNT_RELATIVE_DIFFERENCE ||
            before.axes.keys != after.axes.keys) return null

        val deltas = before.axes.mapValues { (axis, first) ->
            val second = after.axes.getValue(axis)
            StickMotionProfileAxisDelta(
                negativeReachDelta = second.negativeReach - first.negativeReach,
                positiveReachDelta = second.positiveReach - first.positiveReach,
                imbalancePercentDelta = second.imbalancePercent - first.imbalancePercent,
                spanDelta = second.span - first.span,
                medianStepDelta = second.medianStep - first.medianStep,
                p95StepDelta = second.p95Step - first.p95Step,
                stepMadDelta = second.stepMad - first.stepMad,
                spikeRatioDelta = second.spikeRatio - first.spikeRatio
            )
        }
        return StickMotionProfileComparison(
            axes = deltas,
            leftCoveragePercentDelta = after.leftCoveragePercent - before.leftCoveragePercent,
            rightCoveragePercentDelta = after.rightCoveragePercent - before.rightCoveragePercent,
            medianReportIntervalMsDelta = after.medianReportIntervalMs - before.medianReportIntervalMs,
            p95ReportIntervalMsDelta = after.p95ReportIntervalMs - before.p95ReportIntervalMs,
            reportIntervalMadMsDelta = after.reportIntervalMadMs - before.reportIntervalMadMs
        )
    }

    private fun isValidSnapshot(value: StickMotionProfileSnapshot): Boolean {
        if (value.sampleCount < MIN_SAMPLES || value.captureStartedAtEpochMs <= 0L ||
            value.axes.keys != setOf("LX", "LY", "RX", "RY")) return false
        if (!value.leftCoveragePercent.isFinite() || value.leftCoveragePercent !in 0.0..100.0) return false
        if (!value.rightCoveragePercent.isFinite() || value.rightCoveragePercent !in 0.0..100.0) return false
        val timing = listOf(
            value.medianReportIntervalMs,
            value.p95ReportIntervalMs,
            value.reportIntervalMadMs
        )
        if (timing.any { !it.isFinite() || it < 0.0 }) return false
        if (value.medianReportIntervalMs <= 0.0 ||
            value.p95ReportIntervalMs < value.medianReportIntervalMs) return false
        return value.axes.values.all { axis ->
            axis.negativeReach.isFinite() && axis.negativeReach in 0.0..127.5 &&
                axis.positiveReach.isFinite() && axis.positiveReach in 0.0..127.5 &&
                axis.imbalancePercent.isFinite() && axis.imbalancePercent in 0.0..100.0 &&
                axis.span in 0..255 &&
                axis.medianStep.isFinite() && axis.medianStep in 0.0..255.0 &&
                axis.p95Step.isFinite() && axis.p95Step in axis.medianStep..255.0 &&
                axis.stepMad.isFinite() && axis.stepMad in 0.0..255.0 &&
                axis.spikeRatio.isFinite() && axis.spikeRatio in 0.0..1.0
        }
    }

    private fun hasUsableMotion(value: StickMotionQualityAdvice): Boolean {
        if (value.status != StickTransitionStatus.REGULAR_TRANSITIONS) return false
        val axes = listOf(value.leftX, value.leftY, value.rightX, value.rightY)
        return axes.all { axis ->
            axis.transitionCount > 0 &&
                axis.spikeCount in 0..axis.transitionCount &&
                axis.medianStep.isFinite() && axis.medianStep >= 0.0 &&
                axis.p95Step.isFinite() && axis.p95Step >= axis.medianStep &&
                axis.medianAbsoluteDeviation.isFinite() && axis.medianAbsoluteDeviation >= 0.0 &&
                axis.spikeRatio.isFinite() && axis.spikeRatio in 0.0..1.0
        }
    }

    private fun hasUsableCoverage(value: StickAngularCoverage): Boolean =
        value.sampleCount >= MIN_SAMPLES &&
            value.status != StickAngularCoverageStatus.INSUFFICIENT_DATA &&
            value.status != StickAngularCoverageStatus.CENTER_ONLY &&
            value.status != StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE &&
            value.coveredSectorCount >= StickAngularCoverageAnalyzer.MIN_COVERED_SECTORS

    private fun StickSweepAxisRange.toProfileAxis(motion: AxisTransitionQuality) = StickMotionProfileAxis(
        negativeReach = negativeReach,
        positiveReach = positiveReach,
        imbalancePercent = imbalanceRatio * 100.0,
        span = span,
        medianStep = motion.medianStep,
        p95Step = motion.p95Step,
        stepMad = motion.medianAbsoluteDeviation,
        spikeRatio = motion.spikeRatio
    )
}
