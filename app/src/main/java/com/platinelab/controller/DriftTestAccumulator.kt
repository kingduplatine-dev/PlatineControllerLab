package com.platinelab.controller

import kotlin.math.hypot
import kotlin.math.sqrt

data class AxisSummary(
    val mean: Double,
    val min: Int,
    val max: Int,
    val std: Double
) {
    val range: Int get() = max - min
}

data class StickDriftSummary(
    val samples: Int,
    val leftMean: Double,
    val leftMax: Double,
    val leftStd: Double,
    val rightMean: Double,
    val rightMax: Double,
    val rightStd: Double,
    val leftX: AxisSummary,
    val leftY: AxisSummary,
    val rightX: AxisSummary,
    val rightY: AxisSummary
) {
    // A wide raw range means the stick was likely touched or moved during the test.
    // This is a conservative validity guard, not a hardware fault threshold.
    val leftMovementDetected: Boolean get() = leftX.range > STATIONARY_RANGE_LIMIT || leftY.range > STATIONARY_RANGE_LIMIT
    val rightMovementDetected: Boolean get() = rightX.range > STATIONARY_RANGE_LIMIT || rightY.range > STATIONARY_RANGE_LIMIT
    val isSuitableForDriftAssessment: Boolean get() = !leftMovementDetected && !rightMovementDetected

    companion object {
        const val STATIONARY_RANGE_LIMIT = 8
    }
}

/** Raw diagnostic statistics. No deadzone, correction, or pass/fail threshold is applied. */
class DriftTestAccumulator {
    private data class Stats(var count: Int = 0, var sum: Double = 0.0, var squares: Double = 0.0,
                             var min: Int = 255, var max: Int = 0) {
        fun add(v: Int) { count++; sum += v; squares += v.toDouble() * v; min = minOf(min, v); max = maxOf(max, v) }
        fun mean() = if (count == 0) 0.0 else sum / count
        fun std(): Double {
            if (count == 0) return 0.0
            val m = mean()
            return sqrt((squares / count - m * m).coerceAtLeast(0.0))
        }
        fun summary() = AxisSummary(mean(), min, max, std())
        fun clear() { count = 0; sum = 0.0; squares = 0.0; min = 255; max = 0 }
    }
    private data class RadialStats(var count: Int = 0, var sum: Double = 0.0,
                                   var squares: Double = 0.0, var max: Double = 0.0) {
        fun add(v: Double) { count++; sum += v; squares += v * v; max = maxOf(max, v) }
        fun mean() = if (count == 0) 0.0 else sum / count
        fun std(): Double {
            if (count == 0) return 0.0
            val m = mean()
            return sqrt((squares / count - m * m).coerceAtLeast(0.0))
        }
        fun clear() { count = 0; sum = 0.0; squares = 0.0; max = 0.0 }
    }

    private val lx = Stats(); private val ly = Stats()
    private val rx = Stats(); private val ry = Stats()
    private val leftRadius = RadialStats(); private val rightRadius = RadialStats()
    private var count = 0

    @Synchronized fun reset() {
        lx.clear(); ly.clear(); rx.clear(); ry.clear()
        leftRadius.clear(); rightRadius.clear(); count = 0
    }

    @Synchronized fun add(sample: DualSenseStickSample) {
        lx.add(sample.leftX); ly.add(sample.leftY); rx.add(sample.rightX); ry.add(sample.rightY)
        leftRadius.add(hypot(sample.leftX - 127.5, sample.leftY - 127.5))
        rightRadius.add(hypot(sample.rightX - 127.5, sample.rightY - 127.5))
        count++
    }

    @Synchronized fun result(): StickDriftSummary? {
        if (count < 10) return null
        return StickDriftSummary(count, leftRadius.mean(), leftRadius.max, leftRadius.std(),
            rightRadius.mean(), rightRadius.max, rightRadius.std(),
            lx.summary(), ly.summary(), rx.summary(), ry.summary())
    }
}
