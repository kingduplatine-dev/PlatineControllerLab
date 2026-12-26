package com.platinelab.controller

enum class TransientDriftRepeatabilityStatus {
    INSUFFICIENT_CAPTURES,
    NO_REPEATED_OFFSET,
    ISOLATED_OFFSET,
    REPEATED_OFFSET
}

data class TransientDriftCapture(
    val captureStartedAtEpochMs: Long,
    val advice: StickTransientDriftAdvice
)

data class AxisTransientDriftRepeatability(
    val captureCount: Int,
    val affectedCaptureCount: Int,
    val status: TransientDriftRepeatabilityStatus
)

data class StickTransientDriftRepeatabilityAdvice(
    val captureCount: Int,
    val axes: Map<String, AxisTransientDriftRepeatability>,
    val explanation: String
)

/**
 * Compares independent, completed captures. It identifies recurrence on the
 * same axis; it does not claim a hardware defect or infer controller latency.
 */
object StickTransientDriftRepeatabilityAnalyzer {
    private const val MAX_CAPTURES = 5
    private const val MIN_CAPTURES = 3
    private const val MIN_REPEATED_CAPTURES = 2

    fun analyze(captures: List<TransientDriftCapture>): StickTransientDriftRepeatabilityAdvice {
        val distinct = captures
            .filter { it.captureStartedAtEpochMs > 0L }
            .distinctBy { it.captureStartedAtEpochMs }
            .sortedBy { it.captureStartedAtEpochMs }
            .takeLast(MAX_CAPTURES)
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
            val affected = distinct.count {
                it.advice.axes[axis]?.status == TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET
            }
            val status = when {
                distinct.size < MIN_CAPTURES -> TransientDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES
                affected >= MIN_REPEATED_CAPTURES -> TransientDriftRepeatabilityStatus.REPEATED_OFFSET
                affected == 1 -> TransientDriftRepeatabilityStatus.ISOLATED_OFFSET
                else -> TransientDriftRepeatabilityStatus.NO_REPEATED_OFFSET
            }
            axis to AxisTransientDriftRepeatability(distinct.size, affected, status)
        }
        return StickTransientDriftRepeatabilityAdvice(
            distinct.size,
            axes,
            "المقارنة تعتمد على اختبارات مستقلة مكتملة. تكرار المؤشر على المحور نفسه يستحق مراجعة إضافية، لكنه لا يثبت وحده تلف المستشعر. يلزم ثلاثة اختبارات صالحة على الأقل."
        )
    }
}
