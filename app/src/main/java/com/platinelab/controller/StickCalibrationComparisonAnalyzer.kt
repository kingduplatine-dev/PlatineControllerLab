package com.platinelab.controller

import kotlin.math.abs

/** Read-only comparison of two valid stationary center captures. */
enum class CalibrationAxisComparisonStatus { IMPROVED, REGRESSED, MIXED, UNCHANGED }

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
) {
    /** Canonical per-axis interpretation shared by aggregate analysis and the UI. */
    val status: CalibrationAxisComparisonStatus
        get() {
            // Range is descriptive, not inherently better or worse: a wider range
            // may mean restored reach or increased noise/instability.
            val positive = offsetImprovement > 0.5 || noiseImprovement > 0.25
            val negative = offsetImprovement < -0.5 || noiseImprovement < -0.25
            return when {
                positive && negative -> CalibrationAxisComparisonStatus.MIXED
                positive -> CalibrationAxisComparisonStatus.IMPROVED
                negative -> CalibrationAxisComparisonStatus.REGRESSED
                else -> CalibrationAxisComparisonStatus.UNCHANGED
            }
        }

    /** Conservative next step for this axis; never changes controller settings. */
    val recommendation: String
        get() = when (status) {
            CalibrationAxisComparisonStatus.IMPROVED ->
                "تحسن هذا المحور؛ احتفظ بالنتيجة وأعد اختبار الثبات للتأكد من استمرار التحسن."
            CalibrationAxisComparisonStatus.REGRESSED ->
                "تراجع هذا المحور؛ أعد اختبار الثبات له وحده، ثم راجع المعايرة المدعومة إذا تأكد التراجع."
            CalibrationAxisComparisonStatus.MIXED ->
                "تحسن أحد المقاييس وتراجع آخر في هذا المحور؛ لا تعتمد التغيير قبل اختبار المركز والضوضاء والمدى كلٌّ على حدة."
            CalibrationAxisComparisonStatus.UNCHANGED -> when {
                afterRange > beforeRange ->
                    "لم يتغير المركز أو الضوضاء بوضوح، لكن المدى اتسع بمقدار ${afterRange - beforeRange}؛ هذا وصف للمدى وليس حكمًا بأنه تحسن."
                afterRange < beforeRange ->
                    "لم يتغير المركز أو الضوضاء بوضوح، لكن المدى تقلص بمقدار ${beforeRange - afterRange}؛ تحقق من الوصول الكامل للعصا."
                else ->
                    "لم يتغير هذا المحور بما يتجاوز حدود القياس؛ لا حاجة لتعديل إضافي بناءً على هذه المقارنة."
            }
        }
}

data class StickCalibrationComparison(
    val status: CalibrationComparisonStatus,
    val improvedAxes: Int,
    val unchangedAxes: Int,
    val regressedAxes: Int,
    val mixedAxes: Int,
    val axes: Map<String, CalibrationAxisComparison>,
    val explanation: String,
    val excludedAxes: List<String> = emptyList()
)

/**
 * Compares stationary center captures only. It does not prove that calibration
 * caused a change, and it does not assess range, circularity, latency or game response.
 * Both captures must independently pass the advisor's stationary-quality gates.
 */
object StickCalibrationComparisonAnalyzer {
    fun analyze(
        before: StickCalibrationAdvice?,
        after: StickCalibrationAdvice?
    ): StickCalibrationComparison {
        if (before == null || after == null ||
            before.sampleCount < StickCalibrationAdvice.MIN_SAMPLES ||
            after.sampleCount < StickCalibrationAdvice.MIN_SAMPLES ||
            !hasConsistentConfidence(before) || !hasConsistentConfidence(after)
        ) {
            return StickCalibrationComparison(
                CalibrationComparisonStatus.INCOMPARABLE, 0, 0, 0, 0, emptyMap(),
                "لا يمكن المقارنة: التسجيلان لا يحتويان على عدد كافٍ من العينات."
            )
        }
        val beforeAxes = mapOf(
            "LX" to before.leftX, "LY" to before.leftY,
            "RX" to before.rightX, "RY" to before.rightY
        )
        val afterAxes = mapOf(
            "LX" to after.leftX, "LY" to after.leftY,
            "RX" to after.rightX, "RY" to after.rightY
        )
        val eligibleAxes = beforeAxes.keys.filter { name ->
            isAxisComparable(beforeAxes.getValue(name)) && isAxisComparable(afterAxes.getValue(name))
        }
        val excludedAxes = beforeAxes.keys.filterNot { it in eligibleAxes }.sorted()
        if (eligibleAxes.isEmpty()) {
            return StickCalibrationComparison(
                CalibrationComparisonStatus.INCOMPARABLE, 0, 0, 0, 0, emptyMap(),
                "لا توجد محاور صالحة للمقارنة؛ يجب أن يكون كل محور ثابتًا في التسجيلين.",
                excludedAxes
            )
        }
        val comparisons = eligibleAxes.associateWith { name ->
            val first = beforeAxes.getValue(name)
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
            when (axis.status) {
                CalibrationAxisComparisonStatus.IMPROVED -> improved++
                CalibrationAxisComparisonStatus.REGRESSED -> regressed++
                CalibrationAxisComparisonStatus.MIXED -> mixed++
                CalibrationAxisComparisonStatus.UNCHANGED -> unchanged++
            }
        }
        val status = when {
            improved > 0 && regressed > 0 || mixed > 0 -> CalibrationComparisonStatus.MIXED
            improved > 0 -> CalibrationComparisonStatus.IMPROVED
            regressed > 0 -> CalibrationComparisonStatus.REGRESSED
            else -> CalibrationComparisonStatus.UNCHANGED
        }
        val counts = "محاور تحسنت=$improved؛ دون تغير=$unchanged؛ تراجعت=$regressed؛ بنتائج متعارضة=$mixed."
        val explanation = when (status) {
            CalibrationComparisonStatus.IMPROVED -> "تحسّن عدد من محاور المركز أو استقرارها مقارنة بخط الأساس. $counts"
            CalibrationComparisonStatus.REGRESSED -> "تراجع عدد من محاور المركز أو استقرارها مقارنة بخط الأساس. $counts"
            CalibrationComparisonStatus.UNCHANGED -> "لم يظهر تغير يتجاوز حدود القياس في المحاور المقارنة. $counts"
            CalibrationComparisonStatus.MIXED -> "النتائج متفاوتة بين المحاور أو بين مقاييس المحور نفسه؛ لا يمكن إعلان تحسن شامل. $counts"
            CalibrationComparisonStatus.INCOMPARABLE -> "التسجيلان غير صالحين للمقارنة. $counts"
        }
        // Sample volume affects confidence even when the individual axis gates pass.
        // Keep that context visible so a short capture is not mistaken for equally
        // strong evidence as a longer independent capture.
        val captureQualityNote = " عدد عينات خط الأساس=${before.sampleCount} (الثقة=${"%.1f".format(java.util.Locale.ROOT, before.confidence * 100)}%)؛ " +
            "عدد عينات ما بعد المعايرة=${after.sampleCount} (الثقة=${"%.1f".format(java.util.Locale.ROOT, after.confidence * 100)}%)."
        val exclusionNote = if (excludedAxes.isEmpty()) "" else
            " المحاور المستبعدة لعدم ثباتها في أحد التسجيلين: ${excludedAxes.joinToString()}."
        return StickCalibrationComparison(
            status, improved, unchanged, regressed, mixed, comparisons,
            explanation + captureQualityNote + exclusionNote, excludedAxes
        )
    }

    private fun isAxisComparable(axis: AxisCalibrationEstimate): Boolean =
        axis.isTrustworthyStationaryCaptureAxis()

    private fun AxisCalibrationEstimate.hasValidConfidenceInputs(): Boolean =
        median.isFinite() &&
            min in 0..255 && max in 0..255 &&
            min <= max &&
            median in min.toDouble()..max.toDouble() &&
            offsetFromNominal.isFinite() &&
            abs(offsetFromNominal - (median - StickCalibrationAdvice.NOMINAL_CENTER)) <= 0.001 &&
            medianAbsoluteDeviation.isFinite() &&
            medianAbsoluteDeviation >= 0.0 &&
            medianAbsoluteDeviation <= range.toDouble()

    /** Confidence must match the same sample-volume and worst-axis quality formula as the advisor. */
    private fun hasConsistentConfidence(capture: StickCalibrationAdvice): Boolean {
        if (!capture.confidence.isFinite() || capture.confidence !in 0.0..1.0) return false
        // Confidence is computed from all structurally valid axes, including
        // noisy/moving axes that are later excluded from the comparison itself.
        // This mirrors the advisor's confidence formula without letting corrupted
        // metadata on one axis invalidate otherwise comparable axes.
        val axes = listOf(capture.leftX, capture.leftY, capture.rightX, capture.rightY)
            .filter { it.hasValidConfidenceInputs() }
        if (axes.isEmpty()) return false
        val worstRange = axes.maxOf { it.range }
        val worstMad = axes.maxOf { it.medianAbsoluteDeviation }
        val sampleFactor = (capture.sampleCount.toDouble() / 120.0).coerceIn(0.0, 1.0)
        val rangeFactor = (1.0 - worstRange.toDouble() / (StickCalibrationAdvice.MAX_STATIONARY_RANGE + 1)).coerceIn(0.0, 1.0)
        val noiseFactor = (1.0 - worstMad / (StickCalibrationAdvice.MAX_STATIONARY_MAD + 0.01)).coerceIn(0.0, 1.0)
        val expected = (sampleFactor * rangeFactor * noiseFactor).coerceIn(0.0, 1.0)
        return abs(capture.confidence - expected) <= 0.001
    }
}
