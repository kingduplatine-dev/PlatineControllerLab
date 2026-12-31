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
            val elapsedMs = if (i < 50) (i + 1) * 10L else 500L + (i - 49) * 10L + 80L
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
            val timestamp = if (i == 30) 0L else (i + 1) * 10_000_000L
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


    private fun timedMovement(values: List<Int>, intervalMs: Long = 10L): List<DualSenseStickSample> =
        values.mapIndexed { index, value ->
            DualSenseStickSample(
                leftX = value, leftY = 128, rightX = 128, rightY = 128,
                capturedAtNanos = (index + 1) * intervalMs * 1_000_000L
            )
        }

    @Test fun movementProtocolClassifiesStationaryAndKeepsAxesIndependent() {
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(timedMovement(List(100) { 128 }))
        assertNotNull(result)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.STATIONARY, result!!.axes.getValue("LX").band)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.STATIONARY, result.axes.getValue("RY").band)
        assertEquals(0.0, result.axes.getValue("LX").medianUnitsPerSecond, 0.0)
        assertEquals(99, result.timedIntervalCount)
    }

    @Test fun movementProtocolSeparatesSlowAndFasterObservedMovementRates() {
        val slow = timedMovement((0 until 100).map { 100 + it }, intervalMs = 100L)
        val faster = timedMovement((0 until 100).map { 20 + it * 2 }, intervalMs = 20L)
        val slowResult = StickMotionQualityAnalyzer.analyzeMovementProtocol(slow)!!
        val fastResult = StickMotionQualityAnalyzer.analyzeMovementProtocol(faster)!!
        assertEquals(StickMotionQualityAnalyzer.MovementBand.SLOW, slowResult.axes.getValue("LX").band)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.MODERATE, fastResult.axes.getValue("LX").band)
        assertEquals(0.0, slowResult.axes.getValue("LY").medianUnitsPerSecond, 0.0)
        assertTrue(fastResult.axes.getValue("LX").medianUnitsPerSecond >
            slowResult.axes.getValue("LX").medianUnitsPerSecond)
    }

    @Test fun movementProtocolCountsDirectionReversalsAndAbruptChanges() {
        val values = List(100) { index ->
            when {
                index < 30 -> 80 + index
                index < 60 -> 110 - (index - 30)
                else -> if (index % 2 == 0) 150 else 80
            }
        }
        val axis = StickMotionQualityAnalyzer.analyzeMovementProtocol(timedMovement(values))!!
            .axes.getValue("LX")
        assertTrue(axis.directionReversalCount >= 1)
        assertTrue(axis.abruptChangeCount >= 1)
    }

    @Test fun movementProtocolExcludesLongHostGapsFromMovementRateInference() {
        val data = (0 until 100).map { index ->
            val elapsedMs = (index + 1) * 10L + if (index >= 50) 500L else 0L
            val value = if (index < 50) 128 else 220
            DualSenseStickSample(
                leftX = value, leftY = 128, rightX = 128, rightY = 128,
                capturedAtNanos = elapsedMs * 1_000_000L
            )
        }
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        val axis = result.axes.getValue("LX")
        assertEquals(99, result.timedIntervalCount)
        assertEquals(98, axis.validIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.STATIONARY, axis.band)
        assertEquals(0.0, axis.medianUnitsPerSecond, 0.0)
    }

    @Test fun movementProtocolRejectsRateBandWhenLongGapsLeaveTooFewTrustedIntervals() {
        val data = (0..60).map { index ->
            val elapsedMs = if (index <= 20) {
                (index + 1) * 10L
            } else {
                210L + (index - 20) * 1_000L
            }
            DualSenseStickSample(
                leftX = if (index <= 20) 128 else 220,
                leftY = 128, rightX = 128, rightY = 128,
                capturedAtNanos = elapsedMs * 1_000_000L
            )
        }
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        val axis = result.axes.getValue("LX")
        assertEquals(60, result.timedIntervalCount)
        assertEquals(20, axis.validIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING, axis.band)
    }

    @Test fun movementProtocolRejectsUniformlyDelayedHostReports() {
        val data = timedMovement((0 until 100).map { if (it < 50) 128 else 220 }, intervalMs = 1_000L)
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        val axis = result.axes.getValue("LX")
        assertEquals(99, result.timedIntervalCount)
        assertEquals(0, axis.validIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING, axis.band)
    }

    @Test fun movementProtocolAcceptsIntervalsAtAbsoluteTimingCeiling() {
        val data = timedMovement((0 until 100).map { 128 }, intervalMs = 250L)
        val axis = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
            .axes.getValue("LX")
        assertEquals(99, axis.validIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.STATIONARY, axis.band)
    }

    @Test fun movementProtocolRejectsIntervalsJustAboveAbsoluteTimingCeiling() {
        val data = timedMovement((0 until 100).map { 128 }, intervalMs = 251L)
        val axis = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
            .axes.getValue("LX")
        assertEquals(0, axis.validIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING, axis.band)
    }

    @Test fun movementProtocolRequiresEnoughValidTimestampsForRateBands() {
        val data = (0 until 100).map { index ->
            DualSenseStickSample(100 + index, 128, 128, 128, 0L)
        }
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        assertEquals(0, result.timedIntervalCount)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING,
            result.axes.getValue("LX").band)
    }


    @Test fun movementProtocolReportsSeparateStationarySlowAndFastPhases() {
        val data = mutableListOf<DualSenseStickSample>()
        var timeMs = 10L
        repeat(100) {
            data.add(DualSenseStickSample(128, 128, 128, 128, timeMs * 1_000_000L))
            timeMs += 10L
        }
        var value = 100
        while (timeMs < 4_000L) {
            data.add(DualSenseStickSample(value, 128, 128, 128, timeMs * 1_000_000L))
            value += 1
            timeMs += 50L
        }
        var fastValue = 100
        var direction = 1
        while (timeMs <= 8_000L) {
            data.add(DualSenseStickSample(fastValue, 128, 128, 128, timeMs * 1_000_000L))
            fastValue += direction * 4
            if (fastValue >= 220) direction = -1
            if (fastValue <= 40) direction = 1
            timeMs += 20L
        }
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        assertEquals(StickMotionQualityAnalyzer.MovementBand.STATIONARY,
            result.phaseMetrics.getValue("stationary").getValue("LX").band)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.SLOW,
            result.phaseMetrics.getValue("slow").getValue("LX").band)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.FAST,
            result.phaseMetrics.getValue("fast").getValue("LX").band)
    }


    @Test fun movementProtocolMarksSparsePhaseAsInsufficientInsteadOfGuessing() {
        val data = mutableListOf<DualSenseStickSample>()
        data.add(DualSenseStickSample(128, 128, 128, 128, 1_000_000L))
        var timeMs = 4_100L
        while (timeMs <= 8_000L) {
            data.add(DualSenseStickSample(128 + ((timeMs / 20) % 30).toInt(), 128, 128, 128,
                timeMs * 1_000_000L))
            timeMs += 20L
        }
        val result = StickMotionQualityAnalyzer.analyzeMovementProtocol(data)!!
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING,
            result.phaseMetrics.getValue("stationary").getValue("LX").band)
        assertEquals(StickMotionQualityAnalyzer.MovementBand.INSUFFICIENT_TIMING,
            result.phaseMetrics.getValue("slow").getValue("LX").band)
    }
}
