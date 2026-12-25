package com.platinelab.controller

import kotlin.math.abs

/** Read-only comparison of two valid stationary center captures. */
enum class CalibrationComparisonStatus {
    INCOMPARABLE,
    IMPROVED,
    UNCHANGED,
    REGRESSED,
    MIXED
}

data class CalibrationAxisComparison(
    val beforeAbsoluteOffset: Double,
    val afterAbsoluteOffset: Double,
    val offsetImprovement: Double,
    val beforeNoiseMad: Double,
    val afterNoiseMad: Double,
    val noiseImprovement: Double,
    val beforeRange: Int,
    val afterRange: Int
)

data class StickCalibrationComparison(
    val status: CalibrationComparisonStatus,
    val improvedAxes: Int,
    val unchangedAxes: Int,
    val regressedAxes: Int,
    val mixedAxes: Int,
    val axes: Map<String, CalibrationAxisComparison>,
    val explanation: String
)

/**
 * Compares stationary center captures only. It does not prove that calibration
 * caused a change, and it does not assess range, circularity, latency or game response.
 * Both captures must independently pass the advisor's stationary-quality gates.
 */
object StickCalibrationComparisonAnalyzer {
    private const val OFFSET_EPSILON = 0.5
    private const val NOISE_EPSILON = 0.25
    private const val RANGE_EPSILON = 1

    fun analyze(
        before: StickCalibrationAdvice?,
        after: StickCalibrationAdvice?
    ): StickCalibrationComparison {
        if (!isComparable(before) || !isComparable(after)) {
            return StickCalibrationComparison(
                CalibrationComparisonStatus.INCOMPARABLE, 0, 0, 0, 0, emptyMap(),
                "لا يمكن المقارنة: يلزم تسجيلان ثابتان وكافيان دون حركة أو ضوضاء زائدة."
            )
        }
        before!!
        after!!
        val beforeAxes = mapOf(
            "LX" to before.leftX, "LY" to before.leftY,
            "RX" to before.rightX, "RY" to before.rightY
        )
        val afterAxes = mapOf(
            "LX" to after.leftX, "LY" to after.leftY,
            "RX" to after.rightX, "RY" to after.rightY
        )
        val comparisons = beforeAxes.mapValues { (name, first) ->
            val second = afterAxes.getValue(name)
            CalibrationAxisComparison(
                beforeAbsoluteOffset = abs(first.offsetFromNominal),
                afterAbsoluteOffset = abs(second.offsetFromNominal),
                offsetImprovement = abs(first.offsetFromNominal) - abs(second.offsetFromNominal),
                beforeNoiseMad = first.medianAbsoluteDeviation,
                afterNoiseMad = second.medianAbsoluteDeviation,
                noiseImprovement = first.medianAbsoluteDeviation - second.medianAbsoluteDeviation,
                beforeRange = first.range,
                afterRange = second.range
            )
        }
        var improved = 0
        var regressed = 0
        var unchanged = 0
        var mixed = 0
        comparisons.values.forEach { axis ->
            val offsetDelta = axis.offsetImprovement
            val noiseDelta = axis.noiseImprovement
            val rangeDelta = axis.beforeRange - axis.afterRange
            val positive = offsetDelta > OFFSET_EPSILON || noiseDelta > NOISE_EPSILON || rangeDelta >= RANGE_EPSILON
            val negative = offsetDelta < -OFFSET_EPSILON || noiseDelta < -NOISE_EPSILON || rangeDelta <= -RANGE_EPSILON
            when {
                positive && !negative -> improved++
                negative && !positive -> regressed++
                positive && negative -> mixed++
                else -> unchanged++
            }
        }
        val status = when {
            improved > 0 && regressed > 0 || mixed > 0 -> CalibrationComparisonStatus.MIXED
            improved > 0 -> CalibrationComparisonStatus.IMPROVED
            regressed > 0 -> CalibrationComparisonStatus.REGRESSED
            else -> CalibrationComparisonStatus.UNCHANGED
        }
        val explanation = when (status) {
            CalibrationComparisonStatus.IMPROVED -> "تحسّن عدد من محاور المركز أو استقرارها مقارنة بخط الأساس."
            CalibrationComparisonStatus.REGRESSED -> "تراجع عدد من محاور المركز أو استقرارها مقارنة بخط الأساس."
            CalibrationComparisonStatus.UNCHANGED -> "لم يظهر تغير يتجاوز حدود القياس في المحاور المقارنة."
            CalibrationComparisonStatus.MIXED -> "تحسنت بعض المحاور بينما تراجعت محاور أخرى؛ لا يمكن إعلان تحسن شامل."
            CalibrationComparisonStatus.INCOMPARABLE -> "التسجيلان غير صالحين للمقارنة."
        }
        return StickCalibrationComparison(status, improved, unchanged, regressed, mixed, comparisons, explanation)
    }

    private fun isComparable(advice: StickCalibrationAdvice?): Boolean =
        advice != null &&
            (advice.status == StickAdviceStatus.CENTERED ||
                advice.status == StickAdviceStatus.POSSIBLE_CENTER_OFFSET) &&
            advice.sampleCount >= StickCalibrationAdvice.MIN_SAMPLES
}
