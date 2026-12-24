package com.platinelab.controller

import kotlin.math.hypot
import kotlin.math.sqrt

data class StickDriftSummary(
    val samples: Int,
    val leftMean: Double,
    val leftMax: Double,
    val leftStd: Double,
    val rightMean: Double,
    val rightMax: Double,
    val rightStd: Double
)

/**
 * Collects raw stick distance from the theoretical byte midpoint (127.5).
 * This is a diagnostic baseline, not a calibrated neutral-position verdict.
 */
class DriftTestAccumulator {
    private data class Stats(
        var count: Int = 0,
        var sum: Double = 0.0,
        var sumSquares: Double = 0.0,
        var max: Double = 0.0
    ) {
        fun add(value: Double) {
            count++
            sum += value
            sumSquares += value * value
            if (value > max) max = value
        }
        fun mean() = if (count == 0) 0.0 else sum / count
        fun std(): Double {
            if (count == 0) return 0.0
            val mean = mean()
            return sqrt((sumSquares / count - mean * mean).coerceAtLeast(0.0))
        }
    }

    private val left = Stats()
    private val right = Stats()
    private var count = 0

    @Synchronized fun reset() {
        left.count = 0; left.sum = 0.0; left.sumSquares = 0.0; left.max = 0.0
        right.count = 0; right.sum = 0.0; right.sumSquares = 0.0; right.max = 0.0
        count = 0
    }

    @Synchronized fun add(sample: DualSenseStickSample) {
        left.add(hypot(sample.leftX - 127.5, sample.leftY - 127.5))
        right.add(hypot(sample.rightX - 127.5, sample.rightY - 127.5))
        count++
    }

    @Synchronized fun result(): StickDriftSummary? {
        if (count < 10) return null
        return StickDriftSummary(
            samples = count,
            leftMean = left.mean(), leftMax = left.max, leftStd = left.std(),
            rightMean = right.mean(), rightMax = right.max, rightStd = right.std()
        )
    }
}
