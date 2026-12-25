package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Test

class StickReturnRepeatabilityAnalyzerTest {
    private fun cycle(lxDelta: Double, status: StickReturnStatus =
        if (kotlin.math.abs(lxDelta) >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD)
            StickReturnStatus.RETURN_OFFSET_DETECTED else StickReturnStatus.CONSISTENT_RETURN
    ): StickReturnResult {
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
            StickReturnAxisResult(128.0, 128.0 + if (axis == "LX") lxDelta else 0.0,
                if (axis == "LX") lxDelta else 0.0)
        }
        return StickReturnResult(status, 600, 600, axes, "test")
    }

    @Test fun requiresThreeValidCycles() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(0.0), cycle(1.0), cycle(0.0, StickReturnStatus.UNSTABLE_RETURN))
        )
        assertEquals(StickReturnRepeatabilityStatus.INSUFFICIENT_CYCLES, result.status)
        assertEquals(2, result.validCycles)
    }

    @Test fun classifiesFourConsistentAndOneIntermittentOffset() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(0.0), cycle(1.0), cycle(4.0), cycle(0.0), cycle(-1.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET, result.status)
        assertEquals(5, result.validCycles)
        assertEquals(1, result.axes.getValue("LX").offsetCycles)
        assertEquals(4.0, result.axes.getValue("LX").maxAbsoluteDelta, 0.001)
    }

    @Test fun classifiesRepeatedOffset() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(3.0), cycle(4.0), cycle(-3.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATED_OFFSET, result.status)
        assertEquals(3, result.axes.getValue("LX").offsetCycles)
    }

    @Test fun classifiesAllConsistentCycles() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(0.0), cycle(1.0), cycle(-1.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATABLE, result.status)
    }
}
