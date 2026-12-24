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
    @Volatile private var lastFeatureRead = "No feature report read yet"
    @Volatile private var selectedInterfaceInfo = "Not opened"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val device = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") (intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted && device != null) resolveDevice(device)
            else rejectDevice("لم يتم منح إذن USB")
        }
    }

    init {
        val filter = IntentFilter(permissionAction)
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
                val output = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                    .firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
                connection = conn
                activeInterface = intf
                inputEndpoint = input
                outputEndpoint = output
                selectedInterfaceInfo = "interface=${intf.id}, class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}, IN=${input.address}/max=${input.maxPacketSize}, OUT=${output?.address ?: "none"}"
                startPolling()
                return "OK"
            } else {
                failures.add("id=${intf.id},class=${intf.interfaceClass},subclass=${intf.interfaceSubclass},protocol=${intf.interfaceProtocol},endpoints=${intf.endpointCount}")
            }
        }

        conn.close()
        selectedInterfaceInfo = "claimInterface failed: " + failures.joinToString("; ")
        return "USB: فشل claimInterface لكل واجهات HID المرشحة: " + failures.joinToString(" | ")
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
        runCatching { conn?.close() }
        return true
    }

    // WebHID exposes feature-report payloads without the report-ID byte.
    @JavascriptInterface
    fun receiveFeatureReport(reportId: Int): String {
        val conn = connection ?: return ""
        val intf = activeInterface ?: return ""
        // The upstream DualSense protocol expects a 64-byte feature-report data
        // payload. The report ID is selected in wValue and is NOT prepended to the
        // returned DataView; byte 0 is the controller's command/status byte.
        // Request all 64 bytes: requesting 63 truncates the final byte and makes
        // the upstream DS5 info parser reject the report.
        val buffer = ByteArray(FEATURE_REPORT_PAYLOAD_LENGTH)
        val count = conn.controlTransfer(
            0xA1, 0x01, (0x03 shl 8) or (reportId and 0xff),
            intf.id, buffer, buffer.size, 1000
        )
        if (count <= 0) {
            lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} returned=$count; $selectedInterfaceInfo"
            return ""
        }
        val reportData = buffer.copyOf(count)
        val hex = reportData.take(64).joinToString(" ") { "%02X".format(it) }
        lastFeatureRead = "GET_REPORT id=0x${reportId.toString(16)} usbPayload=$count dataLength=${reportData.size} bytes=[$hex]; $selectedInterfaceInfo"
        return Base64.encodeToString(reportData, Base64.NO_WRAP)
    }

    @JavascriptInterface
    fun getDiagnostics(): String = JSONObject().apply {
        put("lastFeatureRead", lastFeatureRead)
        put("interface", selectedInterfaceInfo)
        put("usbPermission", pendingDevice?.let { usbManager.hasPermission(it) } ?: false)
    }.toString()

    @JavascriptInterface
    fun sendFeatureReport(reportId: Int, payloadBase64: String): Boolean {
        val conn = connection ?: return false
        val intf = activeInterface ?: return false
        val payload = runCatching { Base64.decode(payloadBase64, Base64.DEFAULT) }.getOrNull() ?: return false
        // Android controlTransfer does not perform the report-size padding that
        // browser HID backends apply. DualSense feature reports have fixed sizes
        // from the HID descriptor (Report Count excludes the Report ID, which is
        // already carried in wValue). A short 2-byte 0x80 request is discarded
        // by the controller firmware unless the remaining bytes are zero-padded.
        val reportLength = when (reportId and 0xff) {
            0x09 -> 19
            0x20, 0x22, 0x80, 0x81, 0x83, 0x84 -> 63
            0x82 -> 9
            0x85 -> 2
            else -> payload.size
        }
        val report = if (reportLength == payload.size) payload else payload.copyOf(reportLength)
        val count = conn.controlTransfer(
            0x21, 0x09, (0x03 shl 8) or (reportId and 0xff),
            intf.id, report, report.size, 1000
        )
        lastFeatureRead = "SET_REPORT id=0x${reportId.toString(16)} sent=${report.size} returned=$count; $selectedInterfaceInfo"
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
        return conn.bulkTransfer(endpoint, packet, packet.size, 1000) == packet.size
    }

    private fun startPolling() {
        stopPolling()
        val conn = connection ?: return
        val endpoint = inputEndpoint ?: return
        polling.set(true)
        pollThread = Thread({
            val packet = ByteArray(maxOf(endpoint.maxPacketSize, 64))
            while (polling.get()) {
                val count = conn.bulkTransfer(endpoint, packet, packet.size, 100)
                if (count > 1) {
                    val reportId = packet[0].toInt() and 0xff
                    val payload = Base64.encodeToString(packet.copyOfRange(1, count), Base64.NO_WRAP)
                    val safe = JSONObject.quote(payload)
                    activity.runOnUiThread {
                        webView.evaluateJavascript(
                            "window.__androidHidInput && window.__androidHidInput($reportId,$safe)", null
                        )
                    }
                } else if (count < 0) {
                    break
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
        pollThread?.interrupt()
        pollThread = null
    }

    fun destroy() {
        closeDevice()
        runCatching { activity.unregisterReceiver(permissionReceiver) }
    }

    companion object {
        private const val FEATURE_REPORT_PAYLOAD_LENGTH = 64
    }
}
