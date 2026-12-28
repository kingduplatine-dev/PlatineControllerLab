package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.max

/**
 * Conservative, read-only advisor for stationary DualSense stick samples.
 *
 * It never writes calibration values or changes controller input. Its purpose is
 * to decide whether a capture is trustworthy and whether a center calibration
 * is worth considering. Samples must be collected while the sticks are untouched.
 */
enum class StickAdviceStatus {
    INSUFFICIENT_DATA,
    MOVEMENT_DETECTED,
    EXCESSIVE_NOISE,
    CENTERED,
    POSSIBLE_CENTER_OFFSET
}

data class AxisCalibrationEstimate(
    val median: Double,
    val offsetFromNominal: Double,
    val medianAbsoluteDeviation: Double,
    val min: Int,
    val max: Int
) {
    val range: Int get() = max - min
}

/**
 * Shared quality gate for downstream consumers of a stationary axis estimate.
 * Keeps the advisor and before/after comparison from trusting different data.
 */
internal fun AxisCalibrationEstimate.isTrustworthyStationaryCaptureAxis(): Boolean =
    median.isFinite() &&
        min in 0..255 && max in 0..255 &&
        min <= max &&
        median in min.toDouble()..max.toDouble() &&
        offsetFromNominal.isFinite() &&
        kotlin.math.abs(offsetFromNominal - (median - StickCalibrationAdvice.NOMINAL_CENTER)) <= 0.001 &&
        medianAbsoluteDeviation.isFinite() &&
        medianAbsoluteDeviation >= 0.0 &&
        range in 0..StickCalibrationAdvice.MAX_STATIONARY_RANGE &&
        medianAbsoluteDeviation <= range.toDouble() &&
        medianAbsoluteDeviation <= StickCalibrationAdvice.MAX_STATIONARY_MAD

data class StickCalibrationAdvice(
    val status: StickAdviceStatus,
    val sampleCount: Int,
    val leftX: AxisCalibrationEstimate,
    val leftY: AxisCalibrationEstimate,
    val rightX: AxisCalibrationEstimate,
    val rightY: AxisCalibrationEstimate,
    val confidence: Double,
    val explanation: String
) {
    val centerCorrectionSuggested: Boolean
        get() = status == StickAdviceStatus.POSSIBLE_CENTER_OFFSET &&
            confidence.isFinite() &&
            confidence in 0.0..1.0 &&
            confidence >= MIN_CORRECTION_CONFIDENCE &&
            listOf(leftX, leftY, rightX, rightY).all {
                it.isTrustworthyStationaryCaptureAxis()
            }

    companion object {
        const val NOMINAL_CENTER = 127.5
        const val MIN_SAMPLES = 30
        const val MAX_STATIONARY_RANGE = 8
        const val MAX_STATIONARY_MAD = 2.0
        const val CENTER_OFFSET_THRESHOLD = 2.0
        // Do not recommend a hardware calibration from a weak or noisy capture.
        const val MIN_CORRECTION_CONFIDENCE = 0.75
    }
}

object StickCalibrationAdvisor {
    fun analyze(samples: List<DualSenseStickSample>): StickCalibrationAdvice? {
        if (samples.size < StickCalibrationAdvice.MIN_SAMPLES) return null

        // HID stick coordinates are unsigned bytes. Reject corrupted samples
        // before estimating offsets or allowing a center-calibration suggestion.
        if (samples.any { sample ->
                sample.leftX !in 0..255 ||
                    sample.leftY !in 0..255 ||
                    sample.rightX !in 0..255 ||
                    sample.rightY !in 0..255
            }) return null

        val axes = listOf(
            samples.map { it.leftX },
            samples.map { it.leftY },
            samples.map { it.rightX },
            samples.map { it.rightY }
        ).map(::estimate)

        val movement = axes.any { it.range > StickCalibrationAdvice.MAX_STATIONARY_RANGE }
        val noisy = axes.any { it.medianAbsoluteDeviation > StickCalibrationAdvice.MAX_STATIONARY_MAD }
        val offset = axes.any { abs(it.offsetFromNominal) >= StickCalibrationAdvice.CENTER_OFFSET_THRESHOLD }

        val status = when {
            movement -> StickAdviceStatus.MOVEMENT_DETECTED
            noisy -> StickAdviceStatus.EXCESSIVE_NOISE
            offset -> StickAdviceStatus.POSSIBLE_CENTER_OFFSET
            else -> StickAdviceStatus.CENTERED
        }

        // Confidence reflects capture quality and sample volume, not certainty
        // that the physical potentiometer or NVS is healthy.
        val worstRange = axes.maxOf { it.range }
        val worstMad = axes.maxOf { it.medianAbsoluteDeviation }
        val sampleFactor = (samples.size.toDouble() / 120.0).coerceIn(0.0, 1.0)
        val rangeFactor = (1.0 - worstRange.toDouble() / (StickCalibrationAdvice.MAX_STATIONARY_RANGE + 1)).coerceIn(0.0, 1.0)
        val noiseFactor = (1.0 - worstMad / (StickCalibrationAdvice.MAX_STATIONARY_MAD + 0.01)).coerceIn(0.0, 1.0)
        val confidence = sampleFactor * rangeFactor * noiseFactor

        val explanation = when (status) {
            StickAdviceStatus.MOVEMENT_DETECTED -> "The stick moved during capture. Repeat with both sticks untouched."
            StickAdviceStatus.EXCESSIVE_NOISE -> "The readings fluctuate too much for a safe center estimate. Repeat the test."
            StickAdviceStatus.POSSIBLE_CENTER_OFFSET -> if (confidence >= StickCalibrationAdvice.MIN_CORRECTION_CONFIDENCE)
                "The stationary median is offset from nominal center with sufficient capture quality. The supported center calibration may be considered, then verify again."
            else
                "A possible center offset was measured, but capture confidence is too low to recommend calibration. Repeat the stationary test before changing controller calibration."
            StickAdviceStatus.CENTERED -> "All four axes are close to nominal center with a stable capture."
            StickAdviceStatus.INSUFFICIENT_DATA -> "More samples are required."
        }

        return StickCalibrationAdvice(
            status, samples.size, axes[0], axes[1], axes[2], axes[3],
            confidence.coerceIn(0.0, 1.0), explanation
        )
    }

    private fun estimate(values: List<Int>): AxisCalibrationEstimate {
        val sorted = values.sorted()
        val median = medianInts(sorted)
        val deviations = sorted.map { abs(it - median) }.sorted()
        return AxisCalibrationEstimate(
            median = median,
            offsetFromNominal = median - StickCalibrationAdvice.NOMINAL_CENTER,
            medianAbsoluteDeviation = medianDoubles(deviations),
            min = sorted.first(),
            max = sorted.last()
        )
    }

    private fun medianDoubles(sorted: List<Double>): Double {
        if (sorted.isEmpty()) return 0.0
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        } else sorted[middle]
    }

    private fun medianInts(sorted: List<Int>): Double {
        if (sorted.isEmpty()) return 0.0
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1].toDouble() + sorted[middle].toDouble()) / 2.0
        } else sorted[middle].toDouble()
    }
}
