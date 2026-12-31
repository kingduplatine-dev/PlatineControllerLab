package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickSweepRangeAnalyzerTest {
    private fun sweep(xMin: Int = 0, xMax: Int = 255, yMin: Int = 0, yMax: Int = 255) =
        List(120) { i ->
            val phase = i % 4
            val x = when (phase) { 0 -> xMin; 2 -> xMax; else -> 127 }
            val y = when (phase) { 1 -> yMin; 3 -> yMax; else -> 127 }
            DualSenseStickSample(x, y, x, y)
        }

    @Test fun requiresEnoughSamples() {
        assertNull(StickSweepRangeAnalyzer.analyze(sweep().take(59)))
    }

    @Test fun recognizesBalancedFullCaptureWithoutWritingToController() {
        val result = StickSweepRangeAnalyzer.analyze(sweep())
        assertNotNull(result)
        assertEquals(StickSweepStatus.BALANCED_SWEEP, result!!.status)
        assertEquals(255, result.leftX.span)
        assertTrue(result.leftX.touchesLowerBoundary)
        assertTrue(result.leftX.touchesUpperBoundary)
    }

    @Test fun identifiesIncompleteDirectionalCapture() {
        val result = StickSweepRangeAnalyzer.analyze(sweep(xMin = 90))
        assertNotNull(result)
        assertEquals(StickSweepStatus.INCOMPLETE_SWEEP, result!!.status)
        assertTrue(result.leftX.negativeReach < StickSweepRangeAnalyzer.MIN_DIRECTIONAL_REACH)
    }

    @Test fun identifiesAsymmetricCaptureWhenBothSidesHaveAdequateReach() {
        val result = StickSweepRangeAnalyzer.analyze(sweep(xMin = 55, xMax = 255))
        assertNotNull(result)
        assertEquals(StickSweepStatus.ASYMMETRIC_SWEEP, result!!.status)
        assertTrue(result.leftX.imbalanceRatio > StickSweepRangeAnalyzer.MAX_IMBALANCE_RATIO)
    }

    @Test fun assessesLeftAndRightRangeIndependently() {
        val data = sweep().map { it.copy(rightX = 128, rightY = 127) }
        val result = StickSweepRangeAnalyzer.analyze(data)
        assertNotNull(result)
        assertEquals(StickSweepStatus.BALANCED_SWEEP, result!!.leftStatus)
        assertEquals(StickSweepStatus.INCOMPLETE_SWEEP, result.rightStatus)
    }

    @Test fun exposesEachStickAndAxisIndependently() {
        val data = sweep().map { it.copy(rightY = 100) }
        val result = StickSweepRangeAnalyzer.analyze(data)
        assertNotNull(result)
        assertEquals(StickSweepStatus.INCOMPLETE_SWEEP, result!!.status)
        assertEquals(100, result.rightY.max)
        assertEquals(255, result.leftY.max)
    }

    @Test fun acceptsTheMinimumDirectionalReachBoundary() {
        val result = StickSweepRangeAnalyzer.analyze(
            sweep(xMin = 63, xMax = 192, yMin = 63, yMax = 192)
        )
        assertNotNull(result)
        assertEquals(StickSweepStatus.BALANCED_SWEEP, result!!.status)
        assertTrue(result.leftX.negativeReach >= StickSweepRangeAnalyzer.MIN_DIRECTIONAL_REACH)
        assertTrue(result.leftX.positiveReach >= StickSweepRangeAnalyzer.MIN_DIRECTIONAL_REACH)
    }

    @Test fun rejectsOneRawUnitBelowMinimumDirectionalReach() {
        val result = StickSweepRangeAnalyzer.analyze(
            sweep(xMin = 64, xMax = 192, yMin = 63, yMax = 192)
        )
        assertNotNull(result)
        assertEquals(StickSweepStatus.INCOMPLETE_SWEEP, result!!.status)
        assertTrue(result.leftX.negativeReach < StickSweepRangeAnalyzer.MIN_DIRECTIONAL_REACH)
    }
}
