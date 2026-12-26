package com.platinelab.controller

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StickDiagnosticCapturePolicyTest {
    @Test fun acceptsCompletedStationaryCenterCapture() {
        assertTrue(StickDiagnosticCapturePolicy.shouldStoreCenterAdvice(
            isMotionCapture = false, elapsedMs = 5_000L, hasAdvice = true
        ))
    }

    @Test fun rejectsMotionCaptureEvenAfterEightSeconds() {
        assertFalse(StickDiagnosticCapturePolicy.shouldStoreCenterAdvice(
            isMotionCapture = true, elapsedMs = 8_000L, hasAdvice = true
        ))
    }

    @Test fun rejectsIncompleteCenterCapture() {
        assertFalse(StickDiagnosticCapturePolicy.shouldStoreCenterAdvice(
            isMotionCapture = false, elapsedMs = 4_999L, hasAdvice = true
        ))
    }

    @Test fun rejectsCaptureWithoutAdvice() {
        assertFalse(StickDiagnosticCapturePolicy.shouldStoreCenterAdvice(
            isMotionCapture = false, elapsedMs = 5_000L, hasAdvice = false
        ))
    }
}
