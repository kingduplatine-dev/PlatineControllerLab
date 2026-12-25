package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.max

/**
 * Read-only assessment of a captured stick sweep.
 *
 * This describes the range present in the supplied capture; it cannot prove
 * the controller's physical maximum range unless the user completed a full sweep.
 * It never writes calibration data or transforms live input.
 */
enum class StickSweepStatus {
    INSUFFICIENT_DATA,
    INCOMPLETE_SWEEP,
    ASYMMETRIC_SWEEP,
    BALANCED_SWEEP
}

data class StickSweepAxisRange(
    val min: Int,
    val max: Int,
    val negativeReach: Double,
    val positiveReach: Double,
    val imbalanceRatio: Double,
    val touchesLowerBoundary: Boolean,
    val touchesUpperBoundary: Boolean
) {
    val span: Int get() = max - min
}

data class StickSweepRangeAdvice(
    val status: StickSweepStatus,
    val sampleCount: Int,
    val leftX: StickSweepAxisRange,
    val leftY: StickSweepAxisRange,
    val rightX: StickSweepAxisRange,
    val rightY: StickSweepAxisRange,
    val leftStatus: StickSweepStatus,
    val rightStatus: StickSweepStatus,
    val explanation: String
)

object StickSweepRangeAnalyzer {
    const val MIN_SAMPLES = 60
    const val NOMINAL_CENTER = 127.5
    const val MIN_DIRECTIONAL_REACH = 64.0
    const val MAX_IMBALANCE_RATIO = 0.20
    private const val LOWER_BOUNDARY = 2
    private const val UPPER_BOUNDARY = 253

    fun analyze(samples: List<DualSenseStickSample>): StickSweepRangeAdvice? {
        if (samples.size < MIN_SAMPLES) return null

        val axes = listOf(
            samples.map { it.leftX },
            samples.map { it.leftY },
            samples.map { it.rightX },
            samples.map { it.rightY }
        ).map(::range)

        val leftStatus = assessStick(axes[0], axes[1])
        val rightStatus = assessStick(axes[2], axes[3])
        val status = when {
            leftStatus == StickSweepStatus.INCOMPLETE_SWEEP || rightStatus == StickSweepStatus.INCOMPLETE_SWEEP ->
                StickSweepStatus.INCOMPLETE_SWEEP
            leftStatus == StickSweepStatus.ASYMMETRIC_SWEEP || rightStatus == StickSweepStatus.ASYMMETRIC_SWEEP ->
                StickSweepStatus.ASYMMETRIC_SWEEP
            else -> StickSweepStatus.BALANCED_SWEEP
        }
        val explanation = when (status) {
            StickSweepStatus.INCOMPLETE_SWEEP ->
                "The capture did not reach far enough in at least one direction. Repeat a slow, complete circular sweep; this is not proof of a controller fault."
            StickSweepStatus.ASYMMETRIC_SWEEP ->
                "The captured positive and negative reaches differ on at least one axis. Repeat the sweep to distinguish a consistent range imbalance from an incomplete or uneven movement."
            StickSweepStatus.BALANCED_SWEEP ->
                "The captured sweep has adequate reach in both directions and no large per-axis imbalance. This does not by itself prove the controller's absolute physical range."
            StickSweepStatus.INSUFFICIENT_DATA -> "More sweep samples are required."
        }

        return StickSweepRangeAdvice(
            status = status,
            sampleCount = samples.size,
            leftX = axes[0],
            leftY = axes[1],
            rightX = axes[2],
            rightY = axes[3],
            leftStatus = leftStatus,
            rightStatus = rightStatus,
            explanation = explanation
        )
    }

    private fun assessStick(x: StickSweepAxisRange, y: StickSweepAxisRange): StickSweepStatus {
        val incomplete = listOf(x, y).any {
            it.negativeReach < MIN_DIRECTIONAL_REACH ||
                it.positiveReach < MIN_DIRECTIONAL_REACH
        }
        val asymmetric = listOf(x, y).any { it.imbalanceRatio > MAX_IMBALANCE_RATIO }
        return when {
            incomplete -> StickSweepStatus.INCOMPLETE_SWEEP
            asymmetric -> StickSweepStatus.ASYMMETRIC_SWEEP
            else -> StickSweepStatus.BALANCED_SWEEP
        }
    }

    private fun range(values: List<Int>): StickSweepAxisRange {
        val minValue = values.minOrNull() ?: 0
        val maxValue = values.maxOrNull() ?: 0
        val negative = (NOMINAL_CENTER - minValue).coerceAtLeast(0.0)
        val positive = (maxValue - NOMINAL_CENTER).coerceAtLeast(0.0)
        val largest = max(negative, positive)
        val imbalance = if (largest == 0.0) 1.0 else abs(positive - negative) / largest
        return StickSweepAxisRange(
            min = minValue,
            max = maxValue,
            negativeReach = negative,
            positiveReach = positive,
            imbalanceRatio = imbalance,
            touchesLowerBoundary = minValue <= LOWER_BOUNDARY,
            touchesUpperBoundary = maxValue >= UPPER_BOUNDARY
        )
    }
}
