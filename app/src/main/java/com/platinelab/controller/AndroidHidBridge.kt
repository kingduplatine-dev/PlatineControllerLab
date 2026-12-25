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
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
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

    private fun traceFeature(entry: String) {
        featureTrace.add(entry)
        while (featureTrace.size > 30) featureTrace.removeAt(0)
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
        val conn = connection
        val intf = activeInterface
        if (conn != null && intf != null) runCatching { conn.releaseInterface(intf) }
        connection = null
        activeInterface = null
        inputEndpoint = null
        outputEndpoint = null
        featureReportLengths = emptyMap()
        runCatching { conn?.close() }
        return true
    }

    // WebHID exposes feature-report payloads without the report-ID byte.
    @JavascriptInterface
    fun receiveFeatureReport(reportId: Int): String {
        val conn = connection ?: return ""
        val intf = activeInterface ?: return ""
        val reportLength = featureReportLengths[reportId and 0xff]
            ?: run {
                lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} rejected: report ID absent from HID descriptor; $selectedInterfaceInfo"
                return ""
            }
        // HID report descriptors count report data bytes, but a USB GET_REPORT
        // response can also carry the report-ID byte at offset 0. WebHID exposes
        // that byte when the device returns it (the upstream DS5 parser expects it).
        val buffer = ByteArray(reportLength + 1)
        val count = synchronized(usbIoLock) {
            conn.controlTransfer(
                0xA1, 0x01, (0x03 shl 8) or (reportId and 0xff),
                intf.id, buffer, buffer.size, 1000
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
    fun getDiagnostics(): String = JSONObject().apply {
        put("lastFeatureRead", lastFeatureRead)
        put("lastFeatureWrite", lastFeatureWrite)
        put("featureTrace", org.json.JSONArray(featureTrace.toList()))
        put("interface", selectedInterfaceInfo)
        put("usbPermission", pendingDevice?.let { usbManager.hasPermission(it) } ?: false)
    }.toString()

    @JavascriptInterface
    fun sendFeatureReport(reportId: Int, payloadBase64: String): Boolean {
        val conn = connection ?: return false
        val intf = activeInterface ?: return false
        val payload = runCatching { Base64.decode(payloadBase64, Base64.DEFAULT) }.getOrNull() ?: return false
        // Use the byte length decoded from this interface's actual HID report
        // descriptor. The report ID is carried separately in wValue.
        val reportLength = featureReportLengths[reportId and 0xff] ?: return false
        if (payload.size > reportLength) {
            lastFeatureWrite = "SET_REPORT id=0x${reportId.toString(16)} rejected: payload=${payload.size}, descriptorLength=$reportLength; $selectedInterfaceInfo"
            return false
        }
        val reportPayload = if (reportLength == payload.size) payload else payload.copyOf(reportLength)
        // Android UsbDeviceConnection sends the raw USB control data stage. For a numbered
        // HID report, that data stage starts with the report-ID byte; wValue also identifies
        // the report type and ID. WebHID callers omit this byte, so add it only at this layer.
        val report = ByteArray(reportPayload.size + 1)
        report[0] = (reportId and 0xff).toByte()
        reportPayload.copyInto(report, destinationOffset = 1)
        val count = synchronized(usbIoLock) {
            conn.controlTransfer(
                0x21, 0x09, (0x03 shl 8) or (reportId and 0xff),
                intf.id, report, report.size, 1000
            )
        }
        val hex = report.take(16).joinToString(" ") { "%02X".format(it) }
        lastFeatureWrite = "SET_REPORT id=0x${reportId.toString(16)} payload=${payload.size}, usbData=${report.size}, returned=$count, bytes=[$hex]; $selectedInterfaceInfo"
        traceFeature("SET_REPORT id=0x${reportId.toString(16)} payload=${payload.size} usbData=${report.size} bytes=[$hex] returned=$count")
        return count == report.size
    }

    @JavascriptInterface
    fun sendOutputReport(reportId: Int, payloadBase64: String): Boolean {
        val conn = connection ?: return false
        val endpoint = outputEndpoint ?: return false
        val payload = runCatching { Base64.decode(payloadBase64, Base64.DEFAULT) }.getOrNull() ?: return false
        val packet = ByteArray(payload.size + 1)
        packet[0] = reportId.toByte()
        System.arraycopy(payload, 0, packet, 1, payload.size)
        return synchronized(usbIoLock) {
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

    // Decode HID short items and calculate byte lengths for Feature reports,
    // grouped by Report ID. Long items are skipped per the HID specification.
    private fun parseFeatureReportLengths(descriptor: ByteArray): Map<Int, Int> {
        data class Globals(val reportSize: Int, val reportCount: Int, val reportId: Int)
        var reportSize = 0
        var reportCount = 0
        var reportId = 0
        val stack = ArrayDeque<Globals>()
        val bitsById = mutableMapOf<Int, Int>()
        var offset = 0

        while (offset < descriptor.size) {
            val prefix = descriptor[offset++].toInt() and 0xff
            if (prefix == 0xfe) {
                if (offset + 1 >= descriptor.size) break
                val dataLength = descriptor[offset].toInt() and 0xff
                offset += 2 + dataLength
                continue
            }

            val sizeCode = prefix and 0x03
            val dataSize = when (sizeCode) { 0 -> 0; 1 -> 1; 2 -> 2; else -> 4 }
            if (offset + dataSize > descriptor.size) break
            var value = 0
            for (i in 0 until dataSize) {
                value = value or ((descriptor[offset + i].toInt() and 0xff) shl (8 * i))
            }
            offset += dataSize

            val itemType = (prefix shr 2) and 0x03
            val itemTag = (prefix shr 4) and 0x0f
            if (itemType == 1) {
                when (itemTag) {
                    7 -> reportSize = value
                    8 -> reportId = value
                    9 -> reportCount = value
                    10 -> stack.addLast(Globals(reportSize, reportCount, reportId))
                    11 -> if (stack.isNotEmpty()) {
                        val previous = stack.removeLast()
                        reportSize = previous.reportSize
                        reportCount = previous.reportCount
                        reportId = previous.reportId
                    }
                }
            } else if (itemType == 0 && itemTag == 11 && reportSize > 0 && reportCount > 0) {
                val bits = reportSize.toLong() * reportCount.toLong()
                if (bits <= 65536) {
                    bitsById[reportId] = (bitsById[reportId] ?: 0) + bits.toInt()
                }
            }
        }

        return bitsById.mapValues { (_, bits) -> (bits + 7) / 8 }.filterValues { it > 0 }
    }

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
