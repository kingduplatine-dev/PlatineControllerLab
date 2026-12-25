package com.platinelab.controller

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Read-only angular coverage analysis for a captured stick sweep.
 * Samples close to center are excluded so stationary noise cannot fake coverage.
 */
enum class StickAngularCoverageStatus {
    INSUFFICIENT_DATA,
    CENTER_ONLY,
    INCOMPLETE_ANGULAR_COVERAGE,
    ANGULAR_GAPS,
    FULL_ANGULAR_COVERAGE
}

data class StickAngularCoverage(
    val status: StickAngularCoverageStatus,
    val sampleCount: Int,
    val movingSampleCount: Int,
    val coveredSectorCount: Int,
    val sectorCount: Int,
    val coverageRatio: Double,
    val sectorSamples: List<Int>,
    val missingSectorIndices: List<Int>
)

data class DualStickAngularCoverageAdvice(
    val left: StickAngularCoverage,
    val right: StickAngularCoverage
)

object StickAngularCoverageAnalyzer {
    const val MIN_TOTAL_SAMPLES = 60
    const val SECTOR_COUNT = 16
    const val MIN_RADIUS = 48.0
    const val MIN_SAMPLES_PER_SECTOR = 2
    const val MIN_COVERED_SECTORS = 12

    fun analyze(samples: List<DualSenseStickSample>): DualStickAngularCoverageAdvice? {
        if (samples.size < MIN_TOTAL_SAMPLES) return null
        return DualStickAngularCoverageAdvice(
            left = analyzeStick(samples.map { it.leftX to it.leftY }),
            right = analyzeStick(samples.map { it.rightX to it.rightY })
        )
    }

    private fun analyzeStick(points: List<Pair<Int, Int>>): StickAngularCoverage {
        val counts = MutableList(SECTOR_COUNT) { 0 }
        var moving = 0
        for ((x, y) in points) {
            val dx = x - 127.5
            val dy = y - 127.5
            if (hypot(dx, dy) < MIN_RADIUS) continue
            moving++
            val angle = (atan2(dy, dx) + 2.0 * PI) % (2.0 * PI)
            val sector = floor(angle / (2.0 * PI) * SECTOR_COUNT)
                .toInt().coerceIn(0, SECTOR_COUNT - 1)
            counts[sector]++
        }

        val missing = counts.indices.filter { counts[it] < MIN_SAMPLES_PER_SECTOR }
        val covered = SECTOR_COUNT - missing.size
        val ratio = covered.toDouble() / SECTOR_COUNT
        val status = when {
            moving == 0 -> StickAngularCoverageStatus.CENTER_ONLY
            covered < MIN_COVERED_SECTORS -> StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE
            missing.isNotEmpty() -> StickAngularCoverageStatus.ANGULAR_GAPS
            else -> StickAngularCoverageStatus.FULL_ANGULAR_COVERAGE
        }
        return StickAngularCoverage(
            status = status,
            sampleCount = points.size,
            movingSampleCount = moving,
            coveredSectorCount = covered,
            sectorCount = SECTOR_COUNT,
            coverageRatio = ratio,
            sectorSamples = counts.toList(),
            missingSectorIndices = missing
        )
    }
}
