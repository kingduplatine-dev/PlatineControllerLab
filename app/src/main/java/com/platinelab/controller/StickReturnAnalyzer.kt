package com.platinelab.controller

import kotlin.math.abs

/** Read-only comparison of stick center before movement and after release. */
enum class StickReturnStatus {
    INSUFFICIENT_DATA, UNSTABLE_BASELINE, UNSTABLE_RETURN,
    RETURN_OFFSET_DETECTED, CONSISTENT_RETURN
}

data class StickReturnAxisResult(
    val baselineMedian: Double,
    val returnMedian: Double,
    val delta: Double
)

data class StickReturnResult(
    val status: StickReturnStatus,
    val sampleCountBaseline: Int,
    val sampleCountReturn: Int,
    val axes: Map<String, StickReturnAxisResult>,
    val explanation: String
)

object StickReturnAnalyzer {
    const val MIN_SAMPLES = 30
    const val MAX_RANGE = 8
    const val MAX_MAD = 2.0
    const val RETURN_DELTA_THRESHOLD = 2.5

    fun analyze(
        baseline: List<DualSenseStickSample>,
        afterRelease: List<DualSenseStickSample>
    ): StickReturnResult {
        if (baseline.size < MIN_SAMPLES || afterRelease.size < MIN_SAMPLES) {
            return result(StickReturnStatus.INSUFFICIENT_DATA, baseline, afterRelease,
                "يلزم جمع 30 عينة على الأقل قبل الحركة وبعد ترك العصا.")
        }
        val allSamples = baseline + afterRelease
        val hasOutOfRangeValue = allSamples.any { sample ->
            sample.leftX !in 0..255 || sample.leftY !in 0..255 ||
                sample.rightX !in 0..255 || sample.rightY !in 0..255
        }
        if (hasOutOfRangeValue) {
            return result(StickReturnStatus.INSUFFICIENT_DATA, baseline, afterRelease,
                "توجد قراءة خارج نطاق العصا الخام (0–255)؛ استُبعدت النتيجة لحماية التشخيص من بيانات غير صالحة.")
        }
        val before = estimates(baseline)
        val after = estimates(afterRelease)
        val baselineStable = before.values.all { it.range <= MAX_RANGE && it.mad <= MAX_MAD }
        val returnStable = after.values.all { it.range <= MAX_RANGE && it.mad <= MAX_MAD }
        val deltas = before.keys.associateWith { key ->
            StickReturnAxisResult(before.getValue(key).median, after.getValue(key).median,
                after.getValue(key).median - before.getValue(key).median)
        }
        val status = when {
            !baselineStable -> StickReturnStatus.UNSTABLE_BASELINE
            !returnStable -> StickReturnStatus.UNSTABLE_RETURN
            deltas.values.any { abs(it.delta) >= RETURN_DELTA_THRESHOLD } ->
                StickReturnStatus.RETURN_OFFSET_DETECTED
            else -> StickReturnStatus.CONSISTENT_RETURN
        }
        val explanation = when (status) {
            StickReturnStatus.UNSTABLE_BASELINE -> "مركز العصا لم يكن ثابتًا قبل الحركة؛ أعد الاختبار."
            StickReturnStatus.UNSTABLE_RETURN -> "القراءات تذبذبت بعد ترك العصا؛ أعد الاختبار."
            StickReturnStatus.RETURN_OFFSET_DETECTED -> "مركز العصا بعد الرجوع اختلف عن خط الأساس؛ كرر الاختبار للتأكد."
            StickReturnStatus.CONSISTENT_RETURN -> "رجعت القراءات إلى مركز قريب من خط الأساس ضمن حد الاختبار."
            StickReturnStatus.INSUFFICIENT_DATA -> "العينات غير كافية."
        }
        return StickReturnResult(status, baseline.size, afterRelease.size, deltas, explanation)
    }

    private data class Estimate(val median: Double, val mad: Double, val range: Int)

    private fun estimates(samples: List<DualSenseStickSample>): Map<String, Estimate> {
        val axes = mapOf(
            "LX" to samples.map { it.leftX }, "LY" to samples.map { it.leftY },
            "RX" to samples.map { it.rightX }, "RY" to samples.map { it.rightY }
        )
        return axes.mapValues { (_, values) ->
            val sorted = values.sorted()
            val median = median(sorted.map { it.toDouble() })
            val mad = median(sorted.map { abs(it - median) }.sorted())
            Estimate(median, mad, sorted.last() - sorted.first())
        }
    }

    private fun median(sorted: List<Double>): Double {
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    private fun result(status: StickReturnStatus, baseline: List<DualSenseStickSample>,
                       after: List<DualSenseStickSample>, explanation: String) =
        StickReturnResult(status, baseline.size, after.size, emptyMap(), explanation)
}
