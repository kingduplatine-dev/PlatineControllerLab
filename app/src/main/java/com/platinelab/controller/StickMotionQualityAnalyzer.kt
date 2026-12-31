package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.ceil

enum class StickTransitionStatus {
    INSUFFICIENT_DATA,
    NO_SIGNIFICANT_MOVEMENT,
    REGULAR_TRANSITIONS,
    IRREGULAR_TRANSITIONS
}

data class AxisTransitionQuality(
    val medianStep: Double,
    val p95Step: Double,
    val medianAbsoluteDeviation: Double,
    val spikeCount: Int,
    val spikeRatio: Double,
    val transitionCount: Int
)

data class StickSampleTimingQuality(
    val intervalCount: Int,
    val medianIntervalMs: Double,
    val p95IntervalMs: Double,
    val medianAbsoluteDeviationMs: Double,
    val maxIntervalMs: Double = 0.0,
    val longGapCount: Int = 0,
    val invalidIntervalCount: Int = 0,
    val jitterPercent: Double = 0.0
)

data class StickMotionQualityAdvice(
    val status: StickTransitionStatus,
    val sampleCount: Int,
    val leftX: AxisTransitionQuality,
    val leftY: AxisTransitionQuality,
    val rightX: AxisTransitionQuality,
    val rightY: AxisTransitionQuality,
    val sampleTiming: StickSampleTimingQuality?,
    val explanation: String
)

/**
 * Read-only temporal-shape diagnostic over consecutive raw HID samples.
 *
 * It measures changes between adjacent reports, not elapsed time, USB latency,
 * game response, or physical stick smoothness. Deliberate fast movement can
 * produce large steps, so the result is advisory and must be interpreted with
 * the guided sweep capture.
 */
object StickMotionQualityAnalyzer {
    const val MIN_SAMPLES = 60
    private const val MIN_PHASE_INTERVALS = 10
    private const val MIN_MOVEMENT_INTERVALS = 30
    // Even a uniform stream of very delayed host reports cannot establish
    // trustworthy movement timing; do not let the relative cadence estimate
    // normalize intervals longer than this absolute USB-side ceiling.
    private const val MAX_TRUSTED_MOVEMENT_INTERVAL_NANOS = 250_000_000.0
    private const val MIN_SPIKES_FOR_WARNING = 3
    private const val MIN_SPIKE_RATIO = 0.02
    private const val ABSOLUTE_SPIKE_FLOOR = 8.0

    fun analyze(samples: List<DualSenseStickSample>): StickMotionQualityAdvice? {
        if (samples.size < MIN_SAMPLES) return null
        val axes = listOf(
            samples.map { it.leftX },
            samples.map { it.leftY },
            samples.map { it.rightX },
            samples.map { it.rightY }
        ).map(::analyzeAxis)

        val moving = axes.any { it.medianStep > 0.0 || it.p95Step > 0.0 }
        val irregular = axes.any {
            it.spikeCount >= MIN_SPIKES_FOR_WARNING &&
                it.spikeRatio >= MIN_SPIKE_RATIO
        }
        val status = when {
            !moving -> StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT
            irregular -> StickTransitionStatus.IRREGULAR_TRANSITIONS
            else -> StickTransitionStatus.REGULAR_TRANSITIONS
        }
        val explanation = when (status) {
            StickTransitionStatus.NO_SIGNIFICANT_MOVEMENT ->
                "No meaningful axis changes were captured. Move the stick through a steady sweep before assessing transitions."
            StickTransitionStatus.IRREGULAR_TRANSITIONS ->
                "Some consecutive-report changes are unusually large compared with the typical change in this capture. Repeat the sweep; deliberate rapid movement can also cause this result."
            StickTransitionStatus.REGULAR_TRANSITIONS ->
                "No repeated outlier pattern was detected in consecutive-report changes. This is not a measurement of latency or in-game response speed."
            StickTransitionStatus.INSUFFICIENT_DATA ->
                "More samples are required."
        }
        return StickMotionQualityAdvice(
            status, samples.size, axes[0], axes[1], axes[2], axes[3], analyzeTiming(samples), explanation
        )
    }


    /**
     * Describes the movement actually observed in raw samples, normalized by
     * host-side sample time. It is not controller latency or game response.
     */
    enum class MovementBand { STATIONARY, SLOW, MODERATE, FAST, INSUFFICIENT_TIMING }

    data class AxisMovementDynamics(
        val medianUnitsPerSecond: Double,
        val p95UnitsPerSecond: Double,
        val stationaryRatio: Double,
        val directionReversalCount: Int,
        val abruptChangeCount: Int,
        val validIntervalCount: Int,
        val band: MovementBand
    )

    data class StickMovementProtocolAdvice(
        val sampleCount: Int,
        val timedIntervalCount: Int,
        val axes: Map<String, AxisMovementDynamics>,
        val explanation: String,
        val phaseMetrics: Map<String, Map<String, AxisMovementDynamics>> = emptyMap()
    )

    /**
     * Reports per-axis movement rate and transition shape using monotonic
     * timestamps. Bands describe observed sample movement only; they do not
     * measure how quickly the controller or game responds to a command.
     */
    fun analyzeMovementProtocol(samples: List<DualSenseStickSample>): StickMovementProtocolAdvice? {
        if (samples.size < MIN_SAMPLES) return null
        val axisValues = linkedMapOf(
            "LX" to samples.map { it.leftX },
            "LY" to samples.map { it.leftY },
            "RX" to samples.map { it.rightX },
            "RY" to samples.map { it.rightY }
        )
        val axes = axisValues.mapValues { (_, values) ->
            val quality = analyzeMovementAxis(samples, values)
            if (quality.validIntervalCount < MIN_MOVEMENT_INTERVALS) {
                quality.copy(band = MovementBand.INSUFFICIENT_TIMING)
            } else {
                quality
            }
        }
        val timedCount = samples.zipWithNext().count { (a, b) ->
            a.capturedAtNanos > 0L && b.capturedAtNanos > a.capturedAtNanos
        }
        if (timedCount < 30) {
            val unavailable = axes.mapValues { (_, q) -> q.copy(band = MovementBand.INSUFFICIENT_TIMING) }
            return StickMovementProtocolAdvice(
                samples.size, timedCount, unavailable,
                "تعذر تصنيف معدل الحركة بثقة: نحتاج إلى 30 فاصلاً زمنيًا صالحًا على الأقل. هذه المقاييس لا تمثل زمن استجابة اليد أو اللعبة."
            )
        }
        val firstTimestamp = samples.firstOrNull { it.capturedAtNanos > 0L }?.capturedAtNanos ?: 0L
        val phaseWindows = linkedMapOf(
            "stationary" to (0L..1_000L),
            "slow" to (1_000L..4_000L),
            "fast" to (4_000L..8_000L)
        )
        val phases = phaseWindows.mapValues { (_, window) ->
            val phaseSamples = samples.filter { sample ->
                sample.capturedAtNanos > 0L &&
                    (sample.capturedAtNanos - firstTimestamp) / 1_000_000L in window
            }
            axisValues.keys.associateWith { name ->
                val phaseValues = when (name) {
                    "LX" -> phaseSamples.map { it.leftX }
                    "LY" -> phaseSamples.map { it.leftY }
                    "RX" -> phaseSamples.map { it.rightX }
                    else -> phaseSamples.map { it.rightY }
                }
                val phaseQuality = analyzeMovementAxis(phaseSamples, phaseValues)
                if (phaseQuality.validIntervalCount < MIN_PHASE_INTERVALS) {
                    phaseQuality.copy(band = MovementBand.INSUFFICIENT_TIMING)
                } else {
                    phaseQuality
                }
            }
        }
        return StickMovementProtocolAdvice(
            samples.size, timedCount, axes,
            "معدل الحركة محسوب من تغير القيم الخام مقسومًا على زمن وصول العينات في الهاتف. التصنيفات تصف سرعة الحركة المسجلة فقط، ولا تقيس تأخر اليد أو سرعة استجابتها داخل اللعبة.",
            phases
        )
    }

    private fun analyzeMovementAxis(
        samples: List<DualSenseStickSample>,
        values: List<Int>
    ): AxisMovementDynamics {
        val positiveIntervalsNanos = samples.zipWithNext { first, second ->
            if (first.capturedAtNanos > 0L && second.capturedAtNanos > first.capturedAtNanos) {
                (second.capturedAtNanos - first.capturedAtNanos).toDouble()
            } else {
                null
            }
        }.filterNotNull()
        if (positiveIntervalsNanos.isEmpty()) return AxisMovementDynamics(
            0.0, 0.0, 1.0, 0, 0, 0, MovementBand.INSUFFICIENT_TIMING
        )
        // Do not infer movement speed across unusually long host-side gaps:
        // the stick may have moved at any point during the missing interval.
        val sortedIntervalsNanos = positiveIntervalsNanos.sorted()
        // The lower quartile is less sensitive than the median when a capture
        // contains many long host-side gaps mixed with normal report cadence.
        val lowerQuartileIndex = ((sortedIntervalsNanos.size - 1) * 0.25).toInt()
        val typicalIntervalNanos = sortedIntervalsNanos[lowerQuartileIndex]
        val maximumTrustedIntervalNanos = minOf(
            typicalIntervalNanos * 2.5,
            MAX_TRUSTED_MOVEMENT_INTERVAL_NANOS
        )

        val rates = mutableListOf<Double>()
        var stationary = 0
        var reversals = 0
        var previousDirection = 0
        val rawRates = mutableListOf<Double>()
        for (i in 0 until samples.lastIndex) {
            val first = samples[i]
            val second = samples[i + 1]
            if (first.capturedAtNanos <= 0L || second.capturedAtNanos <= first.capturedAtNanos) continue
            val intervalNanos = (second.capturedAtNanos - first.capturedAtNanos).toDouble()
            if (intervalNanos > maximumTrustedIntervalNanos) continue
            val delta = values[i + 1] - values[i]
            val seconds = intervalNanos / 1_000_000_000.0
            if (seconds <= 0.0) continue
            val rate = abs(delta) / seconds
            rates.add(rate)
            rawRates.add(rate)
            if (delta == 0) stationary++
            val direction = when {
                delta > 1 -> 1
                delta < -1 -> -1
                else -> 0
            }
            if (direction != 0) {
                if (previousDirection != 0 && direction != previousDirection) reversals++
                previousDirection = direction
            }
        }
        if (rates.isEmpty()) return AxisMovementDynamics(
            0.0, 0.0, 1.0, 0, 0, 0, MovementBand.INSUFFICIENT_TIMING
        )
        val sorted = rates.sorted()
        val medianRate = median(sorted)
        val mad = median(sorted.map { abs(it - medianRate) }.sorted())
        val abruptThreshold = maxOf(300.0, medianRate + 6.0 * mad)
        val abrupt = rawRates.count { it > abruptThreshold }
        val stationaryRatio = stationary.toDouble() / rates.size
        val band = when {
            stationaryRatio >= 0.90 || medianRate < 5.0 -> MovementBand.STATIONARY
            medianRate < 40.0 -> MovementBand.SLOW
            medianRate < 160.0 -> MovementBand.MODERATE
            else -> MovementBand.FAST
        }
        return AxisMovementDynamics(
            medianRate, percentile95(sorted), stationaryRatio,
            reversals, abrupt, rates.size, band
        )
    }

    private fun analyzeAxis(values: List<Int>): AxisTransitionQuality {
        val steps = values.zipWithNext { a, b -> abs(b - a).toDouble() }.sorted()
        if (steps.isEmpty()) return AxisTransitionQuality(0.0, 0.0, 0.0, 0, 0.0, 0)
        val median = median(steps)
        val deviations = steps.map { abs(it - median) }.sorted()
        val mad = median(deviations)
        val threshold = maxOf(ABSOLUTE_SPIKE_FLOOR, median + 6.0 * mad)
        val spikes = steps.count { it > threshold }
        return AxisTransitionQuality(
            medianStep = median,
            p95Step = percentile95(steps),
            medianAbsoluteDeviation = mad,
            spikeCount = spikes,
            spikeRatio = spikes.toDouble() / steps.size,
            transitionCount = steps.size
        )
    }

    private fun median(sorted: List<Double>): Double {
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0)
            (sorted[middle - 1] + sorted[middle]) / 2.0
        else sorted[middle]
    }

    private fun percentile95(sorted: List<Double>): Double {
        val index = ceil(sorted.size * 0.95).toInt().coerceIn(1, sorted.size) - 1
        return sorted[index]
    }
    /**
     * Host-side intervals between received USB reports. These are sampling
     * intervals, not controller-internal latency or end-to-end game latency.
     * Missing/non-monotonic timestamps are excluded.
     */
    private fun analyzeTiming(samples: List<DualSenseStickSample>): StickSampleTimingQuality? {
        var invalidIntervals = 0
        val intervalsMs = samples.zipWithNext { first, second ->
            if (first.capturedAtNanos > 0L && second.capturedAtNanos > first.capturedAtNanos) {
                (second.capturedAtNanos - first.capturedAtNanos) / 1_000_000.0
            } else {
                invalidIntervals++
                null
            }
        }.filterNotNull().sorted()
        if (intervalsMs.isEmpty()) return null
        val center = median(intervalsMs)
        val mad = median(intervalsMs.map { abs(it - center) }.sorted())
        // Long gaps are relative to this capture's own host-side cadence.
        // They do not prove a dropped controller report or controller latency.
        val longGapThreshold = center * 2.5
        return StickSampleTimingQuality(
            intervalCount = intervalsMs.size,
            medianIntervalMs = center,
            p95IntervalMs = percentile95(intervalsMs),
            medianAbsoluteDeviationMs = mad,
            maxIntervalMs = intervalsMs.last(),
            longGapCount = intervalsMs.count { it > longGapThreshold },
            invalidIntervalCount = invalidIntervals,
            jitterPercent = if (center > 0.0) mad / center * 100.0 else 0.0
        )
    }

}
