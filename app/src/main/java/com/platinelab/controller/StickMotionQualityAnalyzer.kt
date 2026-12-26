package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.ceil

enum class StickTransitionStatus {
    INSUFFICIENT_DATA,
    NO_SIGNIFICANT_MOVEMENT,
    REGULAR_TRANSITIONS,
    IRREGULAR_TRANSITIONS
}

data class AxisTransitionQuality(
    val medianStep: Double,
    val p95Step: Double,
    val medianAbsoluteDeviation: Double,
    val spikeCount: Int,
    val spikeRatio: Double,
    val transitionCount: Int
)

data class StickSampleTimingQuality(
    val intervalCount: Int,
    val medianIntervalMs: Double,
    val p95IntervalMs: Double,
    val medianAbsoluteDeviationMs: Double,
    val maxIntervalMs: Double = 0.0,
    val longGapCount: Int = 0,
    val invalidIntervalCount: Int = 0,
    val jitterPercent: Double = 0.0
)

data class StickMotionQualityAdvice(
    val status: StickTransitionStatus,
    val sampleCount: Int,
    val leftX: AxisTransitionQuality,
    val leftY: AxisTransitionQuality,
    val rightX: AxisTransitionQuality,
    val rightY: AxisTransitionQuality,
    val sampleTiming: StickSampleTimingQuality?,
    val explanation: String
)

/**
 * Read-only temporal-shape diagnostic over consecutive raw HID samples.
 *
 * It measures changes between adjacent reports, not elapsed time, USB latency,
 * game response, or physical stick smoothness. Deliberate fast movement can
 * produce large steps, so the result is advisory and must be interpreted with
 * the guided sweep capture.
 */
object StickMotionQualityAnalyzer {
    const val MIN_SAMPLES = 60
    private const val MIN_SPIKES_FOR_WARNING = 3
    private const val MIN_SPIKE_RATIO = 0.02
    private const val ABSOLUTE_SPIKE_FLOOR = 8.0

    fun analyze(samples: List<DualSenseStickSample>): StickMotionQualityAdvice? {
        if (samples.size < MIN_SAMPLES) return null
        val axes = listOf(
            samples.map { it.leftX },
            samples.map { it.leftY },
            samples.map { it.rightX },
            samples.map { it.rightY }
        ).map(::analyzeAxis)

        val moving = axes.any { it.medianStep > 0.0 || it.p95Step > 0.0 }
        val irregular = axes.any {
            it.spikeCount >= MIN_SPIKES_FOR_WARNING &&
                it.spikeRatio >= MIN_SPIKE_RATIO
        }
        val status = when {
            !moving -> StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT
            irregular -> StickTransitionStatus.IRREGULAR_TRANSITIONS
            else -> StickTransitionStatus.REGULAR_TRANSITIONS
        }
        val explanation = when (status) {
            StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT ->
                "No meaningful axis changes were captured. Move the stick through a steady sweep before assessing transitions."
            StickTransitionStatus.IRREGULAR_TRANSITIONS ->
                "Some consecutive-report changes are unusually large compared with the typical change in this capture. Repeat the sweep; deliberate rapid movement can also cause this result."
            StickTransitionStatus.REGULAR_TRANSITIONS ->
                "No repeated outlier pattern was detected in consecutive-report changes. This is not a measurement of latency or in-game response speed."
            StickTransitionStatus.INSUFFICIENT_DATA ->
                "More samples are required."
        }
        return StickMotionQualityAdvice(
            status, samples.size, axes[0], axes[1], axes[2], axes[3], analyzeTiming(samples), explanation
        )
    }

    private fun analyzeAxis(values: List<Int>): AxisTransitionQuality {
        val steps = values.zipWithNext { a, b -> abs(b - a).toDouble() }.sorted()
        if (steps.isEmpty()) return AxisTransitionQuality(0.0, 0.0, 0.0, 0, 0.0, 0)
        val median = median(steps)
        val deviations = steps.map { abs(it - median) }.sorted()
        val mad = median(deviations)
        val threshold = maxOf(ABSOLUTE_SPIKE_FLOOR, median + 6.0 * mad)
        val spikes = steps.count { it > threshold }
        return AxisTransitionQuality(
            medianStep = median,
            p95Step = percentile95(steps),
            medianAbsoluteDeviation = mad,
            spikeCount = spikes,
            spikeRatio = spikes.toDouble() / steps.size,
            transitionCount = steps.size
        )
    }

    private fun median(sorted: List<Double>): Double {
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0)
            (sorted[middle - 1] + sorted[middle]) / 2.0
        else sorted[middle]
    }

    private fun percentile95(sorted: List<Double>): Double {
        val index = ceil(sorted.size * 0.95).toInt().coerceIn(1, sorted.size) - 1
        return sorted[index]
    }
    /**
     * Host-side intervals between received USB reports. These are sampling
     * intervals, not controller-internal latency or end-to-end game latency.
     * Missing/non-monotonic timestamps are excluded.
     */
    private fun analyzeTiming(samples: List<DualSenseStickSample>): StickSampleTimingQuality? {
        var invalidIntervals = 0
        val intervalsMs = samples.zipWithNext { first, second ->
            if (first.capturedAtNanos > 0L && second.capturedAtNanos > first.capturedAtNanos) {
                (second.capturedAtNanos - first.capturedAtNanos) / 1_000_000.0
            } else {
                invalidIntervals++
                null
            }
        }.filterNotNull().sorted()
        if (intervalsMs.isEmpty()) return null
        val center = median(intervalsMs)
        val mad = median(intervalsMs.map { abs(it - center) }.sorted())
        // Long gaps are relative to this capture's own host-side cadence.
        // They do not prove a dropped controller report or controller latency.
        val longGapThreshold = center * 2.5
        return StickSampleTimingQuality(
            intervalCount = intervalsMs.size,
            medianIntervalMs = center,
            p95IntervalMs = percentile95(intervalsMs),
            medianAbsoluteDeviationMs = mad,
            maxIntervalMs = intervalsMs.last(),
            longGapCount = intervalsMs.count { it > longGapThreshold },
            invalidIntervalCount = invalidIntervals,
            jitterPercent = if (center > 0.0) mad / center * 100.0 else 0.0
        )
    }

}
