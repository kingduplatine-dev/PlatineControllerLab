package com.platinelab.controller

/** Keeps guided movement captures separate from stationary center evidence. */
object StickDiagnosticCapturePolicy {
    const val CENTER_CAPTURE_DURATION_MS = 5_000L

    fun shouldStoreCenterAdvice(
        isMotionCapture: Boolean,
        elapsedMs: Long,
        hasAdvice: Boolean
    ): Boolean = !isMotionCapture &&
        elapsedMs >= CENTER_CAPTURE_DURATION_MS &&
        hasAdvice
}
