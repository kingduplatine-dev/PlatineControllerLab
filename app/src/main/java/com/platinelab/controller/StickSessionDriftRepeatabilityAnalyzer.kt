package com.platinelab.controller

enum class SessionDriftRepeatabilityStatus {
    INSUFFICIENT_CAPTURES,
    NO_REPEATED_SHIFT,
    ISOLATED_SHIFT,
    DIRECTION_INCONSISTENT,
    REPEATED_SHIFT
}

data class SessionDriftCapture(
    val captureStartedAtEpochMs: Long,
    val advice: StickSessionDriftAdvice
)

data class AxisSessionDriftRepeatability(
    val captureCount: Int,
    val validCaptureCount: Int,
    val affectedCaptureCount: Int,
    val status: SessionDriftRepeatabilityStatus
)

data class StickSessionDriftRepeatabilityAdvice(
    val captureCount: Int,
    val axes: Map<String, AxisSessionDriftRepeatability>,
    val explanation: String
)

/** Compares independent session captures per axis; it never changes calibration. */
object StickSessionDriftRepeatabilityAnalyzer {
    private const val MAX_CAPTURES = 5
    private const val MIN_VALID_CAPTURES = 3
    private const val MIN_REPEATED_CAPTURES = 2

    fun analyze(captures: List<SessionDriftCapture>): StickSessionDriftRepeatabilityAdvice {
        val distinct = captures
            .filter { it.captureStartedAtEpochMs > 0L }
            .distinctBy { it.captureStartedAtEpochMs }
            .sortedBy { it.captureStartedAtEpochMs }
            .takeLast(MAX_CAPTURES)
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
            val valid = distinct.count {
                val status = it.advice.axes[axis]?.status
                status == SessionDriftStatus.NO_SESSION_SHIFT ||
                    status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT ||
                    status == SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT
            }
            val affected = distinct.count {
                it.advice.axes[axis]?.status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT
            }
            val positiveAffected = distinct.count {
                val item = it.advice.axes[axis]
                item?.status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT && item.delta > 0.0
            }
            val negativeAffected = distinct.count {
                val item = it.advice.axes[axis]
                item?.status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT && item.delta < 0.0
            }
            val status = when {
                valid < MIN_VALID_CAPTURES -> SessionDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES
                positiveAffected > 0 && negativeAffected > 0 ->
                    SessionDriftRepeatabilityStatus.DIRECTION_INCONSISTENT
                affected >= MIN_REPEATED_CAPTURES -> SessionDriftRepeatabilityStatus.REPEATED_SHIFT
                affected == 1 -> SessionDriftRepeatabilityStatus.ISOLATED_SHIFT
                else -> SessionDriftRepeatabilityStatus.NO_REPEATED_SHIFT
            }
            AxisSessionDriftRepeatability(distinct.size, valid, affected, status)
        }
        return StickSessionDriftRepeatabilityAdvice(
            distinct.size,
            axes,
            "تُقارن اختبارات جلسات مستقلة لكل محور. يلزم ثلاثة اختبارات صالحة على الأقل؛ تكرار التغير يستدعي المراجعة ولا يثبت تلف المستشعر. لا تُجرى أي معايرة تلقائية."
        )
    }
}
