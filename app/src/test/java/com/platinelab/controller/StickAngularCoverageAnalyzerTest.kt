package com.platinelab.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class StickAngularCoverageAnalyzerTest {
    private fun ring(sectors: Int = 16, repeats: Int = 4): List<DualSenseStickSample> =
        List(sectors * repeats) { index ->
            val sector = index % sectors
            val angle = 2.0 * PI * (sector + 0.5) / sectors
            val x = (127.5 + 120.0 * cos(angle)).toInt().coerceIn(0, 255)
            val y = (127.5 + 120.0 * sin(angle)).toInt().coerceIn(0, 255)
            DualSenseStickSample(x, y, x, y)
        }

    @Test fun requiresEnoughSamples() {
        assertNull(StickAngularCoverageAnalyzer.analyze(ring().take(59)))
    }

    @Test fun detectsFullAngularCoverageForBothSticks() {
        val result = StickAngularCoverageAnalyzer.analyze(ring())
        assertNotNull(result)
        assertEquals(StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE, result!!.left.status)
        assertEquals(StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE, result.right.status)
        assertEquals(16, result.left.coveredSectorCount)
        assertEquals(1.0, result.left.coverageRatio, 0.0001)
    }

    @Test fun detectsAngularGapsEvenWhenCardinalDirectionsArePresent() {
        val result = StickAngularCoverageAnalyzer.analyze(ring(sectors = 4, repeats = 20))
        assertNotNull(result)
        assertEquals(StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE, result!!.left.status)
        assertTrue(result.left.missingSectorIndices.isNotEmpty())
    }

    @Test fun ignoresCenterNoiseWhenMeasuringAngularCoverage() {
        val centerNoise = List(80) { DualSenseStickSample(128, 127, 128, 127) }
        val result = StickAngularCoverageAnalyzer.analyze(centerNoise)
        assertNotNull(result)
        assertEquals(StickAngularCoverageStatus.CENTER_ONLY, result!!.left.status)
        assertEquals(0, result.left.movingSampleCount)
    }

    @Test fun assessesLeftAndRightSticksIndependently() {
        val full = ring()
        val data = full.map { it.copy(rightX = 128, rightY = 127) }
        val result = StickAngularCoverageAnalyzer.analyze(data)
        assertNotNull(result)
        assertEquals(StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE, result!!.left.status)
        assertEquals(StickAngularCoverageStatus.CENTER_ONLY, result.right.status)
    }

    @Test fun requiresTwoSamplesInEachSectorForCoverage() {
        val moving = ring(sectors = 16, repeats = 1)
        val data = moving + List(44) { DualSenseStickSample(128, 127, 128, 127) }
        val result = StickAngularCoverageAnalyzer.analyze(data)
        assertNotNull(result)
        assertEquals(StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE, result!!.left.status)
        assertEquals(0, result.left.coveredSectorCount)
    }

    @Test fun distinguishesTwelveCoveredSectorsFromEleven() {
        val twelveSectors = ring(sectors = 12, repeats = 2) +
            List(36) { DualSenseStickSample(128, 127, 128, 127) }
        val elevenSectors = ring(sectors = 11, repeats = 2) +
            List(38) { DualSenseStickSample(128, 127, 128, 127) }

        val twelveResult = StickAngularCoverageAnalyzer.analyze(twelveSectors)
        val elevenResult = StickAngularCoverageAnalyzer.analyze(elevenSectors)

        assertNotNull(twelveResult)
        assertNotNull(elevenResult)
        assertEquals(StickAngularCoverageStatus.ANGULAR_GAPS, twelveResult!!.left.status)
        assertEquals(12, twelveResult.left.coveredSectorCount)
        assertEquals(StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE, elevenResult!!.left.status)
        assertEquals(11, elevenResult.left.coveredSectorCount)
    }
}
