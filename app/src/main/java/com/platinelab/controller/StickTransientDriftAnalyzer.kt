package com.platinelab.controller

import kotlin.math.abs
import kotlin.math.sqrt

enum class TransientDriftStatus { INSUFFICIENT_DATA, NO_TRANSIENT_OFFSET, POSSIBLE_TRANSIENT_OFFSET }

data class AxisTransientDrift(
    val stableWindowCount: Int,
    val outlierWindowCount: Int,
    val baselineMedian: Double,
    val windowMad: Double,
    val maximumDeviation: Double,
    val timingExcludedWindowCount: Int,
    val status: TransientDriftStatus
)

data class StickTransientDriftAdvice(
    val sampleCount: Int,
    val medianReportIntervalMs: Double,
    val invalidTimestampIntervalCount: Int,
    val axes: Map<String, AxisTransientDrift>,
    val explanation: String
)

private data class TransientAxisSpec(val name: String, val read: (DualSenseStickSample) -> Int)
private data class TransientStickSpec(val x: TransientAxisSpec, val y: TransientAxisSpec)

/**
 * Looks for repeatable short-lived raw-value shifts while a stick is near
 * its nominal center. Windows with irregular host-side report timing are
 * excluded. This is diagnostic only and does not prove a sensor defect.
 */
object StickTransientDriftAnalyzer {
    private const val WINDOW_MS = 200L
    private const val MIN_SAMPLES_PER_WINDOW = 5
    private const val MIN_STABLE_WINDOWS = 4
    private const val CENTER_RADIUS_LIMIT = 24.0
    private const val MIN_OFFSET = 3.0

    fun analyze(samples: List<DualSenseStickSample>): StickTransientDriftAdvice? {
        if (samples.size < 60) return null
        val allIntervals = samples.zipWithNext().map { (a, b) ->
            if (a.capturedAtNanos > 0L && b.capturedAtNanos > a.capturedAtNanos)
                (b.capturedAtNanos - a.capturedAtNanos) / 1_000_000.0 else null
        }
        val invalidIntervals = allIntervals.count { it == null }
        val maximumInvalidIntervals = maxOf(3, (allIntervals.size * 0.05).toInt())
        if (invalidIntervals > maximumInvalidIntervals) return null
        val intervals = allIntervals.filterNotNull().sorted()
        if (intervals.size < 30) return null
        val medianInterval = median(intervals)
        if (medianInterval <= 0.0) return null
        val firstTime = samples.firstOrNull { it.capturedAtNanos > 0L }?.capturedAtNanos ?: return null
        val gapWindowIndices = mutableSetOf<Long>()
        samples.zipWithNext().forEach { (a, b) ->
            if (a.capturedAtNanos > 0L && b.capturedAtNanos > a.capturedAtNanos) {
                val intervalMs = (b.capturedAtNanos - a.capturedAtNanos) / 1_000_000.0
                if (intervalMs > medianInterval * 2.5) {
                    gapWindowIndices += (a.capturedAtNanos - firstTime) / (WINDOW_MS * 1_000_000L)
                    gapWindowIndices += (b.capturedAtNanos - firstTime) / (WINDOW_MS * 1_000_000L)
                }
            }
        }
        val axes = linkedMapOf<String, AxisTransientDrift>()
        val sticks = listOf(
            TransientStickSpec(TransientAxisSpec("LX") { it.leftX }, TransientAxisSpec("LY") { it.leftY }),
            TransientStickSpec(TransientAxisSpec("RX") { it.rightX }, TransientAxisSpec("RY") { it.rightY })
        )
        for (stick in sticks) {
            val x = stick.x.read
            val y = stick.y.read
            val grouped = samples.filter { s ->
                s.capturedAtNanos > 0L &&
                    sqrt((x(s) - 127.5) * (x(s) - 127.5) + (y(s) - 127.5) * (y(s) - 127.5)) <= CENTER_RADIUS_LIMIT
            }.groupBy { (it.capturedAtNanos - firstTime) / (WINDOW_MS * 1_000_000L) }
            for (axis in listOf(stick.x, stick.y)) {
                val axisName = axis.name
                val value = axis.read
                val medians = mutableListOf<Double>()
                var timingExcluded = 0
                grouped.forEach { (windowIndex, window) ->
                    if (window.size < MIN_SAMPLES_PER_WINDOW) return@forEach
                    val ordered = window.sortedBy { it.capturedAtNanos }
                    val hasGap = windowIndex in gapWindowIndices || ordered.zipWithNext().any { (a, b) ->
                        (b.capturedAtNanos - a.capturedAtNanos) / 1_000_000.0 > medianInterval * 2.5
                    }
                    if (hasGap) {
                        timingExcluded++
                    } else {
                        medians += median(ordered.map { value(it).toDouble() }.sorted())
                    }
                }
                if (medians.size < MIN_STABLE_WINDOWS) {
                    axes[axisName] = AxisTransientDrift(
                        medians.size, 0, if (medians.isEmpty()) 0.0 else median(medians.sorted()),
                        0.0, 0.0, timingExcluded, TransientDriftStatus.INSUFFICIENT_DATA
                    )
                } else {
                    val baseline = median(medians.sorted())
                    val mad = median(medians.map { abs(it - baseline) }.sorted())
                    val threshold = maxOf(MIN_OFFSET, 4.0 * mad)
                    val outliers = medians.count { abs(it - baseline) >= threshold }
                    val maxDeviation = medians.maxOf { abs(it - baseline) }
                    axes[axisName] = AxisTransientDrift(
                        medians.size, outliers, baseline, mad, maxDeviation, timingExcluded,
                        if (outliers > 0) TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET
                        else TransientDriftStatus.NO_TRANSIENT_OFFSET
                    )
                }
            }
        }
        return StickTransientDriftAdvice(
            samples.size, medianInterval, invalidIntervals, axes,
            "يرصد هذا التحليل اختلاف وسيط نوافذ قصيرة عندما تكون العصا قريبة من المركز، ويستبعد النوافذ ذات فجوات توقيت USB الكبيرة. الفواصل الزمنية غير الصالحة: $invalidIntervals. إذا زادت عن 5% تقريبًا تُرفض اللقطة. النتيجة مؤشر احتمالي وليست إثباتًا لعطل المستشعر؛ كما أن توقيت USB يصف وصول التقارير إلى الهاتف فقط."
        )
    }

    private fun median(sorted: List<Double>): Double {
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2.0 else sorted[middle]
    }
}
