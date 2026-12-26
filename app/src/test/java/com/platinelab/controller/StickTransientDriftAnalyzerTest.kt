package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickTransientDriftAnalyzerTest {
    private fun capture(offsetWindow: Int? = null, gapWindow: Int? = null): List<DualSenseStickSample> {
        val result = mutableListOf<DualSenseStickSample>()
        var timestamp = 1_000_000_000L
        repeat(6) { window ->
            repeat(20) { index ->
                if (gapWindow == window && index == 10) timestamp += 100_000_000L
                val x = if (offsetWindow == window) 135 else 128
                result += DualSenseStickSample(
                    leftX = x, leftY = 128, rightX = 128, rightY = 128,
                    capturedAtNanos = timestamp
                )
                timestamp += 10_000_000L
            }
            timestamp += 10_000_000L
        }
        return result
    }

    @Test fun detectsShortLivedCenterOffsetPerAxis() {
        val result = StickTransientDriftAnalyzer.analyze(capture(offsetWindow = 3))
        assertNotNull(result)
        assertEquals(TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET, result!!.axes.getValue("LX").status)
        assertEquals(1, result.axes.getValue("LX").outlierWindowCount)
        assertEquals(TransientDriftStatus.NO_TRANSIENT_OFFSET, result.axes.getValue("LY").status)
        assertEquals(TransientDriftStatus.NO_TRANSIENT_OFFSET, result.axes.getValue("RX").status)
    }

    @Test fun stableCenteredCaptureDoesNotCreateTransientOffset() {
        val result = StickTransientDriftAnalyzer.analyze(capture())
        assertNotNull(result)
        assertEquals(TransientDriftStatus.NO_TRANSIENT_OFFSET, result!!.axes.getValue("LX").status)
        assertEquals(0, result.axes.getValue("LX").outlierWindowCount)
    }

    @Test fun excludesWindowsWithLargeHostTimingGaps() {
        val result = StickTransientDriftAnalyzer.analyze(capture(gapWindow = 2))
        assertNotNull(result)
        assertTrue(result!!.axes.getValue("LX").timingExcludedWindowCount >= 1)
        assertEquals(TransientDriftStatus.NO_TRANSIENT_OFFSET, result.axes.getValue("LX").status)
    }

    @Test fun requiresEnoughStableCenterWindows() {
        val few = capture().take(60)
        val result = StickTransientDriftAnalyzer.analyze(few)
        assertNotNull(result)
        assertEquals(TransientDriftStatus.INSUFFICIENT_DATA, result!!.axes.getValue("LX").status)
    }

    @Test fun rejectsCaptureWithTooManyInvalidTimestampIntervals() {
        val invalid = capture().mapIndexed { index, sample ->
            if (index in 20..30) sample.copy(capturedAtNanos = 1_000_000_000L) else sample
        }
        assertEquals(null, StickTransientDriftAnalyzer.analyze(invalid))
    }

    @Test fun largeMovementAwayFromCenterIsNotMisclassifiedAsTransientCenterDrift() {
        val moved = capture(offsetWindow = 3).map { sample ->
            if (sample.leftX == 135) sample.copy(leftX = 160) else sample
        }
        val result = StickTransientDriftAnalyzer.analyze(moved)
        assertNotNull(result)
        assertEquals(TransientDriftStatus.NO_TRANSIENT_OFFSET, result!!.axes.getValue("LX").status)
    }
}
