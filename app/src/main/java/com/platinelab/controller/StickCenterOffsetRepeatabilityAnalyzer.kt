package com.platinelab.controller

import kotlin.math.abs

enum class CenterOffsetRepeatabilityStatus {
    INSUFFICIENT_CAPTURES,
    NO_REPEATED_OFFSET,
    ISOLATED_OFFSET,
    DIRECTION_INCONSISTENT,
    REPEATED_OFFSET
}

data class CenterOffsetCapture(
    val captureStartedAtEpochMs: Long,
    val advice: StickCalibrationAdvice
)

data class AxisCenterOffsetRepeatability(
    val captureCount: Int,
    val validCaptureCount: Int,
    val affectedCaptureCount: Int,
    val positiveOffsetCount: Int,
    val negativeOffsetCount: Int,
    val status: CenterOffsetRepeatabilityStatus
)

data class StickCenterOffsetRepeatabilityAdvice(
    val captureCount: Int,
    val axes: Map<String, AxisCenterOffsetRepeatability>,
    val explanation: String
)

/**
 * Evaluates independent stationary center captures independently per axis.
 * A noisy or moving axis does not invalidate stable axes from the same capture.
 * This is read-only evidence, not proof of a hardware fault.
 */
object StickCenterOffsetRepeatabilityAnalyzer {
    private const val MAX_CAPTURES = 5
    private const val MIN_VALID_CAPTURES = 3
    private const val MIN_REPEATED_OFFSETS = 2

    fun analyze(captures: List<CenterOffsetCapture>): StickCenterOffsetRepeatabilityAdvice {
        val distinct = captures
            .filter { it.captureStartedAtEpochMs > 0L }
            .distinctBy { it.captureStartedAtEpochMs }
            .sortedBy { it.captureStartedAtEpochMs }
            .takeLast(MAX_CAPTURES)
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { name ->
            val values = distinct.mapNotNull { capture ->
                val estimate = capture.advice.axis(name) ?: return@mapNotNull null
                val axisIsStable = capture.advice.sampleCount >= StickCalibrationAdvice.MIN_SAMPLES &&
                    capture.advice.confidence.isFinite() &&
                    capture.advice.confidence in 0.0..1.0 &&
                    estimate.isTrustworthyStationaryCaptureAxis()
                estimate.offsetFromNominal.takeIf { axisIsStable }
            }
            val positive = values.count { it >= StickCalibrationAdvice.CENTER_OFFSET_THRESHOLD }
            val negative = values.count { it <= -StickCalibrationAdvice.CENTER_OFFSET_THRESHOLD }
            val affected = positive + negative
            val status = when {
                values.size < MIN_VALID_CAPTURES -> CenterOffsetRepeatabilityStatus.INSUFFICIENT_CAPTURES
                positive > 0 && negative > 0 && affected >= MIN_REPEATED_OFFSETS ->
                    CenterOffsetRepeatabilityStatus.DIRECTION_INCONSISTENT
                maxOf(positive, negative) >= MIN_REPEATED_OFFSETS ->
                    CenterOffsetRepeatabilityStatus.REPEATED_OFFSET
                affected == 1 -> CenterOffsetRepeatabilityStatus.ISOLATED_OFFSET
                else -> CenterOffsetRepeatabilityStatus.NO_REPEATED_OFFSET
            }
            AxisCenterOffsetRepeatability(
                captureCount = distinct.size,
                validCaptureCount = values.size,
                affectedCaptureCount = affected,
                positiveOffsetCount = positive,
                negativeOffsetCount = negative,
                status = status
            )
        }
        return StickCenterOffsetRepeatabilityAdvice(
            captureCount = distinct.size,
            axes = axes,
            explanation = "تُقارن اختبارات ثبات مستقلة لكل محور. يلزم ثلاثة اختبارات صالحة على الأقل؛ تكرار الانحراف مؤشر للمراجعة وليس إثباتًا لعطل المستشعر."
        )
    }

    private fun StickCalibrationAdvice.axis(name: String): AxisCalibrationEstimate? = when (name) {
        "LX" -> leftX
        "LY" -> leftY
        "RX" -> rightX
        "RY" -> rightY
        else -> null
    }
}
