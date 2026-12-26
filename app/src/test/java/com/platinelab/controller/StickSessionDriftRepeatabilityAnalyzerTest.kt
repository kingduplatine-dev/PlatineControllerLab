package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Test

class StickSessionDriftRepeatabilityAnalyzerTest {
    private fun advice(status: SessionDriftStatus): StickSessionDriftAdvice {
        val axes = listOf("LX", "LY", "RX", "RY").associateWith {
            AxisSessionDrift(127.0, if (status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT) 132.0 else 127.0,
                if (status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT) 5.0 else 0.0, 80, status)
        }
        return StickSessionDriftAdvice(8_000L, 300, 0, 0, axes, "test")
    }

    private fun capture(id: Long, status: SessionDriftStatus) =
        SessionDriftCapture(id, advice(status))

    @Test fun requiresThreeValidIndependentCapturesPerAxis() {
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            capture(2, SessionDriftStatus.NO_SESSION_SHIFT),
            capture(3, SessionDriftStatus.INSUFFICIENT_DATA)
        ))
        assertEquals(SessionDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES,
            result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").validCaptureCount)
    }

    @Test fun detectsRepeatedShiftOnSameAxis() {
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            capture(2, SessionDriftStatus.NO_SESSION_SHIFT),
            capture(3, SessionDriftStatus.POSSIBLE_SESSION_SHIFT)
        ))
        assertEquals(SessionDriftRepeatabilityStatus.REPEATED_SHIFT,
            result.axes.getValue("LX").status)
        assertEquals(2, result.axes.getValue("LX").affectedCaptureCount)
    }

    @Test fun transientShiftIsValidEvidenceButNotCountedAsPersistentDrift() {
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT),
            capture(2, SessionDriftStatus.NO_SESSION_SHIFT),
            capture(3, SessionDriftStatus.NO_SESSION_SHIFT)
        ))
        assertEquals(3, result.axes.getValue("LX").validCaptureCount)
        assertEquals(0, result.axes.getValue("LX").affectedCaptureCount)
        assertEquals(SessionDriftRepeatabilityStatus.NO_REPEATED_SHIFT, result.axes.getValue("LX").status)
    }

    @Test fun identifiesOneOffShiftAsIsolated() {
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            capture(2, SessionDriftStatus.NO_SESSION_SHIFT),
            capture(3, SessionDriftStatus.NO_SESSION_SHIFT)
        ))
        assertEquals(SessionDriftRepeatabilityStatus.ISOLATED_SHIFT,
            result.axes.getValue("LX").status)
    }

    @Test fun opposingShiftDirectionsAreNotReportedAsRepeatedDrift() {
        val opposite = advice(SessionDriftStatus.POSSIBLE_SESSION_SHIFT).let { original ->
            original.copy(axes = original.axes.toMutableMap().apply {
                put("LX", original.axes.getValue("LX").copy(startMedian = 132.0, endMedian = 127.0, delta = -5.0))
            })
        }
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            SessionDriftCapture(2, opposite),
            capture(3, SessionDriftStatus.NO_SESSION_SHIFT)
        ))
        assertEquals(SessionDriftRepeatabilityStatus.DIRECTION_INCONSISTENT,
            result.axes.getValue("LX").status)
    }

    @Test fun ignoresDuplicateCaptureIds() {
        val result = StickSessionDriftRepeatabilityAnalyzer.analyze(listOf(
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            capture(1, SessionDriftStatus.POSSIBLE_SESSION_SHIFT),
            capture(2, SessionDriftStatus.NO_SESSION_SHIFT)
        ))
        assertEquals(2, result.captureCount)
        assertEquals(SessionDriftRepeatabilityStatus.INSUFFICIENT_CAPTURES,
            result.axes.getValue("LX").status)
    }
}
