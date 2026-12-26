package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.sqrt

enum class SessionDriftStatus { INSUFFICIENT_DATA, NO_SESSION_SHIFT, POSSIBLE_SESSION_SHIFT, POSSIBLE_TRANSIENT_SHIFT }

data class AxisSessionDrift(
    val startMedian: Double,
    val endMedian: Double,
    val delta: Double,
    val sampleCount: Int,
    val status: SessionDriftStatus
)

data class StickSessionDriftAdvice(
    val durationMs: Long,
    val sampleCount: Int,
    val invalidTimestampIntervalCount: Int,
    val timingExcludedSampleCount: Int,
    val axes: Map<String, AxisSessionDrift>,
    val explanation: String
)

/**
 * Compares stationary, near-center samples from the beginning and end of one
 * capture. Each stick is assessed independently. Samples adjacent to large
 * host-side timing gaps are excluded; this is diagnostic, not a sensor or
 * controller-latency measurement.
 */
object StickSessionDriftAnalyzer {
    const val MIN_TOTAL_SAMPLES = 100
    const val MIN_EDGE_SAMPLES = 20
    const val MIN_DURATION_MS = 5_000L
    const val CENTER_RADIUS_LIMIT = 24.0
    const val MIN_SHIFT = 3.0
    private const val EDGE_FRACTION = 0.20
    private const val MAX_GAP_MULTIPLIER = 2.5
    private const val MAX_EDGE_MAD = 2.0
    private const val MAX_EDGE_RANGE = 8.0

    fun analyze(samples: List<DualSenseStickSample>): StickSessionDriftAdvice? {
        if (samples.size < MIN_TOTAL_SAMPLES) return null
        val invalid = samples.zipWithNext().count { (a, b) ->
            a.capturedAtNanos <= 0L || b.capturedAtNanos <= a.capturedAtNanos
        }
        // Preserve capture order. Sorting timestamps would hide out-of-order USB
        // reports and could make a corrupted sequence look like session drift.
        if (invalid > 0 || samples.any { it.capturedAtNanos <= 0L }) return null
        val ordered = samples

        val intervals = ordered.zipWithNext().map { (a, b) ->
            (b.capturedAtNanos - a.capturedAtNanos) / 1_000_000.0
        }.sorted()
        if (intervals.size < 30) return null
        val medianInterval = median(intervals)
        if (!medianInterval.isFinite() || medianInterval <= 0.0) return null

        val excludedIndices = mutableSetOf<Int>()
        ordered.zipWithNext().forEachIndexed { index, (a, b) ->
            val intervalMs = (b.capturedAtNanos - a.capturedAtNanos) / 1_000_000.0
            if (intervalMs > medianInterval * MAX_GAP_MULTIPLIER) {
                excludedIndices += index
                excludedIndices += index + 1
            }
        }
        val durationNanos = ordered.last().capturedAtNanos - ordered.first().capturedAtNanos
        val durationMs = durationNanos / 1_000_000L
        if (durationMs < MIN_DURATION_MS) return null
        val startCutoff = ordered.first().capturedAtNanos + (durationNanos * EDGE_FRACTION).toLong()
        val endCutoff = ordered.last().capturedAtNanos - (durationNanos * EDGE_FRACTION).toLong()

        val stickSpecs = listOf(
            Triple("L", { s: DualSenseStickSample -> s.leftX }, { s: DualSenseStickSample -> s.leftY }),
            Triple("R", { s: DualSenseStickSample -> s.rightX }, { s: DualSenseStickSample -> s.rightY })
        )
        val axes = linkedMapOf<String, AxisSessionDrift>()
        for ((prefix, readX, readY) in stickSpecs) {
            val eligible = ordered.withIndex().filter { (index, sample) ->
                index !in excludedIndices &&
                    sqrt((readX(sample) - 127.5) * (readX(sample) - 127.5) +
                        (readY(sample) - 127.5) * (readY(sample) - 127.5)) <= CENTER_RADIUS_LIMIT
            }
            for ((suffix, read) in listOf("X" to readX, "Y" to readY)) {
                val first = eligible.filter { it.value.capturedAtNanos <= startCutoff }
                    .map { read(it.value).toDouble() }.sorted()
                val last = eligible.filter { it.value.capturedAtNanos >= endCutoff }
                    .map { read(it.value).toDouble() }.sorted()
                val name = prefix + suffix
                axes[name] = if (first.size < MIN_EDGE_SAMPLES || last.size < MIN_EDGE_SAMPLES) {
                    AxisSessionDrift(0.0, 0.0, 0.0, minOf(first.size, last.size), SessionDriftStatus.INSUFFICIENT_DATA)
                } else {
                    val start = median(first)
                    val end = median(last)
                    val delta = end - start
                    // Split the final edge into two chronological windows. A shift
                    // must persist in both windows before it is called a session shift.
                    val finalWindowStart = ordered.last().capturedAtNanos -
                        (durationNanos * EDGE_FRACTION).toLong()
                    val finalWindowMidpoint = finalWindowStart +
                        (ordered.last().capturedAtNanos - finalWindowStart) / 2L
                    val finalFirstHalf = eligible.filter {
                        it.value.capturedAtNanos >= finalWindowStart &&
                            it.value.capturedAtNanos < finalWindowMidpoint
                    }.map { read(it.value).toDouble() }.sorted()
                    val finalSecondHalf = eligible.filter {
                        it.value.capturedAtNanos >= finalWindowMidpoint
                    }.map { read(it.value).toDouble() }.sorted()
                    val edgeWindowsAreStable =
                        isStableWindow(first) &&
                            isStableWindow(finalFirstHalf) &&
                            isStableWindow(finalSecondHalf)
                    val persistent = if (
                        edgeWindowsAreStable &&
                        finalFirstHalf.size >= 10 &&
                        finalSecondHalf.size >= 10
                    ) {
                        val firstDelta = median(finalFirstHalf) - start
                        val secondDelta = median(finalSecondHalf) - start
                        abs(firstDelta) >= MIN_SHIFT && abs(secondDelta) >= MIN_SHIFT &&
                            firstDelta * secondDelta > 0.0 &&
                            abs(firstDelta - secondDelta) <= 2.0
                    } else false
                    val status = when {
                        !edgeWindowsAreStable -> SessionDriftStatus.INSUFFICIENT_DATA
                        abs(delta) < MIN_SHIFT -> SessionDriftStatus.NO_SESSION_SHIFT
                        persistent -> SessionDriftStatus.POSSIBLE_SESSION_SHIFT
                        else -> SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT
                    }
                    AxisSessionDrift(start, end, delta, first.size + last.size, status)
                }
            }
        }
        return StickSessionDriftAdvice(
            durationMs, samples.size, invalid, excludedIndices.size, axes,
            "مقارنة أول 20% بآخر 20%، مع فحص نصفي النهاية للتحقق من استمرار التغير. تُقبل النافذة فقط إذا كان MAD لا يتجاوز 2 والمدى لا يتجاوز 8؛ وإلا تُصنف بيانات المحور غير كافية. كل محور يُحلل مستقلًا، وتُستبعد العينات المجاورة لفجوات توقيت USB الكبيرة (${excludedIndices.size} عينة). التغير المحتمل لا يثبت عطلًا؛ قد تؤثر الحرارة أو طريقة الإمساك. توقيت USB يصف وصول التقارير للهاتف فقط."
        )
    }

    private fun isStableWindow(values: List<Double>): Boolean {
        if (values.size < 10) return false
        val center = median(values)
        val deviations = values.map { abs(it - center) }.sorted()
        return deviations.let { median(it) } <= MAX_EDGE_MAD &&
            (values.last() - values.first()) <= MAX_EDGE_RANGE
    }

    private fun median(values: List<Double>): Double {
        val middle = values.size / 2
        return if (values.size % 2 == 0) (values[middle - 1] + values[middle]) / 2.0 else values[middle]
    }
}
