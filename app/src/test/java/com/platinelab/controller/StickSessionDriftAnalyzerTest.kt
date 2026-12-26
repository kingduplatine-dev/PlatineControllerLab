package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StickSessionDriftAnalyzerTest {
    private fun samples(endOffset: Int = 0): List<DualSenseStickSample> =
        (0 until 300).map { i ->
            DualSenseStickSample(
                leftX = if (i >= 240) 128 + endOffset else 128,
                leftY = 128, rightX = 128, rightY = 128,
                capturedAtNanos = 1_000_000_000L + i * 25_000_000L
            )
        }

    @Test fun detectsCenterShiftBetweenBeginningAndEnd() {
        val result = StickSessionDriftAnalyzer.analyze(samples(5))
        assertNotNull(result)
        assertEquals(SessionDriftStatus.POSSIBLE_SESSION_SHIFT, result!!.axes.getValue("LX").status)
        assertEquals(5.0, result.axes.getValue("LX").delta, 0.0)
        assertEquals(SessionDriftStatus.NO_SESSION_SHIFT, result.axes.getValue("LY").status)
    }

    @Test fun classifiesEndOnlyShortLivedShiftAsTransientNotPersistent() {
        val moved = samples().mapIndexed { index, sample ->
            if (index in 270..299) sample.copy(leftX = 134) else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(moved)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT, result!!.axes.getValue("LX").status)
    }

    @Test fun noisyFinalWindowDoesNotProducePersistentOrTransientShift() {
        val noisy = samples(endOffset = 5).mapIndexed { index, sample ->
            if (index in 240..269) {
                sample.copy(leftX = if (index % 2 == 0) 118 else 138)
            } else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(noisy)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
    }

    @Test fun noisyStartingWindowCannotCreateFalseSessionDrift() {
        val noisy = samples(endOffset = 5).mapIndexed { index, sample ->
            if (index in 0..59) {
                sample.copy(leftX = if (index % 2 == 0) 118 else 138)
            } else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(noisy)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
    }

    @Test fun noisySecondFinalSubwindowCannotCreateTransientShift() {
        val noisy = samples(endOffset = 5).mapIndexed { index, sample ->
            if (index in 270..299) {
                sample.copy(leftX = if (index % 2 == 0) 118 else 138)
            } else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(noisy)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
    }

    @Test fun noisyAxisDoesNotInvalidateStableOtherAxis() {
        val noisy = samples(endOffset = 5).mapIndexed { index, sample ->
            if (index in 240..269) {
                sample.copy(leftX = if (index % 2 == 0) 118 else 138)
            } else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(noisy)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
        assertEquals(SessionDriftStatus.NO_SESSION_SHIFT, result.axes.getValue("LY").status)
    }

    @Test fun stableCaptureHasNoSessionShift() {
        val result = StickSessionDriftAnalyzer.analyze(samples())
        assertNotNull(result)
        assertEquals(SessionDriftStatus.NO_SESSION_SHIFT, result!!.axes.getValue("LX").status)
    }

    @Test fun rejectsShortCapture() {
        assertNull(StickSessionDriftAnalyzer.analyze(samples().take(50)))
    }

    @Test fun rejectsInvalidTimestampSequence() {
        val broken = samples().mapIndexed { index, sample ->
            if (index in 140..165) sample.copy(capturedAtNanos = 1L) else sample
        }
        assertNull(StickSessionDriftAnalyzer.analyze(broken))
    }

    @Test fun rejectsSingleOutOfOrderTimestampInsteadOfSortingIt() {
        val orderedWrong = samples().toMutableList()
        val first = orderedWrong[150]
        orderedWrong[150] = orderedWrong[151]
        orderedWrong[151] = first
        assertNull(StickSessionDriftAnalyzer.analyze(orderedWrong))
    }

    @Test fun rejectsDuplicateTimestamp() {
        val duplicate = samples().toMutableList()
        duplicate[151] = duplicate[151].copy(capturedAtNanos = duplicate[150].capturedAtNanos)
        assertNull(StickSessionDriftAnalyzer.analyze(duplicate))
    }

    @Test fun doesNotTreatLargeMovementAsCenterShift() {
        val moved = samples().mapIndexed { index, sample ->
            if (index in 240..299) sample.copy(leftX = 180) else sample
        }
        val result = StickSessionDriftAnalyzer.analyze(moved)
        assertNotNull(result)
        assertEquals(SessionDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
    }
}
