package com.platinelab.controller

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class AndroidHidBridge(
    private val activity: Activity,
    private val webView: WebView
) {
    private val usbManager = activity.getSystemService(Context.USB_SERVICE) as UsbManager
    private val permissionAction = activity.packageName + ".USB_PERMISSION"
    private var pendingDevice: UsbDevice? = null
    private var connection: UsbDeviceConnection? = null
    private var activeInterface: UsbInterface? = null
    private var inputEndpoint: UsbEndpoint? = null
    private var outputEndpoint: UsbEndpoint? = null
    private var pollThread: Thread? = null
    private val polling = AtomicBoolean(false)
    // Serialize USB control and endpoint I/O on the shared UsbDeviceConnection.
    private val usbIoLock = Any()
    @Volatile private var lastFeatureRead = "No feature report read yet"
    @Volatile private var lastFeatureWrite = "No feature report sent yet"
    private val featureTrace = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val stickSamples = ArrayDeque<DualSenseStickSample>()
    @Volatile private var stickDiagnosticActive = false
    @Volatile private var stickMotionDiagnosticActive = false
    @Volatile private var stickDiagnosticStartedAt = 0L
    private var stickReturnBaseline: List<DualSenseStickSample> = emptyList()
    @Volatile private var stickReturnPhase = 0
    @Volatile private var lastCompletedCenterAdvice: StickCalibrationAdvice? = null
    private val completedStickReturnCycles = mutableListOf<StickReturnResult>()
    @Volatile private var stickReturnResultRecorded = false
    @Volatile private var completedStickReturnControllerKey: String? = null
    @Volatile private var lastCompletedCenterControllerKey: String? = null
    @Volatile private var lastCompletedMotionProfile: StickMotionProfileSnapshot? = null
    @Volatile private var stickMotionCaptureStartedAtEpochMs: Long = 0L
    @Volatile private var stickSessionCaptureStartedAtEpochMs: Long = 0L
    private val completedTransientDriftCaptures = mutableListOf<TransientDriftCapture>()
    @Volatile private var completedTransientDriftControllerKey: String? = null
    @Volatile private var lastRecordedTransientCaptureAtEpochMs: Long = 0L

    private fun traceFeature(entry: String) {
        val stamped = "${java.time.Instant.now()} | $entry"
        featureTrace.add(stamped)
        while (featureTrace.size > 100) featureTrace.removeAt(0)
    }
    @Volatile private var selectedInterfaceInfo = "Not opened"
    @Volatile private var featureReportLengths: Map<Int, Int> = emptyMap()

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") (intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice)

            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                if (device != null && device.vendorId == 0x054c && device.productId == 0x0ce6) {
                    activity.runOnUiThread {
                        closeDevice()
                        pendingDevice = null
                        webView.evaluateJavascript(
                            "window.__androidHidDisconnected && window.__androidHidDisconnected()", null
                        )
                    }
                }
                return
            }

            if (intent.action != permissionAction) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted && device != null) resolveDevice(device)
            else rejectDevice("لم يتم منح إذن USB")
        }
    }

    init {
        val filter = IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            activity.registerReceiver(permissionReceiver, filter)
        }
    }

    @JavascriptInterface
    fun requestDevice() {
        activity.runOnUiThread {
            val device = findSupportedDevice()
            if (device == null) {
                rejectDevice("لم يتم العثور على يد PlayStation مدعومة. تأكد من توصيلها عبر USB OTG.")
                return@runOnUiThread
            }
            pendingDevice = device
            if (usbManager.hasPermission(device)) {
                resolveDevice(device)
            } else {
                val intent = Intent(permissionAction).setPackage(activity.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(activity, 0, intent, flags)
                usbManager.requestPermission(device, pending)
            }
        }
    }

    private fun findSupportedDevice(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull {
            it.vendorId == 0x054c && it.productId == 0x0ce6
        }

    private fun resolveDevice(device: UsbDevice) {
        val json = JSONObject().apply {
            put("vendorId", device.vendorId)
            put("productId", device.productId)
            put("productName", device.productName ?: "PlayStation Controller")
            put("manufacturerName", device.manufacturerName ?: "Sony")
        }
        val safe = JSONObject.quote(json.toString())
        activity.runOnUiThread {
            webView.evaluateJavascript("window.__resolveAndroidHidDevice && window.__resolveAndroidHidDevice($safe)", null)
        }
    }

    private fun rejectDevice(message: String) {
        val safe = JSONObject.quote(message)
        activity.runOnUiThread {
            webView.evaluateJavascript("window.__rejectAndroidHidDevice && window.__rejectAndroidHidDevice($safe)", null)
        }
    }

    @JavascriptInterface
    fun openDevice(): String {
        val device = pendingDevice ?: findSupportedDevice()
            ?: return "USB: لم يتم العثور على الجهاز المحدد"
        if (!usbManager.hasPermission(device)) return "USB: إذن الوصول غير متوفر"

        closeDevice()
        val conn = usbManager.openDevice(device)
            ?: return "USB: تعذر فتح اتصال الجهاز (openDevice=null)"

        val candidates = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .filter { candidate ->
                candidate.interfaceClass == UsbConstants.USB_CLASS_HID &&
                    (0 until candidate.endpointCount).any {
                        candidate.getEndpoint(it).direction == UsbConstants.USB_DIR_IN
                    }
            }

        if (candidates.isEmpty()) {
            conn.close()
            selectedInterfaceInfo = "No HID interface with IN endpoint; interfaces=${device.interfaceCount}"
            return "USB: لم أجد واجهة HID تحتوي على مدخل IN"
        }

        val failures = mutableListOf<String>()
        for (intf in candidates) {
            val input = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                .firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
            if (input == null) continue

            if (conn.claimInterface(intf, true)) {
                val descriptor = readHidReportDescriptor(conn, intf)
                val lengths = descriptor?.let { parseFeatureReportLengths(it) } ?: emptyMap()
                val requiredIds = setOf(0x20, 0x80, 0x81, 0x82, 0x83)
                if (!lengths.keys.containsAll(requiredIds)) {
                    failures.add("id=${intf.id}: HID report descriptor missing required DualSense feature IDs; lengths=$lengths")
                    conn.releaseInterface(intf)
                    continue
                }

                val output = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                    .firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
                connection = conn
                activeInterface = intf
                inputEndpoint = input
                outputEndpoint = output
                featureReportLengths = lengths
                selectedInterfaceInfo = "interface=${intf.id}, class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}, IN=${input.address}/max=${input.maxPacketSize}, OUT=${output?.address ?: "none"}, featureLengths=$lengths"
                startPolling()
                return "OK"
            } else {
                failures.add("id=${intf.id},class=${intf.interfaceClass},subclass=${intf.interfaceSubclass},protocol=${intf.interfaceProtocol},endpoints=${intf.endpointCount}")
            }
        }

        conn.close()
        selectedInterfaceInfo = "No compatible DualSense HID interface: " + failures.joinToString("; ")
        return "USB: لم أجد واجهة DualSense HID بتقارير المعايرة المطلوبة: " + failures.joinToString(" | ")
    }

    @JavascriptInterface
    fun closeDevice(): Boolean {
        stopPolling()
        synchronized(usbIoLock) {
            val conn = connection
            val intf = activeInterface
            if (conn != null && intf != null) runCatching { conn.releaseInterface(intf) }
            connection = null
            activeInterface = null
            inputEndpoint = null
            outputEndpoint = null
            featureReportLengths = emptyMap()
            runCatching { conn?.close() }
        }
        return true
    }

    // WebHID exposes feature-report payloads without the report-ID byte.
    @JavascriptInterface
    fun receiveFeatureReport(reportId: Int): String {
        val conn = connection ?: return ""
        val intf = activeInterface ?: return ""
        val reportLength = HidFeatureTransfer.findFeatureReportLength(reportId, featureReportLengths)
            ?: run {
                lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} rejected: report ID absent from HID descriptor; $selectedInterfaceInfo"
                return ""
            }
        val request = HidFeatureTransfer.buildGetReport(reportId, intf.id, reportLength)
        val buffer = request.data
        val count = synchronized(usbIoLock) {
            if (connection !== conn || activeInterface !== intf) return@synchronized -1
            conn.controlTransfer(
                request.requestType, request.request, request.value,
                request.index, buffer, buffer.size, 1000
            )
        }
        if (count <= 0) {
            lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} wValue=0x${((0x03 shl 8) or (reportId and 0xff)).toString(16)} returned=$count; $selectedInterfaceInfo"
            return ""
        }
        val reportData = buffer.copyOf(count)
        val hex = reportData.take(64).joinToString(" ") { "%02X".format(it) }
        lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} usbPayload=$count dataLength=${reportData.size} bytes=[$hex]; $selectedInterfaceInfo"
        traceFeature(lastFeatureRead)
        return Base64.encodeToString(reportData, Base64.NO_WRAP)
    }

    /**
     * Starts a read-only five-second capture of raw stick reports.
     * No calibration or NVS commands are sent by this diagnostic.
     */
    @JavascriptInterface
    fun startStickDiagnostic(): Boolean {
        if (stickDiagnosticActive) return false
        // Do not start a timer that can report a misleading empty capture when
        // the physical USB interface is not actually open and polling.
        if (connection == null || activeInterface == null || !polling.get()) return false
        synchronized(stickSamples) {
            if (connection == null || activeInterface == null || !polling.get()) return false
            stickSamples.clear()
            stickReturnBaseline = emptyList()
            stickReturnPhase = 0
            lastCompletedCenterAdvice = null
            lastCompletedMotionProfile = null
            stickSessionCaptureStartedAtEpochMs = System.currentTimeMillis()
            stickDiagnosticStartedAt = SystemClock.elapsedRealtime()
            stickMotionDiagnosticActive = false
            stickDiagnosticActive = true
        }
        return true
    }

    /**
     * Starts an eight-second guided motion capture. This is read-only and
     * records ordinary USB input reports only.
     */
    @JavascriptInterface
    fun startStickMotionDiagnostic(): Boolean {
        if (stickDiagnosticActive) return false
        if (connection == null || activeInterface == null || !polling.get()) return false
        synchronized(stickSamples) {
            if (connection == null || activeInterface == null || !polling.get()) return false
            stickSamples.clear()
            stickReturnBaseline = emptyList()
            stickReturnPhase = 0
            lastCompletedMotionProfile = null
            stickMotionCaptureStartedAtEpochMs = System.currentTimeMillis()
            stickSessionCaptureStartedAtEpochMs = 0L
            stickDiagnosticStartedAt = SystemClock.elapsedRealtime()
            stickMotionDiagnosticActive = true
            stickDiagnosticActive = true
        }
        return true
    }


    /** Starts phase one of a read-only return-to-center test (3s baseline). */
    @JavascriptInterface
    fun startStickReturnBaseline(): Boolean {
        if (stickDiagnosticActive || connection == null || activeInterface == null || !polling.get()) return false
        synchronized(stickSamples) {
            if (stickDiagnosticActive || connection == null || !polling.get()) return false
            stickSamples.clear()
            stickReturnBaseline = emptyList()
            stickReturnPhase = 1
            stickSessionCaptureStartedAtEpochMs = 0L
            stickReturnResultRecorded = false
            lastCompletedMotionProfile = null
            stickMotionDiagnosticActive = false
            stickDiagnosticStartedAt = SystemClock.elapsedRealtime()
            stickDiagnosticActive = true
        }
        return true
    }

    /** Poll phase one; once complete, freezes baseline samples for phase two. */
    @JavascriptInterface
    fun getStickReturnBaselineStatus(): String {
        val count: Int
        val elapsed: Long
        synchronized(stickSamples) {
            elapsed = SystemClock.elapsedRealtime() - stickDiagnosticStartedAt
            if (stickReturnPhase == 1 && elapsed >= 3_000L) {
                stickReturnBaseline = stickSamples.toList()
                stickDiagnosticActive = false
                stickReturnPhase = 2
            }
            count = if (stickReturnPhase == 2) stickReturnBaseline.size else stickSamples.size
        }
        return JSONObject().apply {
            put("complete", stickReturnPhase == 2)
            put("sampleCount", count)
            put("elapsedMs", elapsed)
        }.toString()
    }

    /** Call only after the user has moved the left stick and released it. */
    @JavascriptInterface
    fun startStickReturnAfterRelease(): Boolean {
        if (stickReturnPhase != 2 || stickReturnBaseline.size < StickReturnAnalyzer.MIN_SAMPLES ||
            connection == null || activeInterface == null || !polling.get()) return false
        synchronized(stickSamples) {
            if (stickDiagnosticActive || stickReturnPhase != 2) return false
            stickSamples.clear()
            stickDiagnosticStartedAt = SystemClock.elapsedRealtime()
            stickReturnPhase = 3
            stickSessionCaptureStartedAtEpochMs = 0L
            stickDiagnosticActive = true
        }
        return true
    }

    /** Returns the comparison after a 3s post-release capture. */
    @JavascriptInterface
    fun getStickReturnDiagnostic(): String {
        val returned: List<DualSenseStickSample>
        val baseline: List<DualSenseStickSample>
        val elapsed: Long
        synchronized(stickSamples) {
            elapsed = SystemClock.elapsedRealtime() - stickDiagnosticStartedAt
            if (stickReturnPhase == 3 && elapsed >= 3_000L) {
                stickDiagnosticActive = false
                stickReturnPhase = 4
            }
            baseline = stickReturnBaseline
            returned = stickSamples.toList()
        }
        if (stickReturnPhase != 4) return JSONObject().apply {
            put("complete", false)
            put("sampleCount", returned.size)
            put("elapsedMs", elapsed)
        }.toString()
        val result = StickReturnAnalyzer.analyze(baseline, returned)
        synchronized(stickSamples) {
            if (!stickReturnResultRecorded) {
                val controllerKey = controllerBaselineKey()
                if (controllerKey != null) synchronized(completedStickReturnCycles) {
                    if (completedStickReturnControllerKey != controllerKey) {
                        completedStickReturnCycles.clear()
                        completedStickReturnControllerKey = controllerKey
                    }
                    completedStickReturnCycles.add(result)
                    while (completedStickReturnCycles.size > 12) completedStickReturnCycles.removeAt(0)
                }
                stickReturnResultRecorded = true
            }
        }
        return JSONObject().apply {
            put("complete", true)
            put("status", result.status.name)
            put("baselineSamples", result.sampleCountBaseline)
            put("returnSamples", result.sampleCountReturn)
            put("explanation", result.explanation)
            put("axes", JSONObject().apply {
                result.axes.forEach { (name, axis) ->
                    put(name, JSONObject().apply {
                        put("baselineMedian", axis.baselineMedian)
                        put("returnMedian", axis.returnMedian)
                        put("delta", axis.delta)
                    })
                }
            })
        }.toString()
    }

    @JavascriptInterface
    fun getStickMotionDiagnostic(): String {
        val snapshot: List<DualSenseStickSample>
        val elapsed: Long
        synchronized(stickSamples) {
            snapshot = stickSamples.toList()
            elapsed = SystemClock.elapsedRealtime() - stickDiagnosticStartedAt
            if (elapsed >= 8_000L) {
                stickDiagnosticActive = false
                stickMotionDiagnosticActive = false
            }
        }
        val axes = listOf(
            "LX" to snapshot.map { it.leftX },
            "LY" to snapshot.map { it.leftY },
            "RX" to snapshot.map { it.rightX },
            "RY" to snapshot.map { it.rightY }
        )
        val axisJson = JSONObject()
        axes.forEach { (name, values) ->
            if (values.isNotEmpty()) {
                val low = values.minOrNull() ?: 0
                val high = values.maxOrNull() ?: 0
                val negativeTravel = (127.5 - low).coerceAtLeast(0.0)
                val positiveTravel = (high - 127.5).coerceAtLeast(0.0)
                val total = negativeTravel + positiveTravel
                axisJson.put(name, JSONObject().apply {
                    put("min", low)
                    put("max", high)
                    put("range", high - low)
                    put("negativeTravel", negativeTravel)
                    put("positiveTravel", positiveTravel)
                    val movementObserved = (high - low) >= 16
                put("movementObserved", movementObserved)
                put("asymmetryPercent", if (movementObserved && total > 0.0) (kotlin.math.abs(positiveTravel - negativeTravel) / total) * 100.0 else JSONObject.NULL)
                })
            }
        }
        val radial = snapshot.map { sample ->
            val dx = sample.leftX - 127.5
            val dy = sample.leftY - 127.5
            kotlin.math.sqrt(dx * dx + dy * dy)
        }
        val activeSamples = radial.count { it >= 16.0 }
        val sectors = snapshot.mapNotNull { sample ->
            val dx = sample.leftX - 127.5
            val dy = sample.leftY - 127.5
            if (kotlin.math.sqrt(dx * dx + dy * dy) < 16.0) null
            else {
                val angle = (kotlin.math.atan2(dy, dx) + 2.0 * Math.PI) % (2.0 * Math.PI)
                (angle / (Math.PI / 4.0)).toInt().coerceIn(0, 7)
            }
        }.toSet().size
        val rangeAdvice = StickSweepRangeAnalyzer.analyze(snapshot)
        val angularAdvice = StickAngularCoverageAnalyzer.analyze(snapshot)
        val motionQuality = StickMotionQualityAnalyzer.analyze(snapshot)
        val movementProtocol = StickMotionQualityAnalyzer.analyzeMovementProtocol(snapshot)
        val transientDrift = StickTransientDriftAnalyzer.analyze(snapshot)
        val currentTransientControllerKey = controllerBaselineKey()
        if (elapsed >= 8_000L && transientDrift != null &&
            stickMotionCaptureStartedAtEpochMs > 0L && currentTransientControllerKey != null &&
            lastRecordedTransientCaptureAtEpochMs != stickMotionCaptureStartedAtEpochMs) {
            synchronized(completedTransientDriftCaptures) {
                if (completedTransientDriftControllerKey != currentTransientControllerKey) {
                    completedTransientDriftCaptures.clear()
                    completedTransientDriftControllerKey = currentTransientControllerKey
                }
                if (lastRecordedTransientCaptureAtEpochMs != stickMotionCaptureStartedAtEpochMs) {
                    completedTransientDriftCaptures.add(
                        TransientDriftCapture(stickMotionCaptureStartedAtEpochMs, transientDrift)
                    )
                    while (completedTransientDriftCaptures.size > 5) completedTransientDriftCaptures.removeAt(0)
                    lastRecordedTransientCaptureAtEpochMs = stickMotionCaptureStartedAtEpochMs
                }
            }
        }
        val transientRepeatability = if (currentTransientControllerKey != null) {
            synchronized(completedTransientDriftCaptures) {
                if (completedTransientDriftControllerKey == currentTransientControllerKey)
                    StickTransientDriftRepeatabilityAnalyzer.analyze(completedTransientDriftCaptures.toList())
                else null
            }
        } else null
        val motionProfile = StickMotionProfileComparisonAnalyzer.createSnapshot(
            rangeAdvice, angularAdvice, motionQuality, stickMotionCaptureStartedAtEpochMs
        )
        if (elapsed >= 8_000L && motionProfile != null) lastCompletedMotionProfile = motionProfile
        return JSONObject().apply {
            put("sampleCount", snapshot.size)
            put("elapsedMs", elapsed)
            put("complete", elapsed >= 8_000L)
            put("axes", axisJson)
            put("leftStickActiveSamples", activeSamples)
            put("leftStickDirectionSectors", sectors)
            put("leftStickMaxRadius", radial.maxOrNull() ?: 0.0)
            put("rangeAssessment", if (rangeAdvice == null) JSONObject.NULL else JSONObject().apply {
                put("leftStatus", rangeAdvice.leftStatus.name)
                put("rightStatus", rangeAdvice.rightStatus.name)
                put("explanation", rangeAdvice.explanation)
                put("axes", JSONObject().apply {
                    put("LX", rangeAxisJson(rangeAdvice.leftX))
                    put("LY", rangeAxisJson(rangeAdvice.leftY))
                    put("RX", rangeAxisJson(rangeAdvice.rightX))
                    put("RY", rangeAxisJson(rangeAdvice.rightY))
                })
            })
            put("angularCoverage", if (angularAdvice == null) JSONObject.NULL else JSONObject().apply {
                put("left", angularCoverageJson(angularAdvice.left))
                put("right", angularCoverageJson(angularAdvice.right))
            })
            put("motionQuality", if (motionQuality == null) JSONObject.NULL else JSONObject().apply {
                put("status", motionQuality.status.name)
                put("sampleCount", motionQuality.sampleCount)
                put("explanation", motionQuality.explanation)
                put("sampleTiming", motionQuality.sampleTiming?.let { timing -> JSONObject().apply {
                    put("intervalCount", timing.intervalCount)
                    put("medianIntervalMs", timing.medianIntervalMs)
                    put("p95IntervalMs", timing.p95IntervalMs)
                    put("medianAbsoluteDeviationMs", timing.medianAbsoluteDeviationMs)
                    put("maxIntervalMs", timing.maxIntervalMs)
                    put("longGapCount", timing.longGapCount)
                    put("invalidIntervalCount", timing.invalidIntervalCount)
                    put("jitterPercent", timing.jitterPercent)
                } } ?: JSONObject.NULL)
                put("axes", JSONObject().apply {
                    put("LX", transitionQualityJson(motionQuality.leftX))
                    put("LY", transitionQualityJson(motionQuality.leftY))
                    put("RX", transitionQualityJson(motionQuality.rightX))
                    put("RY", transitionQualityJson(motionQuality.rightY))
                })
            })
            put("movementProtocol", movementProtocol?.let { protocol -> JSONObject().apply {
                put("sampleCount", protocol.sampleCount)
                put("timedIntervalCount", protocol.timedIntervalCount)
                put("explanation", protocol.explanation)
                put("axes", JSONObject().apply {
                    protocol.axes.forEach { (name, axis) ->
                        put(name, JSONObject().apply {
                            put("medianUnitsPerSecond", axis.medianUnitsPerSecond)
                            put("p95UnitsPerSecond", axis.p95UnitsPerSecond)
                            put("stationaryRatio", axis.stationaryRatio)
                            put("directionReversalCount", axis.directionReversalCount)
                            put("abruptChangeCount", axis.abruptChangeCount)
                            put("validIntervalCount", axis.validIntervalCount)
                            put("band", axis.band.name)
                        })
                    }
                })
                put("phases", JSONObject().apply {
                    protocol.phaseMetrics.forEach { (phaseName, phaseAxes) ->
                        put(phaseName, JSONObject().apply {
                            phaseAxes.forEach { (axisName, axis) ->
                                put(axisName, JSONObject().apply {
                                    put("medianUnitsPerSecond", axis.medianUnitsPerSecond)
                                    put("p95UnitsPerSecond", axis.p95UnitsPerSecond)
                                    put("stationaryRatio", axis.stationaryRatio)
                                    put("directionReversalCount", axis.directionReversalCount)
                                    put("abruptChangeCount", axis.abruptChangeCount)
                                    put("validIntervalCount", axis.validIntervalCount)
                                    put("band", axis.band.name)
                                })
                            }
                        })
                    }
                })
            } } ?: JSONObject.NULL)
            put("transientDriftRepeatability", transientRepeatability?.let { repeatability -> JSONObject().apply {
                put("captureCount", repeatability.captureCount)
                put("explanation", repeatability.explanation)
                put("axes", JSONObject().apply {
                    repeatability.axes.forEach { (name, axis) ->
                        put(name, JSONObject().apply {
                            put("captureCount", axis.captureCount)
                            put("validCaptureCount", axis.validCaptureCount)
                            put("affectedCaptureCount", axis.affectedCaptureCount)
                            put("status", axis.status.name)
                        })
                    }
                })
            } } ?: JSONObject.NULL)

            val sessionDrift = if (elapsed >= StickSessionDriftAnalyzer.MIN_DURATION_MS) StickSessionDriftAnalyzer.analyze(snapshot) else null
            val sessionRepeatability = if (sessionDrift != null &&
                stickSessionCaptureStartedAtEpochMs > 0L) {
                recordSessionDriftCapture(stickSessionCaptureStartedAtEpochMs, sessionDrift)
                val key = controllerBaselineKey()
                if (key != null) StickSessionDriftRepeatabilityAnalyzer.analyze(loadSessionDriftCaptures(key)) else null
            } else null
            put("sessionDriftRepeatability", sessionRepeatability?.let { repeatability -> JSONObject().apply {
                put("captureCount", repeatability.captureCount)
                put("explanation", repeatability.explanation)
                put("axes", JSONObject().apply {
                    repeatability.axes.forEach { (name, axis) ->
                        put(name, JSONObject().apply {
                            put("captureCount", axis.captureCount)
                            put("validCaptureCount", axis.validCaptureCount)
                            put("affectedCaptureCount", axis.affectedCaptureCount)
                            put("status", axis.status.name)
                        })
                    }
                })
            } } ?: JSONObject.NULL)
            put("sessionDrift", sessionDrift?.let { advice -> JSONObject().apply {
                put("durationMs", advice.durationMs)
                put("sampleCount", advice.sampleCount)
                put("invalidTimestampIntervalCount", advice.invalidTimestampIntervalCount)
                put("timingExcludedSampleCount", advice.timingExcludedSampleCount)
                put("explanation", advice.explanation)
                put("axes", JSONObject().apply {
                    advice.axes.forEach { (name, axis) ->
                        put(name, JSONObject().apply {
                            put("startMedian", axis.startMedian)
                            put("endMedian", axis.endMedian)
                            put("delta", axis.delta)
                            put("sampleCount", axis.sampleCount)
                            put("status", axis.status.name)
                        })
                    }
                })
            } } ?: JSONObject.NULL)
            put("transientDrift", transientDrift?.let { advice -> JSONObject().apply {
                put("sampleCount", advice.sampleCount)
                put("medianReportIntervalMs", advice.medianReportIntervalMs)
                put("invalidTimestampIntervalCount", advice.invalidTimestampIntervalCount)
                put("explanation", advice.explanation)
                put("axes", JSONObject().apply {
                    advice.axes.forEach { (name, axis) ->
                        put(name, JSONObject().apply {
                            put("stableWindowCount", axis.stableWindowCount)
                            put("outlierWindowCount", axis.outlierWindowCount)
                            put("baselineMedian", axis.baselineMedian)
                            put("windowMad", axis.windowMad)
                            put("maximumDeviation", axis.maximumDeviation)
                            put("timingExcludedWindowCount", axis.timingExcludedWindowCount)
                            put("status", axis.status.name)
                        })
                    }
                })
            } } ?: JSONObject.NULL)
            val currentControllerKey = controllerBaselineKey()
            val returnAdvice = synchronized(completedStickReturnCycles) {
                if (currentControllerKey == null || completedStickReturnControllerKey != currentControllerKey ||
                    completedStickReturnCycles.isEmpty()) null
                else StickReturnRepeatabilityAnalyzer.analyze(completedStickReturnCycles.toList())
            }
            val centerAdvice = lastCompletedCenterAdvice.takeIf {
                currentControllerKey != null && lastCompletedCenterControllerKey == currentControllerKey
            }
            val centerRepeatability = currentControllerKey?.let { key ->
                StickCenterOffsetRepeatabilityAnalyzer.analyze(loadCenterOffsetCaptures(key))
            }
            val profileComparison = if (elapsed >= 8_000L && motionProfile != null && currentControllerKey != null) {
                val savedProfile = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
                    .getString("motion_profile_v1_$currentControllerKey", null)
                val beforeProfile = savedProfile?.let { runCatching { motionProfileFromJson(JSONObject(it)) }.getOrNull() }
                StickMotionProfileComparisonAnalyzer.compare(beforeProfile, motionProfile)
            } else null
            put("optimizationAdvice", optimizationAdviceJson(
                StickCalibrationOptimizationAdvisor.analyze(
                    rangeAdvice, angularAdvice, motionQuality,
                    center = centerAdvice,
                    returnRepeatability = returnAdvice,
                    profileComparison = profileComparison,
                    transientDrift = transientDrift,
                    transientDriftRepeatability = transientRepeatability,
                    sessionDrift = sessionDrift,
                    sessionDriftRepeatability = sessionRepeatability,
                    centerRepeatability = centerRepeatability
                )
            ))
            put("explanation", when {
                snapshot.size < 60 -> "عدد العينات قليل؛ تحقق من اتصال USB وكرر الاختبار."
                activeSamples < 20 -> "لم تُسجل حركة كافية للعصا اليسرى."
                sectors < 6 -> "الحركة لم تغطِّ اتجاهات كافية؛ أعد الاختبار بحركة دائرية كاملة."
                else -> "اكتمل القياس. راجع تقييم المدى والتغطية الزاوية لكل عصا أدناه. هذه قراءة تشخيصية وليست تعديلًا للمعايرة."
            })
        }.toString()
    }

    private fun optimizationAdviceJson(advice: StickOptimizationAdvice) = JSONObject().apply {
        put("readOnly", advice.readOnly)
        put("findingCount", advice.findings.size)
        put("findings", org.json.JSONArray().apply {
            advice.findings.forEach { finding ->
                put(JSONObject().apply {
                    put("code", finding.code)
                    put("priority", finding.priority.name)
                    put("axes", org.json.JSONArray(finding.axes))
                    put("evidence", finding.evidence)
                    put("recommendation", finding.recommendation)
                })
            }
        })
    }

    private fun rangeAxisJson(axis: StickSweepAxisRange) = JSONObject().apply {
        put("min", axis.min)
        put("max", axis.max)
        put("span", axis.span)
        put("negativeReach", axis.negativeReach)
        put("positiveReach", axis.positiveReach)
        put("imbalancePercent", axis.imbalanceRatio * 100.0)
        put("touchesLowerBoundary", axis.touchesLowerBoundary)
        put("touchesUpperBoundary", axis.touchesUpperBoundary)
    }

    private fun angularCoverageJson(coverage: StickAngularCoverage) = JSONObject().apply {
        put("status", coverage.status.name)
        put("sampleCount", coverage.sampleCount)
        put("movingSampleCount", coverage.movingSampleCount)
        put("coveredSectors", coverage.coveredSectorCount)
        put("sectorCount", coverage.sectorCount)
        put("coveragePercent", coverage.coverageRatio * 100.0)
        put("sectorSamples", org.json.JSONArray().apply { coverage.sectorSamples.forEach { put(it) } })
        put("missingSectors", org.json.JSONArray().apply { coverage.missingSectorIndices.forEach { put(it) } })
    }

    private fun transitionQualityJson(axis: AxisTransitionQuality) = JSONObject().apply {
        put("medianStep", axis.medianStep)
        put("p95Step", axis.p95Step)
        put("medianAbsoluteDeviation", axis.medianAbsoluteDeviation)
        put("spikeCount", axis.spikeCount)
        put("spikeRatio", axis.spikeRatio)
        put("transitionCount", axis.transitionCount)
    }

    @JavascriptInterface
    fun getStickDiagnostic(): String {
        val snapshot: List<DualSenseStickSample>
        val elapsed: Long
        val captureDurationMs: Long
        synchronized(stickSamples) {
            snapshot = stickSamples.toList()
            elapsed = SystemClock.elapsedRealtime() - stickDiagnosticStartedAt
            captureDurationMs = if (stickMotionDiagnosticActive) 8_000L else 5_000L
            if (elapsed >= captureDurationMs) stickDiagnosticActive = false
        }
        val advice = StickCalibrationAdvisor.analyze(snapshot)
        // Motion captures last eight seconds and must never replace the saved
        // stationary-center result, even after the capture has completed.
        if (StickDiagnosticCapturePolicy.shouldStoreCenterAdvice(
                isMotionCapture = captureDurationMs > 5_000L,
                elapsedMs = elapsed,
                hasAdvice = advice != null
            ) && advice != null) {
            lastCompletedCenterAdvice = advice
            lastCompletedCenterControllerKey = controllerBaselineKey()
            if ((advice.status == StickAdviceStatus.CENTERED ||
                advice.status == StickAdviceStatus.POSSIBLE_CENTER_OFFSET) &&
                advice.confidence >= StickCalibrationAdvice.MIN_CORRECTION_CONFIDENCE) {
                recordCenterOffsetCapture(stickSessionCaptureStartedAtEpochMs, advice)
            }
        }
        return JSONObject().apply {
            put("sampleCount", snapshot.size)
            put("elapsedMs", elapsed)
            put("complete", elapsed >= captureDurationMs)
            put("status", advice?.status?.name ?: StickAdviceStatus.INSUFFICIENT_DATA.name)
            put("confidence", advice?.confidence ?: 0.0)
            put("explanation", advice?.explanation ?: "Need at least ${StickCalibrationAdvice.MIN_SAMPLES} valid samples.")
            if (advice != null) {
                put("axes", JSONObject().apply {
                    put("LX", axisJson(advice.leftX))
                    put("LY", axisJson(advice.leftY))
                    put("RX", axisJson(advice.rightX))
                    put("RY", axisJson(advice.rightY))
                })
            }
        }.toString()
    }

    private fun axisJson(axis: AxisCalibrationEstimate) = JSONObject().apply {
        put("median", axis.median)
        put("offset", axis.offsetFromNominal)
        put("mad", axis.medianAbsoluteDeviation)
        put("min", axis.min)
        put("max", axis.max)
        put("range", axis.range)
    }


    /**
     * Saves the last completed stationary center capture for this controller.
     * The raw USB serial is never stored; only a one-way SHA-256-derived key is used.
     */
    @JavascriptInterface
    fun saveStickCenterBaseline(): String {
        val advice = lastCompletedCenterAdvice
            ?: return JSONObject().put("success", false)
                .put("message", "أكمل اختبار الثبات أولاً قبل حفظ خط الأساس.").toString()
        if (advice.status != StickAdviceStatus.CENTERED &&
            advice.status != StickAdviceStatus.POSSIBLE_CENTER_OFFSET) {
            return JSONObject().put("success", false)
                .put("message", "نتيجة اختبار الثبات غير صالحة لحفظ خط أساس.").toString()
        }
        val key = controllerBaselineKey()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر قراءة رقم تسلسلي ثابت لليد؛ لم يُحفظ خط الأساس لتجنب خلط أيدي التحكم.").toString()
        val payload = centerAdviceToJson(advice).toString()
        activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
            .edit().putString("center_$key", payload).apply()
        return JSONObject().put("success", true)
            .put("message", "تم حفظ خط أساس المركز لهذه اليد على هذا الجهاز.").toString()
    }

    /** Compares the last completed stationary capture with this controller's saved baseline. */
    @JavascriptInterface
    fun compareStickCenterToBaseline(): String {
        val current = lastCompletedCenterAdvice
            ?: return JSONObject().put("success", false)
                .put("message", "أكمل اختبار الثبات بعد المعايرة أولاً.").toString()
        val key = controllerBaselineKey()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر تحديد هوية اليد بأمان؛ لا يمكن استرجاع خط الأساس.").toString()
        val saved = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
            .getString("center_$key", null)
            ?: return JSONObject().put("success", false)
                .put("message", "لا يوجد خط أساس محفوظ لهذه اليد. احفظ نتيجة اختبار قبل المعايرة أولاً.").toString()
        val before = runCatching { centerAdviceFromJson(JSONObject(saved)) }.getOrNull()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر قراءة خط الأساس المحفوظ. أعد تسجيله.").toString()
        val comparison = StickCalibrationComparisonAnalyzer.analyze(before, current)
        return JSONObject().apply {
            put("success", true)
            put("status", comparison.status.name)
            put("improvedAxes", comparison.improvedAxes)
            put("unchangedAxes", comparison.unchangedAxes)
            put("regressedAxes", comparison.regressedAxes)
            put("mixedAxes", comparison.mixedAxes)
            put("excludedAxes", org.json.JSONArray(comparison.excludedAxes))
            put("explanation", comparison.explanation)
            put("axes", JSONObject().apply {
                comparison.axes.forEach { (name, axis) ->
                    put(name, JSONObject().apply {
                        put("beforeAbsoluteOffset", axis.beforeAbsoluteOffset)
                        put("afterAbsoluteOffset", axis.afterAbsoluteOffset)
                        put("offsetImprovement", axis.offsetImprovement)
                        put("beforeNoiseMad", axis.beforeNoiseMad)
                        put("afterNoiseMad", axis.afterNoiseMad)
                        put("noiseImprovement", axis.noiseImprovement)
                        put("beforeRange", axis.beforeRange)
                        put("afterRange", axis.afterRange)
                        put("status", axis.status.name)
                        put("recommendation", axis.recommendation)
                    })
                }
            })
        }.toString()
    }


    /** Save a baseline once; never silently overwrite the reference capture. */
    @JavascriptInterface
    fun saveStickMotionProfileBaseline(): String =
        persistStickMotionProfileBaseline(overwrite = false)

    /** Explicitly replace an existing baseline after the user chooses to do so. */
    @JavascriptInterface
    fun replaceStickMotionProfileBaseline(): String =
        persistStickMotionProfileBaseline(overwrite = true)

    private fun persistStickMotionProfileBaseline(overwrite: Boolean): String {
        val profile = lastCompletedMotionProfile
            ?: return JSONObject().put("success", false)
                .put("message", "أكمل اختبار الحركة بجودة وتغطية كافيتين قبل حفظ خط الأساس.").toString()
        val key = controllerBaselineKey()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر تحديد هوية اليد بأمان؛ لم يُحفظ خط الأساس.").toString()
        val preferences = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
        val storageKey = "motion_profile_v1_$key"
        if (!overwrite && preferences.contains(storageKey)) {
            return JSONObject().put("success", false)
                .put("message", "يوجد خط أساس محفوظ لهذه اليد. لم أستبدله؛ استخدم زر الاستبدال فقط إذا أردت إنشاء مرجع جديد.").toString()
        }
        val payload = motionProfileToJson(profile).apply {
            put("schemaVersion", 3)
            put("savedAtEpochMs", System.currentTimeMillis())
        }.toString()
        preferences.edit().putString(storageKey, payload).apply()
        return JSONObject().put("success", true)
            .put("message", if (overwrite) "تم استبدال خط أساس الحركة لهذه اليد." else "تم حفظ خط أساس المدى والتغطية وتوقيت تقارير USB لهذه اليد.").toString()
    }

    /** Compare the last completed sweep with the same controller's saved motion profile. */
    @JavascriptInterface
    fun compareStickMotionProfileToBaseline(): String {
        val current = lastCompletedMotionProfile
            ?: return JSONObject().put("success", false)
                .put("message", "أكمل اختبار الحركة بعد المعايرة بجودة كافية أولاً.").toString()
        val key = controllerBaselineKey()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر تحديد هوية اليد بأمان؛ لا يمكن استرجاع خط الأساس.").toString()
        val saved = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
            .getString("motion_profile_v1_$key", null)
            ?: return JSONObject().put("success", false)
                .put("message", "لا يوجد خط أساس للحركة لهذه اليد. احفظ اختباراً قبل المعايرة أولاً.").toString()
        val before = runCatching { motionProfileFromJson(JSONObject(saved)) }.getOrNull()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر قراءة خط أساس الحركة المحفوظ. أعد تسجيله.").toString()
        if (current.captureStartedAtEpochMs <= before.captureStartedAtEpochMs) {
            return JSONObject().put("success", false)
                .put("message", "هذا هو اختبار خط الأساس نفسه. أعد اختبار الحركة بعد المعايرة ثم قارن.").toString()
        }
        val comparison = StickMotionProfileComparisonAnalyzer.compare(before, current)
            ?: return JSONObject().put("success", false)
                .put("message", "التسجيلان غير قابلين للمقارنة؛ أعد اختبار العصوين بنفس الشروط وعدد عينات متقارب.").toString()
        return JSONObject().apply {
            put("success", true)
            put("beforeSamples", before.sampleCount)
            put("afterSamples", current.sampleCount)
            put("leftCoveragePercentDelta", comparison.leftCoveragePercentDelta)
            put("rightCoveragePercentDelta", comparison.rightCoveragePercentDelta)
            put("medianReportIntervalMsDelta", comparison.medianReportIntervalMsDelta)
            put("p95ReportIntervalMsDelta", comparison.p95ReportIntervalMsDelta)
            put("reportIntervalMadMsDelta", comparison.reportIntervalMadMsDelta)
            put("axes", JSONObject().apply {
                comparison.axes.forEach { (name, delta) ->
                    put(name, JSONObject().apply {
                        put("negativeReachDelta", delta.negativeReachDelta)
                        put("positiveReachDelta", delta.positiveReachDelta)
                        put("imbalancePercentDelta", delta.imbalancePercentDelta)
                        put("spanDelta", delta.spanDelta)
                        put("medianStepDelta", delta.medianStepDelta)
                        put("p95StepDelta", delta.p95StepDelta)
                        put("stepMadDelta", delta.stepMadDelta)
                        put("spikeRatioDelta", delta.spikeRatioDelta)
                    })
                }
            })
            put("explanation", "الفروق موجبة أو سالبة بحسب كل مقياس على حدة؛ لا يوجد تقييم إجمالي. فواصل USB تقيس انتظام وصول التقارير إلى Android، ولا تقيس زمن استجابة اليد أو اللعبة.")
        }.toString()
    }

    private fun motionProfileToJson(profile: StickMotionProfileSnapshot) = JSONObject().apply {
        put("sampleCount", profile.sampleCount)
        put("leftCoveragePercent", profile.leftCoveragePercent)
        put("rightCoveragePercent", profile.rightCoveragePercent)
        put("medianReportIntervalMs", profile.medianReportIntervalMs)
        put("p95ReportIntervalMs", profile.p95ReportIntervalMs)
        put("reportIntervalMadMs", profile.reportIntervalMadMs)
        put("captureStartedAtEpochMs", profile.captureStartedAtEpochMs)
        put("axes", JSONObject().apply {
            profile.axes.forEach { (name, axis) ->
                put(name, JSONObject().apply {
                    put("negativeReach", axis.negativeReach)
                    put("positiveReach", axis.positiveReach)
                    put("imbalancePercent", axis.imbalancePercent)
                    put("span", axis.span)
                    put("medianStep", axis.medianStep)
                    put("p95Step", axis.p95Step)
                    put("stepMad", axis.stepMad)
                    put("spikeRatio", axis.spikeRatio)
                })
            }
        })
    }

    private fun motionProfileFromJson(json: JSONObject): StickMotionProfileSnapshot {
        require(json.optInt("schemaVersion", 0) == 3) { "Unsupported motion profile schema" }
        val axesJson = json.getJSONObject("axes")
        val axes = listOf("LX", "LY", "RX", "RY").associateWith { name ->
            val axis = axesJson.getJSONObject(name)
            StickMotionProfileAxis(
                negativeReach = axis.getDouble("negativeReach"),
                positiveReach = axis.getDouble("positiveReach"),
                imbalancePercent = axis.getDouble("imbalancePercent"),
                span = axis.getInt("span"),
                medianStep = axis.getDouble("medianStep"),
                p95Step = axis.getDouble("p95Step"),
                stepMad = axis.getDouble("stepMad"),
                spikeRatio = axis.getDouble("spikeRatio")
            )
        }
        return StickMotionProfileSnapshot(
            sampleCount = json.getInt("sampleCount"),
            axes = axes,
            leftCoveragePercent = json.getDouble("leftCoveragePercent"),
            rightCoveragePercent = json.getDouble("rightCoveragePercent"),
            medianReportIntervalMs = json.getDouble("medianReportIntervalMs"),
            p95ReportIntervalMs = json.getDouble("p95ReportIntervalMs"),
            reportIntervalMadMs = json.getDouble("reportIntervalMadMs"),
            captureStartedAtEpochMs = json.getLong("captureStartedAtEpochMs")
        )
    }


    private fun recordCenterOffsetCapture(startedAt: Long, advice: StickCalibrationAdvice) {
        if (startedAt <= 0L) return
        val key = controllerBaselineKey() ?: return
        val prefs = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
        val storageKey = "center_offset_history_v1_$key"
        val history = runCatching { JSONArray(prefs.getString(storageKey, "[]") ?: "[]") }.getOrDefault(JSONArray())
        for (index in 0 until history.length()) {
            if (runCatching { history.getJSONObject(index).optLong("startedAt") == startedAt }.getOrDefault(false)) return
        }
        history.put(JSONObject().apply {
            put("startedAt", startedAt)
            put("advice", centerAdviceToJson(advice))
        })
        while (history.length() > 5) history.remove(0)
        prefs.edit().putString(storageKey, history.toString()).apply()
    }

    private fun loadCenterOffsetCaptures(key: String): List<CenterOffsetCapture> {
        val prefs = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
        val history = runCatching {
            JSONArray(prefs.getString("center_offset_history_v1_$key", "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        return (0 until history.length()).mapNotNull { index ->
            runCatching {
                val item = history.getJSONObject(index)
                CenterOffsetCapture(item.getLong("startedAt"), centerAdviceFromJson(item.getJSONObject("advice")))
            }.getOrNull()
        }
    }
    /** Returns read-only repeatability evidence from up to five independent stationary captures. */
    @JavascriptInterface
    fun getStickCenterRepeatability(): String {
        val key = controllerBaselineKey()
            ?: return JSONObject().put("success", false)
                .put("message", "تعذر تحديد هوية اليد بأمان؛ لا يمكن قراءة سجل هذه اليد.").toString()
        val captures = loadCenterOffsetCaptures(key)
        val advice = StickCenterOffsetRepeatabilityAnalyzer.analyze(captures)
        return JSONObject().apply {
            put("success", true)
            put("captureCount", advice.captureCount)
            put("explanation", advice.explanation)
            put("axes", JSONObject().apply {
                advice.axes.forEach { (name, axis) ->
                    put(name, JSONObject().apply {
                        put("status", axis.status.name)
                        put("validCaptureCount", axis.validCaptureCount)
                        put("affectedCaptureCount", axis.affectedCaptureCount)
                        put("positiveOffsetCount", axis.positiveOffsetCount)
                        put("negativeOffsetCount", axis.negativeOffsetCount)
                        if (axis.medianAbsoluteOffset != null) put("medianAbsoluteOffset", axis.medianAbsoluteOffset)
                        if (axis.absoluteOffsetRange != null) put("absoluteOffsetRange", axis.absoluteOffsetRange)
                    })
                }
            })
        }.toString()
    }

    private fun recordSessionDriftCapture(startedAt: Long, advice: StickSessionDriftAdvice) {
        val hasValidAxis = advice.axes.values.any {
            it.status == SessionDriftStatus.NO_SESSION_SHIFT ||
                it.status == SessionDriftStatus.POSSIBLE_SESSION_SHIFT ||
                it.status == SessionDriftStatus.POSSIBLE_TRANSIENT_SHIFT
        }
        if (!hasValidAxis) return
        val key = controllerBaselineKey() ?: return
        val prefs = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
        val storageKey = "session_drift_history_v1_$key"
        val history = runCatching { JSONArray(prefs.getString(storageKey, "[]") ?: "[]") }
            .getOrDefault(JSONArray())
        for (index in 0 until history.length()) {
            if (runCatching { history.getJSONObject(index).optLong("startedAt") == startedAt }.getOrDefault(false)) return
        }
        history.put(JSONObject().apply {
            put("startedAt", startedAt)
            put("durationMs", advice.durationMs)
            put("sampleCount", advice.sampleCount)
            put("invalidTimestampIntervalCount", advice.invalidTimestampIntervalCount)
            put("timingExcludedSampleCount", advice.timingExcludedSampleCount)
            put("axes", JSONObject().apply {
                advice.axes.forEach { (name, axis) ->
                    put(name, JSONObject().apply {
                        put("startMedian", axis.startMedian)
                        put("endMedian", axis.endMedian)
                        put("delta", axis.delta)
                        put("sampleCount", axis.sampleCount)
                        put("status", axis.status.name)
                    })
                }
            })
        })
        while (history.length() > 5) history.remove(0)
        prefs.edit().putString(storageKey, history.toString()).apply()
    }

    private fun loadSessionDriftCaptures(key: String): List<SessionDriftCapture> {
        val prefs = activity.getSharedPreferences("platine_stick_baselines_v1", Context.MODE_PRIVATE)
        val history = runCatching {
            JSONArray(prefs.getString("session_drift_history_v1_$key", "[]") ?: "[]")
        }.getOrDefault(JSONArray())
        return (0 until history.length()).mapNotNull { index ->
            runCatching {
                val item = history.getJSONObject(index)
                val axesJson = item.getJSONObject("axes")
                val axes = listOf("LX", "LY", "RX", "RY").associateWith { name ->
                    val axis = axesJson.getJSONObject(name)
                    AxisSessionDrift(
                        axis.getDouble("startMedian"), axis.getDouble("endMedian"),
                        axis.getDouble("delta"), axis.getInt("sampleCount"),
                        SessionDriftStatus.valueOf(axis.getString("status"))
                    )
                }
                val advice = StickSessionDriftAdvice(
                    item.getLong("durationMs"), item.getInt("sampleCount"),
                    item.getInt("invalidTimestampIntervalCount"),
                    item.getInt("timingExcludedSampleCount"), axes,
                    "اختبار جلسة محفوظ محليًا لهذه اليد."
                )
                SessionDriftCapture(item.getLong("startedAt"), advice)
            }.getOrNull()
        }
    }

    private fun controllerBaselineKey(): String? {
        val device = pendingDevice ?: findSupportedDevice() ?: return null
        val serial = runCatching { device.serialNumber }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(serial.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun centerAdviceToJson(advice: StickCalibrationAdvice) = JSONObject().apply {
        put("status", advice.status.name)
        put("sampleCount", advice.sampleCount)
        put("confidence", advice.confidence)
        put("explanation", advice.explanation)
        put("axes", JSONObject().apply {
            put("LX", calibrationAxisToJson(advice.leftX))
            put("LY", calibrationAxisToJson(advice.leftY))
            put("RX", calibrationAxisToJson(advice.rightX))
            put("RY", calibrationAxisToJson(advice.rightY))
        })
    }

    private fun calibrationAxisToJson(axis: AxisCalibrationEstimate) = JSONObject().apply {
        put("median", axis.median)
        put("offset", axis.offsetFromNominal)
        put("mad", axis.medianAbsoluteDeviation)
        put("min", axis.min)
        put("max", axis.max)
    }

    private fun centerAdviceFromJson(json: JSONObject): StickCalibrationAdvice {
        val axes = json.getJSONObject("axes")
        fun axis(name: String): AxisCalibrationEstimate {
            val value = axes.getJSONObject(name)
            return AxisCalibrationEstimate(
                median = value.getDouble("median"),
                offsetFromNominal = value.getDouble("offset"),
                medianAbsoluteDeviation = value.getDouble("mad"),
                min = value.getInt("min"),
                max = value.getInt("max")
            )
        }
        return StickCalibrationAdvice(
            status = StickAdviceStatus.valueOf(json.getString("status")),
            sampleCount = json.getInt("sampleCount"),
            leftX = axis("LX"),
            leftY = axis("LY"),
            rightX = axis("RX"),
            rightY = axis("RY"),
            confidence = json.getDouble("confidence"),
            explanation = json.optString("explanation")
        )
    }

    @JavascriptInterface
    fun getFeatureReports(): String = org.json.JSONArray().apply {
        featureReportLengths.toSortedMap().forEach { (id, length) ->
            put(JSONObject().apply {
                put("reportId", id)
                put("reportCount", length)
            })
        }
    }.toString()

    @JavascriptInterface
    fun recordCalibrationAck(stage: String, expected: String, actual: String, bytes: String): Boolean {
        val safeStage = stage.take(40).replace(Regex("[^A-Za-z0-9_-]"), "_")
        val safeExpected = expected.take(16)
        val safeActual = actual.take(16)
        val safeBytes = bytes.take(96)
        val entry = "JS_CALIBRATION_ACK stage=$safeStage expected=$safeExpected actual=$safeActual bytes=[$safeBytes]"
        lastFeatureRead = entry
        traceFeature(entry)
        return true
    }

    @JavascriptInterface
    fun getDiagnostics(): String {
        val device = pendingDevice ?: findSupportedDevice()
        val samples = synchronized(stickSamples) { stickSamples.toList() }
        val sampleJson = JSONArray()
        samples.takeLast(200).forEach { sample ->
            sampleJson.put(JSONObject().apply {
                put("lx", sample.leftX)
                put("ly", sample.leftY)
                put("rx", sample.rightX)
                put("ry", sample.rightY)
            })
        }
        return JSONObject().apply {
            put("schemaVersion", 1)
            put("capturedAt", java.time.Instant.now().toString())
            put("app", JSONObject().apply {
                put("package", activity.packageName)
                put("androidRelease", Build.VERSION.RELEASE)
                put("sdkInt", Build.VERSION.SDK_INT)
            })
            put("controller", JSONObject().apply {
                put("connected", connection != null && activeInterface != null)
                put("vendorId", device?.vendorId ?: JSONObject.NULL)
                put("productId", device?.productId ?: JSONObject.NULL)
                put("productName", device?.productName ?: JSONObject.NULL)
                put("usbPermission", device?.let { usbManager.hasPermission(it) } ?: false)
            })
            put("interface", selectedInterfaceInfo)
            put("polling", polling.get())
            put("featureReportLengths", JSONObject().apply {
                featureReportLengths.toSortedMap().forEach { (id, length) -> put("0x" + id.toString(16), length) }
            })
            put("lastFeatureRead", lastFeatureRead)
            put("lastFeatureWrite", lastFeatureWrite)
            put("featureTrace", JSONArray(featureTrace.toList()))
            put("stickSampleCountInMemory", samples.size)
            put("stickSamplesLast200", sampleJson)
            put("captureActive", stickDiagnosticActive)
            put("motionCaptureActive", stickMotionDiagnosticActive)
        }.toString()
    }

    @JavascriptInterface
    fun copyDiagnosticsToClipboard(): Boolean = runCatching {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Platine USB diagnostics", getDiagnostics()))
        true
    }.getOrDefault(false)

    @JavascriptInterface
    fun sendFeatureReport(reportId: Int, payloadBase64: String): Boolean {
        val conn = connection ?: return false
        val intf = activeInterface ?: return false
        val payload = runCatching { Base64.decode(payloadBase64, Base64.DEFAULT) }.getOrNull() ?: return false
        // Use the byte length decoded from this interface's actual HID report
        // descriptor. The report ID is carried separately in wValue.
        // Reject out-of-range IDs before lookup; masking would alias invalid IDs (e.g. 0x181) to valid ones.
        val reportLength = HidFeatureTransfer.findFeatureReportLength(reportId, featureReportLengths) ?: return false
        if (payload.size > reportLength) {
            lastFeatureWrite = "SET_REPORT id=0x${reportId.toString(16)} rejected: payload=${payload.size}, descriptorLength=$reportLength; $selectedInterfaceInfo"
            return false
        }
        val request = HidFeatureTransfer.buildSetReport(reportId, intf.id, payload, reportLength)
            ?: return false
        val report = request.data
        val count = synchronized(usbIoLock) {
            if (connection !== conn || activeInterface !== intf) return@synchronized -1
            conn.controlTransfer(
                request.requestType, request.request, request.value,
                request.index, report, report.size, 1000
            )
        }
        val hex = report.take(16).joinToString(" ") { "%02X".format(it) }
        lastFeatureWrite = "SET_REPORT id=0x${reportId.toString(16)} payload=${payload.size}, usbData=${report.size}, returned=$count, bytes=[$hex]; $selectedInterfaceInfo"
        traceFeature("SET_REPORT id=0x${reportId.toString(16)} payload=${payload.size} usbData=${report.size} bytes=[$hex] returned=$count")
        return HidFeatureTransfer.isSetReportSuccess(count, reportLength)
    }

    @JavascriptInterface
    fun sendOutputReport(reportId: Int, payloadBase64: String): Boolean {
        val conn = connection ?: return false
        val endpoint = outputEndpoint ?: return false
        val payload = runCatching { Base64.decode(payloadBase64, Base64.DEFAULT) }.getOrNull() ?: return false
        val packet = HidOutputTransfer.buildPacket(reportId, payload) ?: return false
        return synchronized(usbIoLock) {
            if (connection !== conn || outputEndpoint !== endpoint) return@synchronized false
            conn.bulkTransfer(endpoint, packet, packet.size, 1000) == packet.size
        }
    }

    // Fetch the HID report descriptor for this exact USB interface. Android's
    // UsbInterface API exposes endpoints but not the parsed HID report layout.
    private fun readHidReportDescriptor(conn: UsbDeviceConnection, intf: UsbInterface): ByteArray? {
        val buffer = ByteArray(4096)
        val count = synchronized(usbIoLock) {
            conn.controlTransfer(
                0x81, 0x06, 0x2200, intf.id, buffer, buffer.size, 1000
            )
        }
        return if (count > 0) buffer.copyOf(count) else null
    }

    // Decode Feature report lengths from the active interface descriptor.
    private fun parseFeatureReportLengths(descriptor: ByteArray): Map<Int, Int> =
        HidReportDescriptorParser.parseFeatureReportLengths(descriptor)

    private fun startPolling() {
        stopPolling()
        val conn = connection ?: return
        val endpoint = inputEndpoint ?: return
        polling.set(true)
        pollThread = Thread({
            val packet = ByteArray(maxOf(endpoint.maxPacketSize, 64))
            while (polling.get()) {
                val count = synchronized(usbIoLock) {
                    conn.bulkTransfer(endpoint, packet, packet.size, 100)
                }
                // Android reports a bulkTransfer timeout as -1. An idle controller
                // can legitimately produce no packet during a polling window, so
                // never infer physical removal from consecutive timeouts. The
                // USB_DEVICE_DETACHED broadcast is the authoritative disconnect signal.
                if (count < 0) continue
                if (count > 1) {
                    if (stickDiagnosticActive) {
                        val sample = DualSenseStickSample.fromUsbReport(packet, count, SystemClock.elapsedRealtimeNanos())
                        if (sample != null) synchronized(stickSamples) {
                            if (stickDiagnosticActive && stickSamples.size < if (stickMotionDiagnosticActive) 2400 else 600) stickSamples.addLast(sample)
                        }
                    }
                    val reportId = packet[0].toInt() and 0xff
                    val payload = Base64.encodeToString(packet.copyOfRange(1, count), Base64.NO_WRAP)
                    val safe = JSONObject.quote(payload)
                    activity.runOnUiThread {
                        webView.evaluateJavascript(
                            "window.__androidHidInput && window.__androidHidInput($reportId,$safe)", null
                        )
                    }
                }
            }
            if (polling.get()) {
                polling.set(false)
                activity.runOnUiThread {
                    webView.evaluateJavascript("window.__androidHidDisconnected && window.__androidHidDisconnected()", null)
                }
            }
        }, "AndroidUsbHidInput").apply { isDaemon = true; start() }
    }

    private fun stopPolling() {
        polling.set(false)
        val thread = pollThread
        thread?.interrupt()
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(350) }
        }
        pollThread = null
    }

    fun destroy() {
        closeDevice()
        runCatching { activity.unregisterReceiver(permissionReceiver) }
    }


}
