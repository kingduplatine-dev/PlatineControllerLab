package com.platinelab.controller

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.*
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import java.util.concurrent.Executors
import kotlin.math.hypot

class MainActivity : Activity() {
    private val usbManager by lazy { getSystemService(Context.USB_SERVICE) as UsbManager }
    private val executor = Executors.newSingleThreadExecutor()
    private val actionUsbPermission = "com.platinelab.controller.USB_PERMISSION"
    private var activeInterface: UsbInterface? = null
    private var inputEndpoint: UsbEndpoint? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var activeDeviceId: Int? = null
    private var protocol: DualSenseProtocol? = null
    @Volatile private var monitorRunning = false
    private var monitorThread: Thread? = null
    @Volatile private var driftTestActive = false
    private val driftStats = DriftTestAccumulator()
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var liveReadout: TextView
    private lateinit var leftScope: StickScopeView
    private lateinit var rightScope: StickScopeView
    private lateinit var centerButton: Button
    private lateinit var driftTestButton: Button
    private lateinit var copyReportButton: Button
    private lateinit var saveButton: Button
    private lateinit var memoryButton: Button
    private lateinit var readCalibrationButton: Button
    private lateinit var log: TextView
    private var lastDriftReport: String? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionUsbPermission) return
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) openDevice(device)
            else append("تم رفض إذن USB")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xff090b12.toInt()
        window.navigationBarColor = 0xff090b12.toInt()
        registerReceiver(permissionReceiver, IntentFilter(actionUsbPermission))
        buildUi()
        refreshDevices()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 24)
            setBackgroundColor(0xff090b12.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(TextView(this).apply {
            text = "PLATINE  /  CONTROLLER LAB"; textSize = 12f; letterSpacing = .16f; setTextColor(0xffa99aff.toInt())
        })
        content.addView(TextView(this).apply {
            text = "معايرة يد PS5"; textSize = 29f; setTextColor(-1); setPadding(0, 12, 0, 4)
        })
        content.addView(TextView(this).apply {
            text = "تشخيص الأنالوجين • معايرة المركز • فحص الذاكرة"; textSize = 13f; setTextColor(0xffa5a9ba.toInt())
        })
        status = cardText("● غير متصل", 0xffffc36a.toInt(), 20f)
        content.addView(status, cardParams())
        detail = cardText("وصّل يد DualSense بكابل USB عبر OTG ثم اضغط اتصال.", 0xffc6cad7.toInt(), 14f)
        content.addView(detail, cardParams())
        val connect = actionButton("اتصال باليد") { refreshDevices() }
        content.addView(connect, buttonParams())

        content.addView(section("مراقبة الأنالوج مباشرة"))
        liveReadout = cardText("بانتظار بيانات اليد…", 0xffbfc4d3.toInt(), 14f)
        content.addView(liveReadout, cardParams())
        val scopes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xff171b29.toInt())
            setPadding(8, 8, 8, 8)
        }
        val leftColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val rightColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        leftColumn.addView(section("يسرى"))
        rightColumn.addView(section("يمنى"))
        leftScope = StickScopeView(this)
        rightScope = StickScopeView(this)
        leftColumn.addView(leftScope, LinearLayout.LayoutParams(-1, 170))
        rightColumn.addView(rightScope, LinearLayout.LayoutParams(-1, 170))
        scopes.addView(leftColumn, LinearLayout.LayoutParams(0, -2, 1f))
        scopes.addView(rightColumn, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(scopes, cardParams())
        content.addView(TextView(this).apply {
            text = "القيم RAW من تقرير USB؛ الانحراف محسوب عن المنتصف النظري 127.5، ولا يغيّر إعدادات اليد."
            textSize = 12f; setTextColor(0xffa5a9ba.toInt()); setPadding(4, 8, 4, 8)
        })
        driftTestButton = actionButton("اختبار الانجراف لمدة 10 ثوانٍ") { startDriftTest() }
        driftTestButton.isEnabled = false
        content.addView(driftTestButton, buttonParams())
        copyReportButton = actionButton("نسخ آخر تقرير") { copyLastReport() }
        lastDriftReport = getSharedPreferences("diagnostics", MODE_PRIVATE).getString("last_drift_report", null)
        copyReportButton.isEnabled = lastDriftReport != null
        content.addView(copyReportButton, buttonParams())

        content.addView(section("المعايرة"))
        content.addView(TextView(this).apply {
            text = "اترك الأنالوجين دون لمس أثناء معايرة المركز. لا تنفذها إذا كانت العصا تتحرك وحدها بشكل غير ثابت."
            textSize = 13f; setTextColor(android.graphics.Color.parseColor("#A5A9BA")); setPadding(2, 0, 2, 12)
        })
        centerButton = actionButton("معايرة المركز (موقوفة للحماية)") { }
        centerButton.isEnabled = false
        content.addView(centerButton, buttonParams())
        content.addView(section("ذاكرة اليد"))
        memoryButton = actionButton("فحص حالة الذاكرة") { queryMemory() }
        memoryButton.isEnabled = false
        content.addView(memoryButton, buttonParams())
        readCalibrationButton = actionButton("قراءة بيانات المعايرة الداخلية (للقراءة فقط)") { readCalibrationData() }
        readCalibrationButton.isEnabled = false
        content.addView(readCalibrationButton, buttonParams())
        saveButton = actionButton("الحفظ الدائم قيد التحقق") { }
        saveButton.isEnabled = false
        content.addView(saveButton, buttonParams())
        content.addView(TextView(this).apply {
            text = "إصدار تجريبي: لا تفصل الكابل أثناء أي عملية. إرسال أمر الحفظ لا يثبت نجاح التخزين؛ يجب إعادة تشغيل اليد والتحقق من النتيجة."
            textSize = 12f; setTextColor(0xffffc36a.toInt()); setPadding(4, 4, 4, 14)
        })
        content.addView(section("سجل العمليات"))
        log = cardText("جاهز للفحص.", 0xffbfc4d3.toInt(), 12f)
        content.addView(log, cardParams())
        content.addView(TextView(this).apply {
            text = "Platine Controller Lab • 0.2.0\nأداة مستقلة غير تابعة لشركة Sony."
            textSize = 11f; gravity = Gravity.CENTER; setTextColor(0xff6f7485.toInt()); setPadding(0, 20, 0, 8)
        })
        scroll.addView(content); root.addView(scroll); setContentView(root)
    }

    private fun section(text: String) = TextView(this).apply {
        this.text = text; textSize = 17f; setTextColor(-1); setPadding(2, 24, 2, 10)
    }
    private fun cardText(text: String, color: Int, size: Float) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); setPadding(16, 16, 16, 16); setBackgroundColor(0xff171b29.toInt())
    }
    private fun cardParams() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 12, 0, 0) }
    private fun buttonParams() = LinearLayout.LayoutParams(-1, 54).apply { setMargins(0, 8, 0, 0) }
    private fun actionButton(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 14f; setTextColor(-1); setBackgroundColor(0xff6549db.toInt())
        setOnClickListener { action() }
    }

    private fun refreshDevices() {
        val device = usbManager.deviceList.values.firstOrNull { it.vendorId == 0x054c && it.productId == 0x0ce6 }
        if (device == null) {
            status.text = "● لم يتم العثور على يد Sony متوافقة"
            detail.text = "تأكد من كابل بيانات USB ووصلة OTG ثم أعد المحاولة."
            append("لم يتم العثور على DualSense عبر USB"); return
        }
        val intf = (0 until device.interfaceCount).map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
        if (intf == null) { append("لم أجد واجهة HID"); return }
        if (usbManager.hasPermission(device)) openDevice(device) else {
            val pi = PendingIntent.getBroadcast(this, 0, Intent(actionUsbPermission), PendingIntent.FLAG_MUTABLE)
            usbManager.requestPermission(device, pi); status.text = "● بانتظار إذن USB"
        }
    }

    private fun openDevice(device: UsbDevice) {
        if (activeDeviceId == device.deviceId && monitorRunning) {
            status.text = "● متصل عبر USB"
            append("اليد متصلة بالفعل؛ لم أفتح اتصالاً مكرراً.")
            return
        }
        val intf = (0 until device.interfaceCount).map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID } ?: return
        val inEndpoint = (0 until intf.endpointCount).map { intf.getEndpoint(it) }
            .firstOrNull { it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
        if (inEndpoint == null) { append("واجهة HID لا تحتوي منفذ إدخال Interrupt"); return }
        val conn = usbManager.openDevice(device) ?: run { append("تعذر فتح اتصال USB"); return }
        if (!conn.claimInterface(intf, true)) { conn.close(); append("تعذر حجز واجهة HID"); return }
        stopInputMonitor()
        usbConnection?.close()
        activeInterface = intf
        inputEndpoint = inEndpoint
        usbConnection = conn
        activeDeviceId = device.deviceId
        protocol = DualSenseProtocol(conn, intf)
        status.text = "● متصل عبر USB"
        val manufacturer = device.manufacturerName ?: "غير معروف"
        val productName = device.productName ?: "DualSense"
        detail.text = "$manufacturer $productName\nUSB VID: %04X • PID: %04X\nواجهة HID: \${intf.id} • عدد الواجهات: \${device.interfaceCount} • حجم الحزمة: \${inEndpoint.maxPacketSize} بايت".format(device.vendorId, device.productId)
        centerButton.isEnabled = false; memoryButton.isEnabled = true; readCalibrationButton.isEnabled = true; driftTestButton.isEnabled = true; saveButton.isEnabled = false
        append("تم الاتصال. بدأت قراءة تقارير الأنالوج الخام.")
        startInputMonitor(conn, inEndpoint)
    }

    private fun startInputMonitor(conn: UsbDeviceConnection, endpoint: UsbEndpoint) {
        monitorRunning = true
        monitorThread = Thread {
            val request = UsbRequest()
            val packet = java.nio.ByteBuffer.allocateDirect(maxOf(64, endpoint.maxPacketSize))
            try {
                if (!request.initialize(conn, endpoint)) throw IllegalStateException("تعذر تهيئة قارئ USB")
                var lastUi = 0L
                while (monitorRunning) {
                    packet.clear()
                    if (!request.queue(packet)) throw IllegalStateException("تعذر طلب تقرير الأنالوج")
                    val completed = conn.requestWait()
                    if (!monitorRunning) break
                    if (completed !== request) continue
                    packet.flip()
                    val count = packet.remaining()
                    if (count < 5) continue
                    val report = ByteArray(count)
                    packet.get(report)
                    val sample = DualSenseStickSample.fromUsbReport(report) ?: continue
                    if (driftTestActive) driftStats.add(sample)
                    val now = System.currentTimeMillis()
                    if (now - lastUi >= 50) {
                        lastUi = now
                        val leftDrift = hypot((sample.leftX - 127.5).toDouble(), (sample.leftY - 127.5).toDouble())
                        val rightDrift = hypot((sample.rightX - 127.5).toDouble(), (sample.rightY - 127.5).toDouble())
                        val text = "العصا اليسرى\nX: ${sample.leftX}   Y: ${sample.leftY}\nابتعاد عن المنتصف النظري: ${"%.1f".format(leftDrift)} / 180 نقطة\n\n" +
                            "العصا اليمنى\nX: ${sample.rightX}   Y: ${sample.rightY}\nابتعاد عن المنتصف النظري: ${"%.1f".format(rightDrift)} / 180 نقطة"
                        runOnUiThread {
                            if (monitorRunning) {
                                leftScope.setRawPosition(sample.leftX, sample.leftY)
                                rightScope.setRawPosition(sample.rightX, sample.rightY)
                                liveReadout.text = text
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (monitorRunning) runOnUiThread { append("توقفت قراءة الأنالوج: ${e.message}") }
            } finally {
                runCatching { request.cancel() }
                request.close()
            }
        }.apply { name = "DualSenseInputMonitor"; isDaemon = true; start() }
    }

    private fun stopInputMonitor() {
        monitorRunning = false
        monitorThread?.interrupt()
        monitorThread = null
    }


    private fun startDriftTest() {
        if (driftTestActive || !monitorRunning) return
        AlertDialog.Builder(this).setTitle("اختبار انجراف الأنالوج")
            .setMessage("اترك العصوين دون لمس لمدة 10 ثوانٍ، وضع اليد على سطح ثابت. سيُقاس الانحراف دون تغيير أي إعداد.")
            .setNegativeButton("إلغاء", null).setPositiveButton("ابدأ الاختبار") { _, _ ->
                driftStats.reset()
                driftTestActive = true
                driftTestButton.isEnabled = false
                append("بدأ اختبار الانجراف لمدة 10 ثوانٍ. لا تلمس العصوين.")
                executor.execute {
                    Thread.sleep(10_000)
                    driftTestActive = false
                    val result = driftStats.result()
                    runOnUiThread {
                        driftTestButton.isEnabled = monitorRunning
                        if (result == null) {
                            append("لم تصل عينات كافية؛ أعد توصيل اليد وحاول مجدداً.")
                        } else {
                            val leftStatus = if (result.leftMovementDetected) "حركة مرصودة؛ نتيجة العصا اليسرى غير صالحة لتقييم الانجراف" else "لم تُرصد حركة كبيرة في العصا اليسرى"
                            val rightStatus = if (result.rightMovementDetected) "حركة مرصودة؛ نتيجة العصا اليمنى غير صالحة لتقييم الانجراف" else "لم تُرصد حركة كبيرة في العصا اليمنى"
                            val overallStatus = if (result.isSuitableForDriftAssessment) {
                                "حالة الاختبار: مناسب مبدئياً لتقييم الانجراف الساكن"
                            } else {
                                "حالة الاختبار: غير صالح لتقييم الانجراف بسبب حركة أثناء القياس"
                            }
                            val report = "نتيجة اختبار 10 ثوانٍ • العينات: ${result.samples}\n" +
                                overallStatus + "\n" +
                                "حد كشف الحركة: أكثر من ${StickDriftSummary.STATIONARY_RANGE_LIMIT} نقاط في نطاق أي محور.\n\n" +
                                "العصا اليسرى — ${leftStatus}\n" +
                                "X متوسط ${"%.2f".format(result.leftX.mean)} (من ${result.leftX.min} إلى ${result.leftX.max})\n" +
                                "Y متوسط ${"%.2f".format(result.leftY.mean)} (من ${result.leftY.min} إلى ${result.leftY.max})\n" +
                                "البعد الشعاعي: متوسط ${"%.2f".format(result.leftMean)}، أقصى ${"%.2f".format(result.leftMax)}، تذبذب ${"%.2f".format(result.leftStd)}\n\n" +
                                "العصا اليمنى — ${rightStatus}\n" +
                                "X متوسط ${"%.2f".format(result.rightX.mean)} (من ${result.rightX.min} إلى ${result.rightX.max})\n" +
                                "Y متوسط ${"%.2f".format(result.rightY.mean)} (من ${result.rightY.min} إلى ${result.rightY.max})\n" +
                                "البعد الشعاعي: متوسط ${"%.2f".format(result.rightMean)}، أقصى ${"%.2f".format(result.rightMax)}، تذبذب ${"%.2f".format(result.rightStd)}\n\n" +
                                "تنبيه: القياس مقارنة مع 127.5 النظري. نطاق المحور الكبير قد يعني لمس العصا أو تحركها؛ لا يصدر التطبيق حكماً على تلف ميكانيكي."
                            lastDriftReport = report
                            getSharedPreferences("diagnostics", MODE_PRIVATE).edit().putString("last_drift_report", report).apply()
                            copyReportButton.isEnabled = true
                            liveReadout.text = report
                            append(report)
                            append("اكتمل الاختبار. احتفظ بهذه النتيجة للمقارنة بعد المعايرة.")
                        }
                    }
                }
            }.show()
    }

    private fun copyLastReport() {
        val report = lastDriftReport
        if (report.isNullOrBlank()) {
            Toast.makeText(this, "لا يوجد تقرير محفوظ بعد", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Platine drift report", report))
        Toast.makeText(this, "تم نسخ التقرير؛ الصقه هنا في المحادثة", Toast.LENGTH_LONG).show()
    }

    private fun queryMemory() {
        val p = protocol ?: return
        memoryButton.isEnabled = false
        executor.execute {
            val result = runCatching { p.queryMemoryStatus() }
            runOnUiThread {
                memoryButton.isEnabled = true
                if (result.isSuccess) {
                    val value = result.getOrThrow()
                    detail.text = "حالة ذاكرة المعايرة: $value"
                    saveButton.isEnabled = false
                    append("فحص الذاكرة: $value")
                } else { saveButton.isEnabled = false; append("فشل فحص الذاكرة: ${result.exceptionOrNull()?.message}") }
            }
        }
    }

    private fun readCalibrationData() {
        val p = protocol ?: return
        readCalibrationButton.isEnabled = false
        executor.execute {
            val result = runCatching { p.readInMemoryCalibration() }
            runOnUiThread {
                readCalibrationButton.isEnabled = monitorRunning
                if (result.isSuccess) {
                    val values = result.getOrThrow()
                    val report = "بيانات معايرة العصوين الخام (12 قيمة):\n" +
                        values.mapIndexed { index, value -> "[$index] $value (0x%04X)".format(value) }.joinToString("\n") +
                        "\n\nهذه قيم خام كما قرأتها اليد؛ لم يتم تفسيرها أو تعديلها."
                    detail.text = report
                    append(report)
                } else {
                    append("تعذرت قراءة بيانات المعايرة الداخلية: ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    private fun runCenterCalibration() {
        val p = protocol ?: return
        AlertDialog.Builder(this).setTitle("معايرة مركز الأنالوجين")
            .setMessage("ضع اليد على سطح ثابت واترك العصوين دون لمس. ستُرسل أوامر معايرة إلى اليد. هل تريد المتابعة؟")
            .setNegativeButton("إلغاء", null).setPositiveButton("ابدأ") { _, _ ->
                centerButton.isEnabled = false; saveButton.isEnabled = false
                executor.execute {
                    val result = runCatching {
                        p.beginCenterCalibration()
                        repeat(12) { p.takeCenterSample(); Thread.sleep(100) }
                        p.endCenterCalibration()
                    }
                    runOnUiThread {
                        centerButton.isEnabled = true
                        if (result.isSuccess) { append("انتهت جلسة المعايرة. افحص الذاكرة ثم أعد التشغيل للتحقق."); queryMemory() }
                        else append("فشلت المعايرة: ${result.exceptionOrNull()?.message}")
                    }
                }
            }.show()
    }

    private fun confirmSave() {
        val p = protocol ?: return
        AlertDialog.Builder(this).setTitle("حفظ داخل اليد")
            .setMessage("سيُرسل أمر حفظ إلى ذاكرة DualSense. لا تفصل الكابل. لا نعد العملية ناجحة حتى إعادة التشغيل والتحقق.")
            .setNegativeButton("إلغاء", null).setPositiveButton("متابعة") { _, _ ->
                saveButton.isEnabled = false
                executor.execute {
                    val result = runCatching { p.saveCalibrationPermanently() }
                    runOnUiThread {
                        if (result.isSuccess) append("أُرسلت أوامر الحفظ؛ أعد تشغيل اليد ثم افحص النتيجة.")
                        else append("لم يتم تأكيد الحفظ: ${result.exceptionOrNull()?.message}")
                        queryMemory()
                    }
                }
            }.show()
    }

    private fun append(message: String) {
        if (!::log.isInitialized) return
        log.text = (log.text.toString() + "\n• " + message).takeLast(2500)
    }

    override fun onDestroy() {
        stopInputMonitor()
        runCatching { unregisterReceiver(permissionReceiver) }
        runCatching { activeInterface?.let { usbConnection?.releaseInterface(it) } }
        usbConnection?.close(); executor.shutdownNow(); super.onDestroy()
    }
}
