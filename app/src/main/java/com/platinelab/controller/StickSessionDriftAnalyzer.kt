package com.platinelab.controller

import kotlin.math.sqrt

enum class SessionDriftStatus { INSUFFICIENT_DATA, NO_SESSION_SHIFT, POSSIBLE_SESSION_SHIFT }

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
    val axes: Map<String, AxisSessionDrift>,
    val explanation: String
)

/**
 * Compares stationary, near-center samples from the beginning and end of one
 * capture. It is diagnostic only: temperature, handling and host timing can
 * affect readings; it does not prove a hardware fault or measure latency.
 */
object StickSessionDriftAnalyzer {
    const val MIN_TOTAL_SAMPLES = 100
    const val MIN_EDGE_SAMPLES = 20
    const val MIN_DURATION_MS = 5_000L
    const val CENTER_RADIUS_LIMIT = 24.0
    const val MIN_SHIFT = 3.0
    private const val EDGE_FRACTION = 0.20

    fun analyze(samples: List<DualSenseStickSample>): StickSessionDriftAdvice? {
        if (samples.size < MIN_TOTAL_SAMPLES) return null
        val validTimes = samples.zipWithNext().map { (a, b) ->
            a.capturedAtNanos > 0L && b.capturedAtNanos > a.capturedAtNanos
        }
        val invalid = validTimes.count { !it }
        if (invalid > maxOf(3, (validTimes.size * 0.05).toInt())) return null
        if (samples.any { it.capturedAtNanos <= 0L }) return null
        val ordered = samples.sortedBy { it.capturedAtNanos }
        if (ordered.zipWithNext().any { (a,b) -> b.capturedAtNanos <= a.capturedAtNanos }) return null
        val durationMs = (ordered.last().capturedAtNanos - ordered.first().capturedAtNanos) / 1_000_000L
        if (durationMs < MIN_DURATION_MS) return null
        val startCutoff = ordered.first().capturedAtNanos + ((ordered.last().capturedAtNanos - ordered.first().capturedAtNanos) * EDGE_FRACTION).toLong()
        val endCutoff = ordered.last().capturedAtNanos - ((ordered.last().capturedAtNanos - ordered.first().capturedAtNanos) * EDGE_FRACTION).toLong()
        val nearCenter = ordered.filter {
            sqrt((it.leftX - 127.5) * (it.leftX - 127.5) + (it.leftY - 127.5) * (it.leftY - 127.5)) <= CENTER_RADIUS_LIMIT &&
            sqrt((it.rightX - 127.5) * (it.rightX - 127.5) + (it.rightY - 127.5) * (it.rightY - 127.5)) <= CENTER_RADIUS_LIMIT
        }
        val start = nearCenter.filter { it.capturedAtNanos <= startCutoff }
        val end = nearCenter.filter { it.capturedAtNanos >= endCutoff }
        val readers = listOf("LX" to { s: DualSenseStickSample -> s.leftX }, "LY" to { s: DualSenseStickSample -> s.leftY },
            "RX" to { s: DualSenseStickSample -> s.rightX }, "RY" to { s: DualSenseStickSample -> s.rightY })
        val axes = readers.associate { (name, read) ->
            val first = start.map { read(it).toDouble() }.sorted()
            val last = end.map { read(it).toDouble() }.sorted()
            if (first.size < MIN_EDGE_SAMPLES || last.size < MIN_EDGE_SAMPLES) {
                name to AxisSessionDrift(0.0, 0.0, 0.0, minOf(first.size, last.size), SessionDriftStatus.INSUFFICIENT_DATA)
            } else {
                val a = median(first); val b = median(last); val delta = b - a
                name to AxisSessionDrift(a, b, delta, first.size + last.size,
                    if (kotlin.math.abs(delta) >= MIN_SHIFT) SessionDriftStatus.POSSIBLE_SESSION_SHIFT else SessionDriftStatus.NO_SESSION_SHIFT)
            }
        }
        return StickSessionDriftAdvice(durationMs, samples.size, invalid, axes,
            "مقارنة تشخيصية بين أول وآخر 20% من التسجيل أثناء قرب العصوين من المركز. التغير المحتمل لا يثبت عطلًا؛ قد يتأثر بالحرارة أو الإمساك أو ظروف الالتقاط. توقيت USB يخص وصول التقارير للهاتف فقط.")
    }

    private fun median(values: List<Double>): Double {
        val middle = values.size / 2
        return if (values.size % 2 == 0) (values[middle - 1] + values[middle]) / 2.0 else values[middle]
    }
}
