package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickReturnAnalyzerTest {
    private fun samples(lx: Int = 128, ly: Int = 128, count: Int = 120) =
        List(count) { DualSenseStickSample(lx, ly, 128, 128) }

    @Test fun requiresEnoughSamplesInBothPhases() {
        val result = StickReturnAnalyzer.analyze(samples(count = 29), samples())
        assertEquals(StickReturnStatus.INSUFFICIENT_DATA, result.status)
    }

    @Test fun recognizesConsistentReturn() {
        val result = StickReturnAnalyzer.analyze(samples(), samples(lx = 129, ly = 127))
        assertEquals(StickReturnStatus.CONSISTENT_RETURN, result.status)
        assertEquals(1.0, result.axes.getValue("LX").delta, 0.001)
    }

    @Test fun detectsReturnCenterDifference() {
        val result = StickReturnAnalyzer.analyze(samples(), samples(lx = 132))
        assertEquals(StickReturnStatus.RETURN_OFFSET_DETECTED, result.status)
        assertEquals(4.0, result.axes.getValue("LX").delta, 0.001)
        assertTrue(result.explanation.contains("اختلف"))
    }

    @Test fun offsetExactlyAtThresholdIsDetectedForEachAxis() {
        val baseline = samples()
        val returned = List(120) { index ->
            val halfStep = if (index < 60) 130 else 131
            DualSenseStickSample(halfStep, 128, 128, 128)
        }
        val result = StickReturnAnalyzer.analyze(baseline, returned)

        assertEquals(StickReturnStatus.RETURN_OFFSET_DETECTED, result.status)
        assertEquals(2.5, result.axes.getValue("LX").delta, 0.001)
        assertEquals(0.0, result.axes.getValue("LY").delta, 0.001)
        assertEquals(0.0, result.axes.getValue("RX").delta, 0.001)
        assertEquals(0.0, result.axes.getValue("RY").delta, 0.001)
    }

    @Test fun detectsReturnOffsetIndependentlyOnEveryAxis() {
        val axisCases = listOf(
            "LX" to DualSenseStickSample(132, 128, 128, 128),
            "LY" to DualSenseStickSample(128, 132, 128, 128),
            "RX" to DualSenseStickSample(128, 128, 132, 128),
            "RY" to DualSenseStickSample(128, 128, 128, 132)
        )

        axisCases.forEach { (axis, returnedSample) ->
            val returned = List(120) { returnedSample }
            val result = StickReturnAnalyzer.analyze(samples(), returned)

            assertEquals(StickReturnStatus.RETURN_OFFSET_DETECTED, result.status)
            assertTrue(result.axes.getValue(axis).delta >= StickReturnAnalyzer.RETURN_DELTA_THRESHOLD)
            result.axes.filterKeys { it != axis }.values.forEach { other ->
                assertEquals(0.0, other.delta, 0.001)
            }
        }
    }

    @Test fun offsetBelowThresholdRemainsConsistent() {
        val result = StickReturnAnalyzer.analyze(samples(), samples(lx = 130))

        assertEquals(StickReturnStatus.CONSISTENT_RETURN, result.status)
        assertEquals(2.0, result.axes.getValue("LX").delta, 0.001)
    }


    @Test fun acceptsRangeExactlyAtStabilityLimitInBothPhases() {
        val baseline = List(120) { index ->
            val value = when (index) { 0 -> 124; 1 -> 132; else -> 128 }
            DualSenseStickSample(value, 128, 128, 128)
        }
        val returned = List(120) { index ->
            val value = when (index) { 0 -> 124; 1 -> 132; else -> 128 }
            DualSenseStickSample(value, 128, 128, 128)
        }

        val result = StickReturnAnalyzer.analyze(baseline, returned)

        assertEquals(StickReturnStatus.CONSISTENT_RETURN, result.status)
    }

    @Test fun rejectsRangeAboveStabilityLimitInEitherPhase() {
        val unstable = List(120) { index ->
            val value = when (index) { 0 -> 123; 1 -> 132; else -> 128 }
            DualSenseStickSample(value, 128, 128, 128)
        }

        assertEquals(
            StickReturnStatus.UNSTABLE_BASELINE,
            StickReturnAnalyzer.analyze(unstable, samples()).status
        )
        assertEquals(
            StickReturnStatus.UNSTABLE_RETURN,
            StickReturnAnalyzer.analyze(samples(), unstable).status
        )
    }

    @Test fun acceptsMadExactlyAtStabilityLimitInBothPhases() {
        val stableBoundary = List(120) { index ->
            DualSenseStickSample(if (index < 60) 126 else 130, 128, 128, 128)
        }

        val result = StickReturnAnalyzer.analyze(stableBoundary, stableBoundary)

        assertEquals(StickReturnStatus.CONSISTENT_RETURN, result.status)
    }

    @Test fun rejectsMadAboveStabilityLimitInEitherPhase() {
        val unstable = List(120) { index ->
            DualSenseStickSample(if (index < 60) 126 else 131, 128, 128, 128)
        }

        assertEquals(
            StickReturnStatus.UNSTABLE_BASELINE,
            StickReturnAnalyzer.analyze(unstable, samples()).status
        )
        assertEquals(
            StickReturnStatus.UNSTABLE_RETURN,
            StickReturnAnalyzer.analyze(samples(), unstable).status
        )
    }

    @Test fun rejectsOutOfRangeValuesOnEveryAxisInBothPhases() {
        val invalidSamples = listOf(
            DualSenseStickSample(256, 128, 128, 128),
            DualSenseStickSample(128, -1, 128, 128),
            DualSenseStickSample(128, 128, 256, 128),
            DualSenseStickSample(128, 128, 128, -1)
        )

        invalidSamples.forEach { invalid ->
            val invalidBaseline = samples().toMutableList().also { it[0] = invalid }
            val baselineResult = StickReturnAnalyzer.analyze(invalidBaseline, samples())
            assertEquals(StickReturnStatus.INSUFFICIENT_DATA, baselineResult.status)
            assertTrue(baselineResult.axes.isEmpty())
            assertEquals(120, baselineResult.sampleCountBaseline)
            assertEquals(120, baselineResult.sampleCountReturn)

            val invalidReturn = samples().toMutableList().also { it[0] = invalid }
            val returnResult = StickReturnAnalyzer.analyze(samples(), invalidReturn)
            assertEquals(StickReturnStatus.INSUFFICIENT_DATA, returnResult.status)
            assertTrue(returnResult.axes.isEmpty())
            assertEquals(120, returnResult.sampleCountBaseline)
            assertEquals(120, returnResult.sampleCountReturn)
        }
    }

    @Test fun rejectsSamplesOutsideRawByteRange() {
        val invalidBaseline = samples().toMutableList().also {
            it[0] = DualSenseStickSample(256, 128, 128, 128)
        }
        val invalidReturn = samples().toMutableList().also {
            it[0] = DualSenseStickSample(128, -1, 128, 128)
        }

        assertEquals(
            StickReturnStatus.INSUFFICIENT_DATA,
            StickReturnAnalyzer.analyze(invalidBaseline, samples()).status
        )
        val returnedResult = StickReturnAnalyzer.analyze(samples(), invalidReturn)
        assertEquals(StickReturnStatus.INSUFFICIENT_DATA, returnedResult.status)
        assertTrue(returnedResult.explanation.contains("0–255"))
    }

    @Test fun rejectsUnstableBaseline() {
        val baseline = samples().toMutableList()
        baseline[0] = DualSenseStickSample(100, 128, 128, 128)
        val result = StickReturnAnalyzer.analyze(baseline, samples())
        assertEquals(StickReturnStatus.UNSTABLE_BASELINE, result.status)
    }

    @Test fun rejectsUnstableReturn() {
        val returned = samples().toMutableList()
        for (i in returned.indices step 2) returned[i] = DualSenseStickSample(120, 128, 128, 128)
        val result = StickReturnAnalyzer.analyze(samples(), returned)
        assertEquals(StickReturnStatus.UNSTABLE_RETURN, result.status)
    }

    @Test fun comparesReturnAgainstCapturedBaselineNotNominalCenter() {
        val shiftedBaseline = samples(lx = 140, ly = 116)
        val sameShiftAfterRelease = samples(lx = 140, ly = 116)

        val result = StickReturnAnalyzer.analyze(shiftedBaseline, sameShiftAfterRelease)

        assertEquals(StickReturnStatus.CONSISTENT_RETURN, result.status)
        assertEquals(0.0, result.axes.getValue("LX").delta, 0.001)
        assertEquals(0.0, result.axes.getValue("LY").delta, 0.001)
        assertEquals(128.0, result.axes.getValue("RX").baselineMedian, 0.001)
        assertEquals(128.0, result.axes.getValue("RY").returnMedian, 0.001)
    }

    @Test fun detectsNegativeReturnOffsetAtThresholdIndependentlyOnEveryAxis() {
        val axisCases = listOf(
            "LX" to DualSenseStickSample(125, 128, 128, 128),
            "LY" to DualSenseStickSample(128, 125, 128, 128),
            "RX" to DualSenseStickSample(128, 128, 125, 128),
            "RY" to DualSenseStickSample(128, 128, 128, 125)
        )

        axisCases.forEach { (axis, lowerSample) ->
            val returned = List(120) { index ->
                if (index < 60) lowerSample else when (axis) {
                    "LX" -> lowerSample.copy(leftX = 126)
                    "LY" -> lowerSample.copy(leftY = 126)
                    "RX" -> lowerSample.copy(rightX = 126)
                    else -> lowerSample.copy(rightY = 126)
                }
            }
            val result = StickReturnAnalyzer.analyze(samples(), returned)

            assertEquals(StickReturnStatus.RETURN_OFFSET_DETECTED, result.status)
            assertEquals(-2.5, result.axes.getValue(axis).delta, 0.001)
            result.axes.filterKeys { it != axis }.values.forEach { other ->
                assertEquals(0.0, other.delta, 0.001)
            }
        }
    }

    @Test fun rejectsReturnOffsetWhenReturnWindowIsUnstableEvenIfMedianIsShifted() {
        val unstableReturn = List(120) { index ->
            val lx = when {
                index < 60 -> 132
                index % 2 == 0 -> 120
                else -> 144
            }
            DualSenseStickSample(lx, 128, 128, 128)
        }

        val result = StickReturnAnalyzer.analyze(samples(), unstableReturn)

        assertEquals(StickReturnStatus.UNSTABLE_RETURN, result.status)
        assertEquals(4.0, result.axes.getValue("LX").delta, 0.001)
        assertTrue(result.explanation.contains("تذبذبت"))
    }

    @Test fun rejectsBaselineInstabilityBeforeConsideringReturnOffset() {
        val unstableBaseline = List(120) { index ->
            val lx = if (index % 2 == 0) 120 else 136
            DualSenseStickSample(lx, 128, 128, 128)
        }
        val shiftedReturn = samples(lx = 140)

        val result = StickReturnAnalyzer.analyze(unstableBaseline, shiftedReturn)

        assertEquals(StickReturnStatus.UNSTABLE_BASELINE, result.status)
        assertTrue(result.explanation.contains("قبل الحركة"))
    }
}
