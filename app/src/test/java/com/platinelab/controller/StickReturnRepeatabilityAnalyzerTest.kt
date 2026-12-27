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
        org.junit.Assert.assertTrue(result.explanation.contains("الصالح: 2"))
        org.junit.Assert.assertTrue(result.explanation.contains("المستبعد: 1 من أصل 3"))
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

    @Test fun oppositeDirectionOffsetsAreNotClassifiedAsRepeatedBias() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(4.0), cycle(-4.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET, result.status)
        assertEquals(2, result.axes.getValue("LX").offsetCycles)
        assertEquals(1, result.axes.getValue("LX").positiveOffsetCycles)
        assertEquals(1, result.axes.getValue("LX").negativeOffsetCycles)
    }

    @Test fun offsetsOnDifferentAxesDoNotCountAsRepeatedSameAxisBias() {
        fun multiAxisCycle(offsets: Map<String, Double>): StickReturnResult {
            val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
                val delta = offsets[axis] ?: 0.0
                StickReturnAxisResult(128.0, 128.0 + delta, delta)
            }
            val hasOffset = axes.values.any {
                kotlin.math.abs(it.delta) >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD
            }
            return StickReturnResult(
                if (hasOffset) StickReturnStatus.RETURN_OFFSET_DETECTED
                else StickReturnStatus.CONSISTENT_RETURN,
                600, 600, axes, "test"
            )
        }

        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(
                multiAxisCycle(mapOf("LX" to 4.0)),
                multiAxisCycle(mapOf("LY" to 4.0)),
                multiAxisCycle(emptyMap())
            )
        )

        assertEquals(StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET, result.status)
        assertEquals(1, result.axes.getValue("LX").positiveOffsetCycles)
        assertEquals(1, result.axes.getValue("LY").positiveOffsetCycles)
        assertEquals(2, result.offsetCycles)
    }

    @Test fun repeatedBiasIsDetectedIndependentlyPerAxisAndDirection() {
        fun multiAxisCycle(offsets: Map<String, Double>): StickReturnResult {
            val axes = listOf("LX", "LY", "RX", "RY").associateWith { axis ->
                val delta = offsets[axis] ?: 0.0
                StickReturnAxisResult(128.0, 128.0 + delta, delta)
            }
            val hasOffset = axes.values.any {
                kotlin.math.abs(it.delta) >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD
            }
            return StickReturnResult(
                if (hasOffset) StickReturnStatus.RETURN_OFFSET_DETECTED
                else StickReturnStatus.CONSISTENT_RETURN,
                600, 600, axes, "test"
            )
        }

        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(
                multiAxisCycle(mapOf("LX" to 4.0)),
                multiAxisCycle(mapOf("LX" to 4.0, "LY" to -4.0)),
                multiAxisCycle(mapOf("LY" to -4.0))
            )
        )

        assertEquals(StickReturnRepeatabilityStatus.REPEATED_OFFSET, result.status)
        assertEquals(2, result.axes.getValue("LX").positiveOffsetCycles)
        assertEquals(0, result.axes.getValue("LX").negativeOffsetCycles)
        assertEquals(0, result.axes.getValue("LY").positiveOffsetCycles)
        assertEquals(2, result.axes.getValue("LY").negativeOffsetCycles)
        assertEquals(3, result.offsetCycles)
    }

    @Test fun sameDirectionOffsetsAreClassifiedAsRepeatedBias() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(4.0), cycle(4.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATED_OFFSET, result.status)
        assertEquals(2, result.axes.getValue("LX").positiveOffsetCycles)
    }

    @Test fun multipleAxesInOneCycleDoNotFakeRepeatedOffset() {
        val axes = mapOf(
            "LX" to 4.0, "LY" to 4.0, "RX" to -4.0, "RY" to 0.0
        ).mapValues { (_, delta) ->
            StickReturnAxisResult(128.0, 128.0 + delta, delta)
        }
        val affected = StickReturnResult(StickReturnStatus.RETURN_OFFSET_DETECTED, 600, 600, axes, "test")
        val stableAxes = axes.mapValues { (_, axis) ->
            StickReturnAxisResult(128.0, 128.0, 0.0)
        }
        val stable = StickReturnResult(StickReturnStatus.CONSISTENT_RETURN, 600, 600, stableAxes, "test")
        val result = StickReturnRepeatabilityAnalyzer.analyze(listOf(affected, stable, stable))
        assertEquals(StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET, result.status)
        assertEquals(1, result.offsetCycles)
        assertEquals(1, result.axes.getValue("LX").offsetCycles)
        assertEquals(1, result.axes.getValue("LY").offsetCycles)
        assertEquals(1, result.axes.getValue("RX").offsetCycles)
    }

    @Test fun rejectsIncompleteOrNonFiniteCapturesBeforeCountingCycles() {
        val tooFewSamples = cycle(0.0).copy(sampleCountBaseline = StickReturnAnalyzer.MIN_SAMPLES - 1)
        val missingAxis = cycle(0.0).copy(axes = cycle(0.0).axes - "RY")
        val nonFiniteAxis = cycle(0.0).copy(
            axes = cycle(0.0).axes + ("LX" to StickReturnAxisResult(128.0, 128.0, Double.NaN))
        )
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(tooFewSamples, missingAxis, nonFiniteAxis, cycle(0.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.INSUFFICIENT_CYCLES, result.status)
        assertEquals(2, result.validCycles)
    }


    @Test fun rejectsCaptureWhenDeltaDoesNotMatchRecordedMedians() {
        val inconsistent = cycle(0.0).copy(
            axes = cycle(0.0).axes + ("LX" to StickReturnAxisResult(128.0, 128.0, 5.0))
        )
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(inconsistent, cycle(0.0), cycle(0.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATABLE, result.status)
        assertEquals(3, result.validCycles)
    }

    @Test fun rejectsCaptureWhoseStatusContradictsItsAxisMeasurements() {
        val inconsistent = cycle(4.0).copy(status = StickReturnStatus.CONSISTENT_RETURN)
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(inconsistent, cycle(0.0), cycle(0.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATABLE, result.status)
        assertEquals(3, result.validCycles)
    }

    @Test fun offsetExactlyAtThresholdCountsAsAffectedCycle() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(2.5), cycle(0.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET, result.status)
        assertEquals(1, result.offsetCycles)
        assertEquals(1, result.axes.getValue("LX").offsetCycles)
    }

    @Test fun offsetJustBelowThresholdDoesNotCountAsAffectedCycle() {
        val result = StickReturnRepeatabilityAnalyzer.analyze(
            listOf(cycle(2.499), cycle(0.0), cycle(0.0))
        )
        assertEquals(StickReturnRepeatabilityStatus.REPEATABLE, result.status)
        assertEquals(0, result.offsetCycles)
        assertEquals(0, result.axes.getValue("LX").offsetCycles)
    }

}
