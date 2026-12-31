package com.platinelab.controller

import kotlin.math.abs

enum class StickOptimizationPriority { INFO, REVIEW, ACTION }
data class StickOptimizationFinding(val code: String, val priority: StickOptimizationPriority, val axes: List<String>, val evidence: String, val recommendation: String)
data class StickOptimizationAdvice(val findings: List<StickOptimizationFinding>, val readOnly: Boolean = true)

/** Evidence-based read-only guidance. No score and no controller writes. */
object StickCalibrationOptimizationAdvisor {
    fun analyze(range: StickSweepRangeAdvice?, angular: DualStickAngularCoverageAdvice?, motion: StickMotionQualityAdvice?, center: StickCalibrationAdvice? = null, returnRepeatability: StickReturnRepeatabilityResult? = null, profileComparison: StickMotionProfileComparison? = null, transientDrift: StickTransientDriftAdvice? = null, transientDriftRepeatability: StickTransientDriftRepeatabilityAdvice? = null, sessionDrift: StickSessionDriftAdvice? = null, sessionDriftRepeatability: StickSessionDriftRepeatabilityAdvice? = null, centerRepeatability: StickCenterOffsetRepeatabilityAdvice? = null): StickOptimizationAdvice {
        val findings = mutableListOf<StickOptimizationFinding>()
        if (center != null) {
            val axisEstimates = listOf(
                "LX" to center.leftX, "LY" to center.leftY,
                "RX" to center.rightX, "RY" to center.rightY
            )
            // Judge each axis from its own stationary spread and noise. A bad
            // capture on one stick must not erase trustworthy evidence on another.
            val trustworthy = axisEstimates.filter { (_, estimate) ->
                estimate.isTrustworthyStationaryCaptureAxis()
            }
            val untrustworthy = axisEstimates.filterNot { it in trustworthy }.map { it.first }
            val offsetAxes = trustworthy.filter {
                abs(it.second.offsetFromNominal) >= StickCalibrationAdvice.CENTER_OFFSET_THRESHOLD
            }.map { it.first }
            if (offsetAxes.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "CENTER_OFFSET", StickOptimizationPriority.REVIEW, offsetAxes,
                    "اختبار واحد؛ اختبار ثبات؛ عينات=" + center.sampleCount +
                        "؛ تفاصيل المحاور=" + trustworthy.filter { it.first in offsetAxes }.sortedBy { it.first }.joinToString(" | ") { (axis, estimate) ->
                            "${axis}: الوسيط=${estimate.median}؛ الانحراف=${estimate.offsetFromNominal}؛ MAD=${estimate.medianAbsoluteDeviation}؛ المدى=${estimate.range}"
                        } +
                        "؛ المحاور الصالحة=" + trustworthy.map { it.first }.joinToString(),
                    "ظهر انحراف في المحاور الصالحة إحصائيًا فقط. كرر اختبار الثبات في جلسات مستقلة وتأكد من تكرر الانحراف على المحور نفسه قبل التفكير في معايرة المركز."
                )
            }
            if (untrustworthy.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "CENTER_CAPTURE_NOT_TRUSTWORTHY", StickOptimizationPriority.REVIEW,
                    untrustworthy,
                    "بيانات غير كافية الثبات لهذه المحاور؛ " + untrustworthy.joinToString(),
                    "أعد اختبار الثبات لهذه المحاور واترك العصوين دون لمس. لا تستخدم بياناتها لاتخاذ قرار معايرة."
                )
            }
        }
        if (centerRepeatability != null) {
            val repeated = centerRepeatability.axes.filterValues { it.status == CenterOffsetRepeatabilityStatus.REPEATED_OFFSET }
            val isolated = centerRepeatability.axes.filterValues { it.status == CenterOffsetRepeatabilityStatus.ISOLATED_OFFSET }
            val inconsistent = centerRepeatability.axes.filterValues { it.status == CenterOffsetRepeatabilityStatus.DIRECTION_INCONSISTENT }
            if (repeated.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "REPEATED_STATIONARY_CENTER_OFFSET", StickOptimizationPriority.REVIEW, repeated.keys.sorted(),
                    repeated.toSortedMap().map { (axis, value) ->
                        "$axis: ${value.affectedCaptureCount}/${value.validCaptureCount} اختبارات صالحة؛ موجب=${value.positiveOffsetCount}؛ سالب=${value.negativeOffsetCount}؛ وسيط مقدار الانحراف المطلق=${value.medianAbsoluteOffset} وحدة محور؛ تشتت المقدار (أقصى-أدنى)=${value.absoluteOffsetRange} وحدة محور"
                    }.joinToString(" | "),
                    "تكرر انحراف المركز في الاتجاه نفسه عبر اختبارات ثبات مستقلة. أعد التحقق ثم راجع المعايرة المدعومة؛ هذا مؤشر مراجعة وليس إثباتًا لعطل، ولا تُعدّل القيم تلقائيًا."
                )
            }
            // A repeated historical offset is only a calibration-review candidate
            // when the latest independent stationary capture is also trustworthy
            // and confirms the same axis and direction. This remains read-only.
            val currentAxisEstimates = center?.let {
                mapOf("LX" to it.leftX, "LY" to it.leftY, "RX" to it.rightX, "RY" to it.rightY)
            }.orEmpty()
            val candidateAxes = repeated.filter { (axis, evidence) ->
                val estimate = currentAxisEstimates[axis] ?: return@filter false
                val currentCaptureIsTrustworthy =
                    center != null &&
                    center.sampleCount >= StickCalibrationAdvice.MIN_SAMPLES &&
                    center.confidence.isFinite() &&
                    center.confidence >= StickCalibrationAdvice.MIN_CORRECTION_CONFIDENCE &&
                    estimate.isTrustworthyStationaryCaptureAxis() &&
                    abs(estimate.offsetFromNominal) >= StickCalibrationAdvice.CENTER_OFFSET_THRESHOLD
                val sameDirection =
                    (evidence.positiveOffsetCount >= 2 && estimate.offsetFromNominal > 0.0) ||
                    (evidence.negativeOffsetCount >= 2 && estimate.offsetFromNominal < 0.0)
                currentCaptureIsTrustworthy && sameDirection
            }
            if (candidateAxes.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "CENTER_CALIBRATION_REVIEW_CANDIDATE",
                    StickOptimizationPriority.REVIEW,
                    candidateAxes.keys.sorted(),
                    candidateAxes.toSortedMap().map { (axis, evidence) ->
                        val estimate = currentAxisEstimates.getValue(axis)
                        "\$axis: تكرر الانحراف في ${evidence.affectedCaptureCount}/${evidence.validCaptureCount} اختبارات مستقلة، والاختبار الثابت الأخير يؤكد الاتجاه نفسه بانحراف=${estimate.offsetFromNominal}"
                    }.joinToString(" | "),
                    "توافقت الاختبارات المستقلة مع قراءة ثبات حديثة موثوقة على المحور والاتجاه نفسيهما. هذه أهلية لمراجعة المعايرة المدعومة فقط؛ لا تنفذ تصحيحًا تلقائيًا، وتحقق من بروتوكول الحفظ وإعادة القراءة بعد إعادة الاتصال قبل اعتماد أي تغيير."
                )
            }
            if (isolated.isNotEmpty()) findings += StickOptimizationFinding(
                "ISOLATED_STATIONARY_CENTER_OFFSET", StickOptimizationPriority.INFO, isolated.keys.sorted(),
                isolated.keys.sorted().joinToString(),
                "الانحراف لم يتكرر بما يكفي؛ استمر في جمع اختبارات مستقلة قبل اتخاذ قرار."
            )
            if (inconsistent.isNotEmpty()) findings += StickOptimizationFinding(
                "DIRECTION_INCONSISTENT_STATIONARY_CENTER_OFFSET", StickOptimizationPriority.REVIEW, inconsistent.keys.sorted(),
                inconsistent.keys.sorted().joinToString(),
                "ظهرت انحرافات في اتجاهين متعاكسين على المحور نفسه؛ لا تعتبرها انحرافًا ثابتًا ولا تغيّر المعايرة بناءً عليها."
            )
        }
        if (range != null) {
            for ((name, status, axes) in listOf(Triple("left", range.leftStatus, listOf("LX", "LY")), Triple("right", range.rightStatus, listOf("RX", "RY")))) {
                if (status == StickSweepStatus.INCOMPLETE_SWEEP) findings += StickOptimizationFinding("INCOMPLETE_RANGE_CAPTURE", StickOptimizationPriority.REVIEW, axes,
                    name + " stick did not reach minimum directional travel.", "أعد المسح بحركة دائرية كاملة؛ المسح الناقص لا يثبت وجود عطل.")
                if (status == StickSweepStatus.ASYMMETRIC_SWEEP) {
                    val affected = axes.filter { axis -> when (axis) { "LX" -> range.leftX.imbalanceRatio; "LY" -> range.leftY.imbalanceRatio; "RX" -> range.rightX.imbalanceRatio; else -> range.rightY.imbalanceRatio } > StickSweepRangeAnalyzer.MAX_IMBALANCE_RATIO }
                    findings += StickOptimizationFinding("DIRECTIONAL_RANGE_IMBALANCE", StickOptimizationPriority.REVIEW, affected, "اختلاف المدى الاتجاهي في " + affected.joinToString(),
                        "كرر المسح للتأكد؛ إذا تكرر في مسح كامل افحص العصا قبل تغيير قيم المعايرة.")
                }
            }
        }
        if (angular != null) for ((name, coverage, axes) in listOf(Triple("left", angular.left, listOf("LX", "LY")), Triple("right", angular.right, listOf("RX", "RY")))) {
            if (coverage.status == StickAngularCoverageStatus.ANGULAR_GAPS || coverage.status == StickAngularCoverageStatus.INCOMPLETE_ANGULAR_COVERAGE || coverage.status == StickAngularCoverageStatus.CENTER_ONLY || coverage.status == StickAngularCoverageStatus.INSUFFICIENT_DATA)
                findings += StickOptimizationFinding("ANGULAR_COVERAGE_GAPS", StickOptimizationPriority.REVIEW, axes,
                    name + " coverage=" + coverage.coveredSectorCount + "/" + coverage.sectorCount + "; missing=" + coverage.missingSectorIndices.joinToString(),
                    "أعد المسح وغطِّ الدائرة كاملة، خصوصًا القطاعات الناقصة.")
        }
        if (motion?.status == StickTransitionStatus.IRREGULAR_TRANSITIONS) {
            val axes = listOf("LX" to motion.leftX, "LY" to motion.leftY, "RX" to motion.rightX, "RY" to motion.rightY)
                .filter { it.second.spikeCount >= 3 && it.second.spikeRatio >= 0.02 }.map { it.first }
            findings += StickOptimizationFinding("MOTION_TRANSITION_OUTLIERS", StickOptimizationPriority.REVIEW, axes,
                "قفزات متكررة في المحاور: " + axes.joinToString(),
                "أعد الاختبار بوتيرة ثابتة؛ الحركة السريعة المقصودة قد تنتج قفزات ولا تثبت وحدها وجود خلل.")
        }
        motion?.sampleTiming?.takeIf { it.intervalCount >= StickMotionProfileComparisonAnalyzer.MIN_TIMING_INTERVALS }?.let { t ->
            findings += StickOptimizationFinding("USB_REPORT_TIMING_CONTEXT", StickOptimizationPriority.INFO, emptyList(),
                "median=" + t.medianIntervalMs + "ms; p95=" + t.p95IntervalMs + "ms; MAD=" + t.medianAbsoluteDeviationMs + "ms; max=" + t.maxIntervalMs + "ms; longGaps=" + t.longGapCount + "; invalidIntervals=" + t.invalidIntervalCount + "; jitter=" + t.jitterPercent + "%; intervals=" + t.intervalCount,
                "هذه فواصل وصول تقارير USB إلى الهاتف فقط؛ لا تقيس زمن استجابة اليد الداخلي أو تأخر اللعبة.")
        }
        if (returnRepeatability != null) when (returnRepeatability.status) {
            StickReturnRepeatabilityStatus.REPEATED_OFFSET -> {
                val affectedAxes = returnRepeatability.axes.filterValues {
                    it.offsetCycles > 0
                }
                val repeatedAxes = affectedAxes.filterValues {
                    maxOf(it.positiveOffsetCycles, it.negativeOffsetCycles) >= 2
                }
                val axes = repeatedAxes.keys.sorted()
                val axisEvidence = affectedAxes.toSortedMap().map { (axis, value) ->
                    "$axis: موجب=${value.positiveOffsetCycles}/${returnRepeatability.validCycles}؛ سالب=${value.negativeOffsetCycles}/${returnRepeatability.validCycles}؛ إجمالي الدورات المتأثرة=${value.offsetCycles}؛ متوسط الفرق=${value.meanDelta}؛ أقصى فرق مطلق=${value.maxAbsoluteDelta}"
                }.joinToString(" | ")
                findings += StickOptimizationFinding(
                    "REPEATED_RETURN_OFFSET", StickOptimizationPriority.ACTION, axes,
                    "دورات صالحة=${returnRepeatability.validCycles}/${returnRepeatability.totalCycles}؛ دورات ظهر فيها انحراف=${returnRepeatability.offsetCycles}؛ تفاصيل المحاور: $axisEvidence",
                    "أعد اختبار الرجوع للمحاور المحددة؛ راجع اتجاه الانحراف وعدد مرات تكراره لكل محور. إذا استمر في دورات مستقلة، افحص الآلية الميكانيكية قبل أي تعديل."
                )
            }
            StickReturnRepeatabilityStatus.INTERMITTENT_OFFSET -> {
                val affectedAxes = returnRepeatability.axes.filterValues { it.offsetCycles > 0 }
                val axisEvidence = affectedAxes.toSortedMap().map { (axis, value) ->
                    "$axis: موجب=${value.positiveOffsetCycles}/${returnRepeatability.validCycles}؛ سالب=${value.negativeOffsetCycles}/${returnRepeatability.validCycles}؛ إجمالي الدورات المتأثرة=${value.offsetCycles}؛ متوسط الفرق=${value.meanDelta}؛ أقصى فرق مطلق=${value.maxAbsoluteDelta}"
                }.joinToString(" | ")
                findings += StickOptimizationFinding(
                    "INTERMITTENT_RETURN_OFFSET", StickOptimizationPriority.REVIEW, affectedAxes.keys.sorted(),
                    "دورات صالحة=${returnRepeatability.validCycles}/${returnRepeatability.totalCycles}؛ ${returnRepeatability.explanation} تفاصيل المحاور: $axisEvidence",
                    "نفّذ دورات رجوع إضافية متطابقة، وراقب المحور واتجاه الفرق في كل دورة لتحديد ما إذا كان الانحراف يتكرر."
                )
            }
            else -> Unit
        }
        if (transientDrift != null) {
            val affected = transientDrift.axes.filterValues {
                it.status == TransientDriftStatus.POSSIBLE_TRANSIENT_OFFSET
            }
            if (affected.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "POSSIBLE_TRANSIENT_CENTER_OFFSET", StickOptimizationPriority.REVIEW,
                    affected.keys.sorted(),
                    affected.toSortedMap().map { (axis, value) ->
                        "$axis: نوافذ شاذة=${value.outlierWindowCount}/${value.stableWindowCount}؛ أقصى فرق=${value.maximumDeviation}؛ نوافذ مستبعدة زمنيًا=${value.timingExcludedWindowCount}"
                    }.joinToString(" | "),
                    "أعد اختبار الثبات قرب المركز عدة مرات، وتحقق من انتظام وصول تقارير USB. لا تنفذ معايرة تلقائية اعتمادًا على هذا المؤشر وحده."
                )
            }
        }
        if (transientDriftRepeatability != null) {
            val repeated = transientDriftRepeatability.axes.filterValues {
                it.status == TransientDriftRepeatabilityStatus.REPEATED_OFFSET
            }
            val isolated = transientDriftRepeatability.axes.filterValues {
                it.status == TransientDriftRepeatabilityStatus.ISOLATED_OFFSET
            }
            if (repeated.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "REPEATED_TRANSIENT_CENTER_OFFSET", StickOptimizationPriority.REVIEW,
                    repeated.keys.sorted(),
                    repeated.toSortedMap().map { (axis, value) ->
                        "$axis: ظهر المؤشر في ${value.affectedCaptureCount} من ${value.validCaptureCount} اختبارات صالحة (${value.captureCount} إجمالًا)"
                    }.joinToString(" | "),
                    "تكرر الانحراف المتقطع على المحور نفسه عبر اختبارات مستقلة. أعد اختبار المركز الثابت والرجوع، وافحص ثبات اليد ميكانيكيًا قبل أي تعديل. هذا لا يثبت وحده تلف المستشعر."
                )
            }
            if (isolated.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "ISOLATED_TRANSIENT_CENTER_OFFSET", StickOptimizationPriority.INFO,
                    isolated.keys.sorted(),
                    isolated.toSortedMap().map { (axis, value) ->
                        "$axis: ظهر مرة واحدة من ${value.captureCount} اختبارات"
                    }.joinToString(" | "),
                    "المؤشر ظهر في اختبار واحد فقط حتى الآن؛ أعد القياس في جلسات مستقلة قبل اتخاذ أي قرار معايرة."
                )
            }
        }

        if (sessionDrift != null) {
            val transient = sessionDrift.axes.filterValues { it.status == SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT }
            if (transient.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "POSSIBLE_TRANSIENT_SESSION_SHIFT", StickOptimizationPriority.REVIEW,
                    transient.keys.sorted(),
                    transient.toSortedMap().map { (axis, value) ->
                        "$axis: تغير نهاية الجلسة لم يستمر بالاتجاه نفسه في نافذتي التحقق؛ delta=${value.delta}"
                    }.joinToString("; "),
                    "ظهر تغير قرب نهاية التسجيل لكنه لم يثبت استمراره في نافذتين متتاليتين. أعد اختبار الثبات دون لمس العصا قبل اعتباره انحرافًا مستمرًا."
                )
            }
            val shifted = sessionDrift.axes.filterValues { it.status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT }
            if (shifted.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "POSSIBLE_SESSION_CENTER_SHIFT", StickOptimizationPriority.REVIEW,
                    shifted.keys.sorted(),
                    shifted.toSortedMap().map { (axis, value) ->
                        "$axis: بداية=${value.startMedian}؛ نهاية=${value.endMedian}؛ الفرق=${value.delta}"
                    }.joinToString(" | "),
                    "ظهر تغير بين بداية ونهاية التسجيل قرب المركز. أعد الاختبار بعد راحة قصيرة وبظروف مماثلة؛ لا تنفذ معايرة تلقائية. قد تؤثر الحرارة أو طريقة الإمساك في النتيجة."
                )
            }
        }
        if (sessionDriftRepeatability != null) {
            val repeated = sessionDriftRepeatability.axes.filterValues {
                it.status == SessionDriftRepeatabilityStatus.REPEATED_SHIFT
            }
            val isolated = sessionDriftRepeatability.axes.filterValues {
                it.status == SessionDriftRepeatabilityStatus.ISOLATED_SHIFT
            }
            val inconsistent = sessionDriftRepeatability.axes.filterValues {
                it.status == SessionDriftRepeatabilityStatus.DIRECTION_INCONSISTENT
            }
            if (repeated.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "REPEATED_SESSION_CENTER_SHIFT", StickOptimizationPriority.REVIEW,
                    repeated.keys.sorted(),
                    repeated.toSortedMap().map { (axis, value) ->
                        "$axis: ظهر التغير في ${value.affectedCaptureCount} من ${value.validCaptureCount} جلسات صالحة (${value.captureCount} إجمالًا)"
                    }.joinToString(" | "),
                    "تكرر تغير المركز على المحور نفسه عبر جلسات مستقلة محفوظة لهذه اليد. أعد اختبار الثبات بعد راحة قصيرة وافحص ظروف الاستخدام؛ لا تنفذ معايرة تلقائية، فهذا لا يثبت وحده تلف المستشعر."
                )
            }
            if (inconsistent.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "DIRECTION_INCONSISTENT_SESSION_CENTER_SHIFT", StickOptimizationPriority.REVIEW,
                    inconsistent.keys.sorted(),
                    inconsistent.toSortedMap().map { (axis, value) ->
                        "${axis}: تغير المركز ظهر في اتجاهات متعاكسة عبر ${value.affectedCaptureCount} من ${value.validCaptureCount} جلسات صالحة"
                    }.joinToString(" | "),
                    "نتائج هذا المحور غير متسقة الاتجاه؛ لا تصنفها كانجراف متكرر. أعد الاختبارات بظروف ومدة راحة متشابهة قبل أي استنتاج."
                )
            }
            if (isolated.isNotEmpty()) {
                findings += StickOptimizationFinding(
                    "ISOLATED_SESSION_CENTER_SHIFT", StickOptimizationPriority.INFO,
                    isolated.keys.sorted(),
                    isolated.toSortedMap().map { (axis, value) ->
                        "$axis: ظهر التغير في جلسة واحدة من ${value.validCaptureCount} جلسات صالحة"
                    }.joinToString(" | "),
                    "التغير لم يتكرر حتى الآن؛ اجمع جلسات مستقلة إضافية قبل اتخاذ قرار معايرة."
                )
            }
        }
        if (profileComparison != null) {
            val axisEvidence = profileComparison.axes.toSortedMap().map { (axis, delta) ->
                "$axis: مدى سالب=${delta.negativeReachDelta}؛ مدى موجب=${delta.positiveReachDelta}؛ تغير عدم التماثل=${delta.imbalancePercentDelta} نقطة مئوية؛ تغير الامتداد=${delta.spanDelta}؛ وسيط خطوة الحركة=${delta.medianStepDelta}؛ P95=${delta.p95StepDelta}؛ MAD=${delta.stepMadDelta}؛ نسبة القفزات=${delta.spikeRatioDelta}"
            }
            val evidence = axisEvidence.joinToString(" | ") +
                "؛ التغطية اليسرى=${profileComparison.leftCoveragePercentDelta} نقطة مئوية" +
                "؛ التغطية اليمنى=${profileComparison.rightCoveragePercentDelta} نقطة مئوية" +
                "؛ فاصل USB الوسيط=${profileComparison.medianReportIntervalMsDelta}ms" +
                "؛ P95=${profileComparison.p95ReportIntervalMsDelta}ms" +
                "؛ MAD=${profileComparison.reportIntervalMadMsDelta}ms"
            findings += StickOptimizationFinding(
                "BEFORE_AFTER_PROFILE_DELTAS", StickOptimizationPriority.INFO, profileComparison.axes.keys.sorted(), evidence,
                "هذه فروق رقمية مستقلة وليست حكمًا إجماليًا: زيادة المدى ليست دائمًا تحسنًا، وانخفاض عدم التماثل قد يكون أفضل. مؤشرات خطوة الحركة تصف تغير العينات المتتالية وتتأثر بسرعة تحريكك؛ لا تثبت وحدها سلاسة ميكانيكية أو سرعة استجابة. قارن كل محور وكرر الاختبار بالشروط نفسها. فروق USB تخص وصول التقارير إلى الهاتف ولا تقيس زمن استجابة اليد أو اللعبة."
            )
        }
        return StickOptimizationAdvice(findings)
    }
}
