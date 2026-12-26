package com.platinelab.controller

import kotlin.math.abs

enum class StickReturnRepeatabilityStatus {
    INSUFFICIENT_CYCLES,
    REPEATABLE,
    INTERMITTENT_OFFSET,
    REPEATED_OFFSET
}

data class StickReturnAxisRepeatability(
    val meanDelta: Double,
    val maxAbsoluteDelta: Double,
    val offsetCycles: Int,
    val positiveOffsetCycles: Int,
    val negativeOffsetCycles: Int
)

data class StickReturnRepeatabilityResult(
    val status: StickReturnRepeatabilityStatus,
    val totalCycles: Int,
    val validCycles: Int,
    /** Number of valid cycles in which at least one axis exceeded the threshold. */
    val offsetCycles: Int,
    val axes: Map<String, StickReturnAxisRepeatability>,
    val explanation: String
)

/**
 * Aggregates independent return-to-center cycles. It is read-only and does not
 * alter controller calibration. Unstable/insufficient cycles are excluded.
 */
object StickReturnRepeatabilityAnalyzer {
    const val MIN_VALID_CYCLES = 3
    const val OFFSET_THRESHOLD = StickReturnAnalyzer.RETURN_DELTA_THRESHOLD

    fun analyze(cycles: List<StickReturnResult>): StickReturnRepeatabilityResult {
        val axisNames = listOf("LX", "LY", "RX", "RY")
        // Only accept complete captures that could have been produced by the
        // return analyzer. A persisted/corrupted partial result must not count
        // toward the three independent cycles required for a repeatability claim.
        val valid = cycles.filter { cycle ->
            val eligibleStatus = cycle.status == StickReturnStatus.CONSISTENT_RETURN ||
                cycle.status == StickReturnStatus.RETURN_OFFSET_DETECTED
            val completeCapture =
                cycle.sampleCountBaseline >= StickReturnAnalyzer.MIN_SAMPLES &&
                    cycle.sampleCountReturn >= StickReturnAnalyzer.MIN_SAMPLES
            val validAxes = axisNames.all { axis ->
                val result = cycle.axes[axis] ?: return@all false
                result.baselineMedian.isFinite() &&
                    result.returnMedian.isFinite() &&
                    result.delta.isFinite() &&
                    result.baselineMedian in 0.0..255.0 &&
                    result.returnMedian in 0.0..255.0 &&
                    abs(result.delta - (result.returnMedian - result.baselineMedian)) <= 0.001
            }
            val hasOffset = validAxes && axisNames.any { axis ->
                abs(cycle.axes.getValue(axis).delta) >= OFFSET_THRESHOLD
            }
            val statusMatchesMeasurements = when (cycle.status) {
                StickReturnStatus.CONSISTENT_RETURN -> !hasOffset
                StickReturnStatus.RETURN_OFFSET_DETECTED -> hasOffset
                else -> false
            }
            eligibleStatus && completeCapture && validAxes && statusMatchesMeasurements
        }
        val excludedCycles = cycles.size - valid.size
        if (valid.size < MIN_VALID_CYCLES) {
            return StickReturnRepeatabilityResult(
                StickReturnRepeatabilityStatus.INSUFFICIENT_CYCLES,
                cycles.size, valid.size, 0, emptyMap(),
                "يلزم 3 دورات صالحة على الأقل؛ الصالح: ${valid.size}، المستبعد: $excludedCycles من أصل ${cycles.size}. الدورات غير المستقرة أو ناقصة العينات أو المتناقضة لا تدخل في المقارنة."
            )
        }

        val axisResults = axisNames.mapNotNull { axis ->
            val deltas = valid.mapNotNull { it.axes[axis]?.delta }
            if (deltas.size != valid.size) return@mapNotNull null
            axis to StickReturnAxisRepeatability(
                meanDelta = deltas.average(),
                maxAbsoluteDelta = deltas.maxOf { abs(it) },
                offsetCycles = deltas.count { abs(it) >= OFFSET_THRESHOLD },
                positiveOffsetCycles = deltas.count { it >= OFFSET_THRESHOLD },
                negativeOffsetCycles = deltas.count { it <= -OFFSET_THRESHOLD }
            )
        }.toMap()

        if (axisResults.size != axisNames.size) {
            return StickReturnRepeatabilityResult(
                StickReturnRepeatabilityStatus.INSUFFICIENT_CYCLES,
                cycles.size, valid.size, 0, axisResults,
                "بعض الدورات لا تحتوي على بيانات المحاور كاملة؛ أعد الاختبار. الصالح: ${valid.size}، المستبعد: $excludedCycles من أصل ${cycles.size}."
            )
        }

        // Count affected cycles, not axis-cycle events: several axes in one
        // cycle must not masquerade as a repeated fault across independent cycles.
        val affectedCycles = valid.count { cycle ->
            axisNames.any { axis -> abs(cycle.axes.getValue(axis).delta) >= OFFSET_THRESHOLD }
        }
        // A repeat must have the same direction on the same axis. Opposite
        // signed offsets can cancel in the mean and are not a stable bias.
        val repeatedOnSameAxis = axisResults.values.any {
            maxOf(it.positiveOffsetCycles, it.negativeOffsetCycles) >= 2
        }
        val status = when {
            affectedCycles == 0 -> StickReturnRepeatabilityStatus.REPEATABLE
            repeatedOnSameAxis -> StickReturnRepeatabilityStatus.REPEATED_OFFSET
            else -> StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET
        }
        val explanation = when (status) {
            StickReturnRepeatabilityStatus.REPEATABLE ->
                "الرجوع متكرر ضمن حد الاختبار في جميع الدورات الصالحة."
            StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET ->
                "ظهر اختلاف دون تكرار المحور نفسه عبر دورتين مستقلتين؛ النتيجة غير حاسمة وتحتاج إعادة اختبار موجّه."
            StickReturnRepeatabilityStatus.REPEATED_OFFSET ->
                "ظهر اختلاف المحور نفسه في دورتين مستقلتين أو أكثر؛ افحص المحور والاتجاه وأعد الاختبار قبل استنتاج وجود عطل."
            StickReturnRepeatabilityStatus.INSUFFICIENT_CYCLES ->
                "الدورات الصالحة غير كافية."
        }
        val transparentExplanation =
            "$explanation الصالح: ${valid.size}، المستبعد: $excludedCycles من أصل ${cycles.size}."
        return StickReturnRepeatabilityResult(
            status, cycles.size, valid.size, affectedCycles, axisResults, transparentExplanation
        )
    }
}
