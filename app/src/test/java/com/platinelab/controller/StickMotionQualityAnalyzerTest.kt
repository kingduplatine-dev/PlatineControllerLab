package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickMotionQualityAnalyzerTest {
    private fun samples(values: List<Int>) = values.map {
        DualSenseStickSample(it, it, it, it)
    }

    @Test fun requiresAtLeastSixtySamples() {
        assertNull(StickMotionQualityAnalyzer.analyze(samples((0..58).toList())))
    }

    @Test fun reportsNoMovementForStationaryCapture() {
        val result = StickMotionQualityAnalyzer.analyze(samples(List(100) { 128 }))
        assertNotNull(result)
        assertEquals(StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT, result!!.status)
        assertEquals(0.0, result.leftX.medianStep, 0.0)
    }

    @Test fun regularRampDoesNotCreateSpikeWarnings() {
        val result = StickMotionQualityAnalyzer.analyze(samples((60..159).toList()))
        assertNotNull(result)
        assertEquals(StickTransitionStatus.REGULAR_TRANSITIONS, result!!.status)
        assertEquals(0, result.leftX.spikeCount)
        assertEquals(1.0, result.leftX.medianStep, 0.0)
    }

    @Test fun repeatedAbruptChangesAreFlaggedAsIrregular() {
        val values = MutableList(120) { 100 }
        for (i in 10 until 110 step 10) {
            values[i] = 150
            if (i + 1 < values.size) values[i + 1] = 100
        }
        val result = StickMotionQualityAnalyzer.analyze(samples(values))
        assertNotNull(result)
        assertEquals(StickTransitionStatus.IRREGULAR_TRANSITIONS, result!!.status)
        assertTrue(result.leftX.spikeCount >= 3)
    }

    @Test fun reportsMetricsPerAxisIndependently() {
        val data = (0 until 100).map { i ->
            DualSenseStickSample(
                leftX = 80 + i,
                leftY = 128,
                rightX = 128,
                rightY = 128
            )
        }
        val result = StickMotionQualityAnalyzer.analyze(data)
        assertNotNull(result)
        assertEquals(1.0, result!!.leftX.medianStep, 0.0)
        assertEquals(0.0, result.leftY.medianStep, 0.0)
        assertEquals(0.0, result.rightX.p95Step, 0.0)
    }
    @Test fun reportsHostSamplingIntervalsWhenTimestampsAreAvailable() {
        val timed = (0 until 100).map { i ->
            DualSenseStickSample(
                leftX = 80 + i,
                leftY = 128,
                rightX = 128,
                rightY = 128,
                capturedAtNanos = (i + 1) * 10_000_000L
            )
        }
        val result = StickMotionQualityAnalyzer.analyze(timed)
        assertNotNull(result)
        assertNotNull(result!!.sampleTiming)
        assertEquals(99, result.sampleTiming!!.intervalCount)
        assertEquals(10.0, result.sampleTiming.medianIntervalMs, 0.0)
        assertEquals(10.0, result.sampleTiming.p95IntervalMs, 0.0)
    }

    @Test fun detectsLongHostSideReportGapsRelativeToCaptureCadence() {
        val timed = (0 until 100).map { i ->
            val elapsedMs = if (i < 50) i * 10L else 500L + (i - 50) * 10L + 80L
            DualSenseStickSample(128, 128, 128, 128, elapsedMs * 1_000_000L)
        }
        val result = StickMotionQualityAnalyzer.analyze(timed)
        assertNotNull(result)
        val timing = result!!.sampleTiming!!
        assertTrue(timing.longGapCount >= 1)
        assertTrue(timing.maxIntervalMs >= 80.0)
        assertEquals(0, timing.invalidIntervalCount)
    }

    @Test fun countsInvalidHostTimestampsWithoutTreatingThemAsLongGaps() {
        val timed = (0 until 100).map { i ->
            val timestamp = if (i == 30) 0L else (i + if (i > 30) 1 else 0) * 10_000_000L
            DualSenseStickSample(128, 128, 128, 128, timestamp)
        }
        val result = StickMotionQualityAnalyzer.analyze(timed)
        assertNotNull(result)
        val timing = result!!.sampleTiming!!
        assertEquals(2, timing.invalidIntervalCount)
        assertEquals(0, timing.longGapCount)
    }

    @Test fun omitsTimingWhenSamplesHaveNoMonotonicTimestamps() {
        val result = StickMotionQualityAnalyzer.analyze(samples((0..99).toList()))
        assertNotNull(result)
        assertEquals(null, result!!.sampleTiming)
    }
}
