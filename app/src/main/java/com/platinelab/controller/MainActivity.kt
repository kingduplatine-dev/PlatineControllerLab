package com.platinelab.controller

import android.app.Activity
import java.io.ByteArrayInputStream
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var hidBridge: AndroidHidBridge
    private lateinit var assetLoader: WebViewAssetLoader

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(9, 11, 18)
        window.navigationBarColor = android.graphics.Color.rgb(9, 11, 18)

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                settings.safeBrowsingEnabled = true
            }
            settings.mediaPlaybackRequiresUserGesture = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: android.webkit.WebResourceRequest
                ): WebResourceResponse? {
                    val url = request.url
                    if (!isTrustedAssetUrl(url)) {
                        Log.w("PlatineWebView", "BLOCKED_RESOURCE url=$url")
                        return blockedWebResponse()
                    }
                    return assetLoader.shouldInterceptRequest(url) ?: blockedWebResponse()
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val allowed = isTrustedAssetUrl(request.url)
                    if (!allowed) {
                        Log.w("PlatineWebView", "BLOCKED_NAVIGATION url=${request.url}")
                    }
                    return !allowed
                }

                override fun onPageFinished(view: WebView, url: String) {
                    Log.i("PlatineWebView", "PAGE_FINISHED url=$url title=${view.title}")
                    installStickDiagnostics(view)
                    super.onPageFinished(view, url)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    Log.e("PlatineWebView", "LOAD_ERROR url=${request.url} code=${error.errorCode} description=${error.description}")
                    super.onReceivedError(view, request, error)
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: android.webkit.RenderProcessGoneDetail
                ): Boolean {
                    Log.e("PlatineWebView", "RENDERER_GONE crashed=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()}")
                    return super.onRenderProcessGone(view, detail)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    Log.i("PlatineWebConsole", "${message.message()} -- line ${message.lineNumber()} of ${message.sourceId()}")
                    return true
                }

                override fun onJsConfirm(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: android.webkit.JsResult?
                ): Boolean {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage(message ?: "هل تريد المتابعة؟")
                        .setPositiveButton("استبدال") { _, _ -> result?.confirm() }
                        .setNegativeButton("إلغاء") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }
            }
        }
        hidBridge = AndroidHidBridge(this, webView)
        webView.addJavascriptInterface(hidBridge, "AndroidHidBridge")
        setContentView(webView)
        Log.i("PlatineWebView", "LOADING_LOCAL_PAGE")
        webView.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")
    }

    private fun isTrustedAssetUrl(url: android.net.Uri): Boolean =
        url.scheme == "https" &&
            url.host == "appassets.androidplatform.net" &&
            url.path?.startsWith("/assets/") == true

    private fun blockedWebResponse() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Blocked",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0))
    )

    /**
     * Adds a small read-only diagnostics entry point. It never sends calibration
     * or NVS commands; it only captures raw USB input reports for five seconds.
     */
    private fun installStickDiagnostics(target: WebView) {
        val script = """
            (function () {
              if (document.getElementById('platine-stick-diagnostic-entry')) return;
              const style = document.createElement('style');
              style.textContent = '#platine-stick-diagnostic-entry{position:fixed;right:12px;bottom:14px;z-index:2147483000;border:0;border-radius:22px;padding:11px 15px;background:#2463eb;color:white;font-weight:700;box-shadow:0 3px 14px #0006;font-size:13px}#platine-stick-diagnostic-panel{position:fixed;inset:12% 5% auto;z-index:2147483001;background:#171b27;color:#fff;border:1px solid #46506a;border-radius:16px;padding:16px;box-shadow:0 8px 32px #0009;font:14px system-ui;max-height:76%;overflow:auto}#platine-stick-diagnostic-panel button{border:0;border-radius:9px;padding:10px 14px;margin:5px;background:#2864e8;color:white;font-weight:700}#platine-stick-diagnostic-panel pre{white-space:pre-wrap;word-break:break-word;font:13px system-ui;color:#dce5ff}';
              document.head.appendChild(style);
              const entry = document.createElement('button');
              entry.id = 'platine-stick-diagnostic-entry';
              entry.textContent = 'تشخيص العصا الذكي';
              document.body.appendChild(entry);
              entry.addEventListener('click', function () {
                let panel = document.getElementById('platine-stick-diagnostic-panel');
                if (panel) { panel.remove(); return; }
                panel = document.createElement('section');
                panel.id = 'platine-stick-diagnostic-panel';
                panel.innerHTML = '<div style="font-size:17px;font-weight:800;margin-bottom:8px">تشخيص العصا الذكي</div><div>اختبار الثبات: اترك العصوين دون لمس 5 ثوانٍ.</div><button id="platine-stick-start">اختبار الثبات</button><button id="platine-stick-repeatability">تحليل تكرار الانحراف</button><button id="platine-stick-save-baseline">حفظ خط الأساس قبل المعايرة</button><button id="platine-stick-compare-baseline">مقارنة مع خط الأساس</button><div style="margin-top:8px">اختبار الحركة (8 ثوانٍ): أول ثانية اترك العصوين دون لمس، ثم 3 ثوانٍ دوائر كاملة ببطء، وآخر 4 ثوانٍ دوائر أسرع بسلاسة دون نفض مفاجئ.</div><button id="platine-stick-motion">اختبار مدى الحركة</button><button id="platine-stick-motion-save">حفظ خط أساس الحركة قبل المعايرة</button><button id="platine-stick-motion-replace">استبدال خط الأساس المحفوظ</button><button id="platine-stick-motion-compare">مقارنة الحركة بعد المعايرة</button><div style="margin-top:6px">الترتيب الصحيح: احفظ خط الأساس، نفّذ المعايرة، ثم أعد اختبار الحركة كاملًا قبل المقارنة. لا تكفي إعادة فتح اللوحة.</div><div style="margin-top:10px">اختبار رجوع المركز: سجّل خط الأساس، ثم حرّك العصا اليسرى واتركها تعود، وبعدها سجّل الرجوع.</div><button id="platine-stick-return-start">ابدأ اختبار الرجوع</button><button id="platine-stick-return-finish" disabled>سجّل الرجوع بعد الحركة</button><button id="platine-stick-close">إغلاق</button><pre id="platine-stick-result">جاهز للاختبار بعد توصيل اليد.</pre>';
                document.body.appendChild(panel);
                panel.querySelector('#platine-stick-close').onclick = () => panel.remove();
                const exportButton = document.createElement('button');
                exportButton.id = 'platine-export-usb-report';
                exportButton.textContent = 'نسخ تقرير USB الكامل';
                exportButton.style.background = '#087f5b';
                panel.insertBefore(exportButton, panel.querySelector('#platine-stick-result'));
                exportButton.addEventListener('click', function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const copied = window.AndroidHidBridge.copyDiagnosticsToClipboard();
                    if (!copied) throw new Error('تعذر الوصول إلى الحافظة');
                    result.textContent = 'تم نسخ تقرير USB الكامل إلى الحافظة. التقرير محلي ولا يُرسل إلى أي خادم. يمكنك لصقه هنا في المحادثة.';
                  } catch (error) {
                    result.textContent = 'تعذر تصدير التقرير: ' + error.message;
                  }
                });

                panel.querySelector('#platine-stick-repeatability').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.getStickCenterRepeatability());
                    if (!data.success) { result.textContent = data.message; return; }
                    const labels = {
                      INSUFFICIENT_CAPTURES: 'بيانات غير كافية',
                      NO_REPEATED_OFFSET: 'لا يوجد انحراف متكرر',
                      ISOLATED_OFFSET: 'انحراف ظهر مرة واحدة',
                      DIRECTION_INCONSISTENT: 'اتجاه الانحراف غير ثابت',
                      REPEATED_OFFSET: 'انحراف متكرر في نفس الاتجاه'
                    };
                    result.textContent = 'تحليل التكرار — عدد الاختبارات المستقلة: ' + data.captureCount;
                    for (const axis of ['LX','LY','RX','RY']) {
                      const a = data.axes[axis];
                      if (!a) continue;
                      result.textContent += '\\n' + axis + ': ' + (labels[a.status] || a.status) +
                        ' — اختبارات صالحة: ' + a.validCaptureCount +
                        ' — مرات الانحراف: ' + a.affectedCaptureCount;
                      if (Number.isFinite(a.medianAbsoluteOffset))
                        result.textContent += ' — وسيط مقدار الانحراف: ' + a.medianAbsoluteOffset.toFixed(2);
                    }
                    result.textContent += '\\n' + data.explanation +
                      '\\nهذه قراءة فقط؛ لا تغيّر إعدادات اليد ولا تبدأ المعايرة تلقائياً.';
                  } catch (error) {
                    result.textContent = 'تعذر تحليل التكرار: ' + error.message;
                  }
                };

                panel.querySelector('#platine-stick-save-baseline').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.saveStickCenterBaseline());
                    result.textContent = data.message;
                  } catch (error) {
                    result.textContent = 'تعذر حفظ خط الأساس: ' + error.message;
                  }
                };
                panel.querySelector('#platine-stick-compare-baseline').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.compareStickCenterToBaseline());
                    if (!data.success) { result.textContent = data.message; return; }
                    result.textContent = 'مقارنة المركز قبل/بعد: ' + labelStatus(data.status) +
                      '\\nمحاور تحسنت: ' + data.improvedAxes +
                      ' | ثابتة/متعارضة: ' + data.unchangedAxes +
                      ' | تراجعت: ' + data.regressedAxes + ' | متضاربة المؤشرات: ' + data.mixedAxes + '\\n' + data.explanation;
                    if (data.axes) {
                      for (const axis of ['LX','LY','RX','RY']) {
                        const a = data.axes[axis];
                        if (a) {
                          const offsetDelta = a.offsetImprovement;
                          const noiseDelta = a.noiseImprovement;
                          const rangeDelta = a.beforeRange - a.afterRange;
                          const axisStatus = ({
                            IMPROVED: 'تحسن',
                            REGRESSED: 'تراجع',
                            MIXED: 'مختلط: تحسن وتراجع في مؤشرات مختلفة',
                            UNCHANGED: 'مستقر ضمن هامش القياس'
                          })[a.status] || 'حالة غير معروفة';
                          result.textContent += '\\n' + axis + ' — التقييم: ' + axisStatus +
                            '\\n  انحراف المركز المطلق: ' + a.beforeAbsoluteOffset.toFixed(2) +
                            ' ← ' + a.afterAbsoluteOffset.toFixed(2) +
                            ' (فرق التحسن: ' + offsetDelta.toFixed(2) + ')' +
                            '\\n  تذبذب MAD: ' + a.beforeNoiseMad.toFixed(2) +
                            ' ← ' + a.afterNoiseMad.toFixed(2) +
                            ' (فرق التحسن: ' + noiseDelta.toFixed(2) + ')' +
                            '\\n  مدى القراءات أثناء الثبات: ' + a.beforeRange +
                            ' ← ' + a.afterRange +
                            ' (فرق التحسن: ' + rangeDelta + ')' +
                            '\\n  التوصية: ' + (a.recommendation || 'أعد الاختبار قبل اتخاذ قرار.');
                        }
                      }
                    }
                  } catch (error) {
                    result.textContent = 'تعذرت المقارنة: ' + error.message;
                  }
                };


                panel.querySelector('#platine-stick-motion-save').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.saveStickMotionProfileBaseline());
                    result.textContent = data.message;
                  } catch (error) {
                    result.textContent = 'تعذر حفظ خط أساس الحركة: ' + error.message;
                  }
                };
                panel.querySelector('#platine-stick-motion-replace').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  if (!window.confirm('سيتم استبدال خط الأساس السابق لهذه اليد، ولن يمكن استخدامه للمقارنة. هل تريد المتابعة؟')) return;
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.replaceStickMotionProfileBaseline());
                    result.textContent = data.message;
                  } catch (error) {
                    result.textContent = 'تعذر استبدال خط الأساس: ' + error.message;
                  }
                };
                panel.querySelector('#platine-stick-motion-compare').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  try {
                    const data = JSON.parse(window.AndroidHidBridge.compareStickMotionProfileToBaseline());
                    if (!data.success) { result.textContent = data.message; return; }
                    result.textContent = 'مقارنة الحركة قبل/بعد (فرق بعد - قبل):' +
                      '\\nعدد العينات: ' + data.beforeSamples + ' ← ' + data.afterSamples +
                      '\\nتغطية العصا اليسرى: ' + data.leftCoveragePercentDelta.toFixed(1) + ' نقطة مئوية' +
                      '\\nتغطية العصا اليمنى: ' + data.rightCoveragePercentDelta.toFixed(1) + ' نقطة مئوية' +
                      '\\nوسيط فاصل USB: ' + data.medianReportIntervalMsDelta.toFixed(2) + ' ms' +
                      '\\nالمئين 95 لفاصل USB: ' + data.p95ReportIntervalMsDelta.toFixed(2) + ' ms' +
                      '\\nتشتت فاصل USB (MAD): ' + data.reportIntervalMadMsDelta.toFixed(2) + ' ms';
                    for (const axis of ['LX','LY','RX','RY']) {
                      const a = data.axes[axis];
                      if (a) result.textContent += '\\n' + axis +
                        ' — تغير المدى السالب: ' + a.negativeReachDelta.toFixed(1) +
                        ' | الموجب: ' + a.positiveReachDelta.toFixed(1) +
                        ' | تغير عدم التماثل: ' + a.imbalancePercentDelta.toFixed(1) + ' نقطة' +
                        ' | تغير span: ' + a.spanDelta;
                    }
                    result.textContent += '\\n' + data.explanation;
                  } catch (error) {
                    result.textContent = 'تعذرت مقارنة الحركة: ' + error.message;
                  }
                };

                panel.querySelector('#platine-stick-return-start').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  if (!window.AndroidHidBridge || !window.AndroidHidBridge.startStickReturnBaseline()) {
                    result.textContent = 'تعذر بدء اختبار الرجوع. تأكد من اتصال اليد وعدم تشغيل اختبار آخر.';
                    return;
                  }
                  this.disabled = true;
                  result.textContent = 'المرحلة 1/2: اترك العصوين دون لمس لمدة 3 ثوانٍ لتسجيل خط الأساس...';
                  const timer = setInterval(function () {
                    try {
                      const data = JSON.parse(window.AndroidHidBridge.getStickReturnBaselineStatus());
                      result.textContent = 'تسجيل خط الأساس... العينات: ' + data.sampleCount;
                      if (data.complete) {
                        clearInterval(timer);
                        result.textContent = 'تم تسجيل خط الأساس (' + data.sampleCount + ' عينة). الآن حرّك العصا اليسرى إلى أحد الاتجاهات ثم اتركها تعود تمامًا إلى المنتصف. بعد تركها اضغط «سجّل الرجوع بعد الحركة».';
                        panel.querySelector('#platine-stick-return-finish').disabled = false;
                        panel.querySelector('#platine-stick-return-start').disabled = false;
                      }
                    } catch (error) {
                      clearInterval(timer);
                      result.textContent = 'خطأ في خط الأساس: ' + error.message;
                      panel.querySelector('#platine-stick-return-start').disabled = false;
                    }
                  }, 300);
                };
                panel.querySelector('#platine-stick-return-finish').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  if (!window.AndroidHidBridge || !window.AndroidHidBridge.startStickReturnAfterRelease()) {
                    result.textContent = 'تعذر تسجيل الرجوع. أعد تسجيل خط الأساس أولاً.';
                    return;
                  }
                  this.disabled = true;
                  result.textContent = 'المرحلة 2/2: اترك العصوين دون لمس 3 ثوانٍ لقياس المركز بعد الرجوع...';
                  const timer = setInterval(function () {
                    try {
                      const data = JSON.parse(window.AndroidHidBridge.getStickReturnDiagnostic());
                      result.textContent = 'قياس ما بعد الرجوع... العينات: ' + data.sampleCount;
                      if (data.complete) {
                        clearInterval(timer);
                        result.textContent = 'نتيجة اختبار الرجوع: ' + labelStatus(data.status) + '\\nالعينات قبل الحركة: ' + data.baselineSamples +
                          '\\nالعينات بعد الرجوع: ' + data.returnSamples + '\\n' + data.explanation;
                        if (data.axes) {
                          for (const axis of ['LX','LY','RX','RY']) {
                            const a = data.axes[axis];
                            if (a) result.textContent += '\\n' + axis + ': قبل=' + a.baselineMedian.toFixed(2) +
                              ' بعد=' + a.returnMedian.toFixed(2) + ' الفرق=' + a.delta.toFixed(2);
                          }
                        }
                        panel.querySelector('#platine-stick-return-start').disabled = false;
                      }
                    } catch (error) {
                      clearInterval(timer);
                      result.textContent = 'خطأ في قياس الرجوع: ' + error.message;
                      panel.querySelector('#platine-stick-return-start').disabled = false;
                    }
                  }, 300);
                };

                panel.querySelector('#platine-stick-motion').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  if (!window.AndroidHidBridge || !window.AndroidHidBridge.startStickMotionDiagnostic()) {
                    result.textContent = 'تعذر بدء الاختبار. تأكد من اتصال اليد عبر USB وفتح الاتصال.';
                    return;
                  }
                  this.disabled = true;
                  const start = Date.now();
                  result.textContent = 'اترك العصوين أول ثانية، ثم حرّكهما ببطء في دوائر كاملة 3 ثوانٍ، وبعدها أسرع بسلاسة 4 ثوانٍ...';
                  const timer = setInterval(function () {
                    try {
                      const data = JSON.parse(window.AndroidHidBridge.getStickMotionDiagnostic());
                      result.textContent = 'العينات: ' + data.sampleCount +
                        '\\nتغطية الاتجاهات التقليدية للعصا اليسرى: ' + data.leftStickDirectionSectors + '/8' +
                        '\\nالعينات أثناء الحركة: ' + data.leftStickActiveSamples + '\\nأقصى نصف قطر: ' + Number(data.leftStickMaxRadius).toFixed(1) +
                        '\\n' + data.explanation;
                      if (data.angularCoverage) {
                        for (const side of ['left', 'right']) {
                          const coverage = data.angularCoverage[side];
                          if (coverage) result.textContent += '\\n' + (side === 'left' ? 'العصا اليسرى' : 'العصا اليمنى') +
                            ' — التغطية الزاوية: ' + coverage.coveredSectors + '/' + coverage.sectorCount +
                            ' (' + Number(coverage.coveragePercent).toFixed(1) + '%)، الحالة: ' + labelStatus(coverage.status) +
                            (coverage.missingSectors.length ? '\\nقطاعات غير مغطاة: ' + coverage.missingSectors.join(', ') : '');
                        }
                      } else {
                        result.textContent += '\\nالتغطية الزاوية: بيانات غير كافية بعد.';
                      }
                      if (data.rangeAssessment) {
                        result.textContent += '\\nتقييم مدى العصا اليسرى: ' + data.rangeAssessment.leftStatus +
                          '\\nتقييم مدى العصا اليمنى: ' + data.rangeAssessment.rightStatus +
                          '\\n' + data.rangeAssessment.explanation;
                      } else {
                        result.textContent += '\\nتقييم المدى: بيانات غير كافية بعد.';
                      }
                      if (data.motionQuality) {
                        result.textContent += '\\nتحليل تغير القراءات: ' + data.motionQuality.status +
                          '\\n' + data.motionQuality.explanation;
                        if (data.motionQuality.sampleTiming) {
                          const timing = data.motionQuality.sampleTiming;
                          result.textContent += '\\nانتظام وصول تقارير USB (ليس زمن استجابة اليد): وسيط الفاصل ' +
                            Number(timing.medianIntervalMs).toFixed(2) + ' ms | المئين 95: ' +
                            Number(timing.p95IntervalMs).toFixed(2) + ' ms | أكبر فاصل: ' +
                            Number(timing.maxIntervalMs).toFixed(2) + ' ms | تشتت نسبي: ' +
                            Number(timing.jitterPercent).toFixed(1) + '% | فجوات طويلة: ' +
                            timing.longGapCount + ' | طوابع توقيت غير صالحة: ' +
                            timing.invalidIntervalCount + ' | عدد الفواصل: ' + timing.intervalCount +
                            '\\nالفجوة الطويلة تعني تأخر وصول التقرير إلى الهاتف مقارنة بإيقاع الجلسة، ولا تثبت فقدان تقرير من اليد.';
                        } else {
                          result.textContent += '\\nتوقيت العينات: غير متوفر في هذه الجلسة.';
                        }
                        for (const axis of ['LX','LY','RX','RY']) {
                          const q = data.motionQuality.axes[axis];
                          if (q) result.textContent += '\\n' + axis + ' — وسيط التغير: ' +
                            Number(q.medianStep).toFixed(2) + ' | المئين 95: ' +
                            Number(q.p95Step).toFixed(2) + ' | قفزات غير معتادة: ' +
                            q.spikeCount + '/' + q.transitionCount;
                        }
                      } else {
                        result.textContent += '\\nتحليل تغير القراءات: عينات غير كافية.';
                      }
                      if (data.movementProtocol) {
                        const protocol = data.movementProtocol;
                        const bandLabels = {
                          STATIONARY: 'ثبات',
                          SLOW: 'حركة بطيئة مسجلة',
                          MODERATE: 'حركة متوسطة مسجلة',
                          FAST: 'حركة سريعة مسجلة',
                          INSUFFICIENT_TIMING: 'توقيت غير كافٍ'
                        };
                        result.textContent += '\\n\\nبروتوكول ديناميكية الحركة لكل محور:';
                        for (const axis of ['LX','LY','RX','RY']) {
                          const q = protocol.axes[axis];
                          if (!q) continue;
                          result.textContent += '\\n' + axis + ' — ' + bandLabels[q.band] +
                            ' | وسيط معدل الحركة: ' + Number(q.medianUnitsPerSecond).toFixed(1) +
                            ' وحدة/ث | المئين 95: ' + Number(q.p95UnitsPerSecond).toFixed(1) +
                            ' | نسبة الثبات: ' + (Number(q.stationaryRatio) * 100).toFixed(1) + '%' +
                            ' | انعكاسات الاتجاه: ' + q.directionReversalCount +
                            ' | تغيرات مفاجئة: ' + q.abruptChangeCount +
                            ' | فواصل موثوقة: ' + q.validIntervalCount;
                        }
                        if (protocol.phases) {
                          const phaseTitles = {
                            stationary: 'مرحلة الثبات (الثانية الأولى)',
                            slow: 'مرحلة الحركة البطيئة (3 ثوانٍ)',
                            fast: 'مرحلة الحركة الأسرع (4 ثوانٍ)'
                          };
                          for (const phaseName of ['stationary','slow','fast']) {
                            const phaseAxes = protocol.phases[phaseName];
                            if (!phaseAxes) continue;
                            result.textContent += '\\n' + phaseTitles[phaseName] + ':';
                            for (const axis of ['LX','LY','RX','RY']) {
                              const q = phaseAxes[axis];
                              if (q) result.textContent += '\\n' + axis + ' ' + bandLabels[q.band] +
                                ' — وسيط ' + Number(q.medianUnitsPerSecond).toFixed(1) +
                                ' وحدة/ث، قفزات ' + q.abruptChangeCount +
                                '، انعكاسات ' + q.directionReversalCount +
                                '، فواصل موثوقة ' + q.validIntervalCount;
                            }
                          }
                        }
                        result.textContent += '\\n' + protocol.explanation +
                          '\\nمهم: هذه سرعة حركة العصا كما ظهرت في العينات، وليست قياسًا لزمن استجابة اليد أو اللعبة.';
                      } else {
                        result.textContent += '\\nبروتوكول الحركة: توقيت العينات غير كافٍ أو عدد العينات غير مكتمل.';
                      }
                      if (data.sessionDrift) {
                        const session = data.sessionDrift;
                        const sessionLabels = {
                          INSUFFICIENT_DATA: 'بيانات غير كافية',
                          NO_SESSION_SHIFT: 'مستقر بين بداية ونهاية الجلسة',
                          POSSIBLE_SESSION_SHIFT: 'تغير مستمر محتمل في مركز الجلسة',
                          POSSIBLE_TRANSIENT_SHIFT: 'تغير عابر محتمل قرب نهاية الجلسة'
                        };
                        result.textContent += '\\n\\nمقارنة مركز العصا بين بداية الجلسة ونهايتها:';
                        for (const axis of ['LX','LY','RX','RY']) {
                          const q = session.axes[axis];
                          if (!q) continue;
                          result.textContent += '\\n' + axis + ': ' + sessionLabels[q.status] +
                            ' | البداية: ' + Number(q.startMedian).toFixed(1) +
                            ' | النهاية: ' + Number(q.endMedian).toFixed(1) +
                            ' | الفرق: ' + Number(q.delta).toFixed(1) +
                            ' | العينات: ' + q.sampleCount;
                        }
                        result.textContent += '\\nالعينات المستبعدة قرب فجوات USB: ' + session.timingExcludedSampleCount +
                          '\\n' + session.explanation;
                      } else {
                        result.textContent += '\\nمقارنة بداية/نهاية الجلسة: بيانات غير كافية أو مدة التسجيل أقل من 5 ثوانٍ.';
                      }
                                             if (data.sessionDriftRepeatability) {
                         const repeatability = data.sessionDriftRepeatability;
                         const labels = {
                           INSUFFICIENT_CAPTURES: 'نحتاج ثلاثة اختبارات صالحة على الأقل',
                           NO_REPEATED_SHIFT: 'لم يتكرر تغير المركز',
                           ISOLATED_SHIFT: 'تغير معزول ظهر مرة واحدة',
                           DIRECTION_INCONSISTENT: 'تغير المركز ظهر باتجاهات متعاكسة؛ النتيجة غير متسقة',
                           REPEATED_SHIFT: 'تكرر تغير المركز في الاتجاه نفسه عبر جلسات مستقلة'
                         };
                         result.textContent += '\\n\\nتكرار تغير المركز بين الجلسات المستقلة (' + repeatability.captureCount + ' جلسات محفوظة لهذه اليد):';
                         for (const axis of ['LX','LY','RX','RY']) {
                           const q = repeatability.axes[axis];
                           if (!q) continue;
                           result.textContent += '\\n' + axis + ': ' + labels[q.status] +
                             ' | التغير: ' + q.affectedCaptureCount + '/' + q.validCaptureCount +
                             ' | الصالح: ' + q.validCaptureCount;
                         }
                         result.textContent += '\\n' + repeatability.explanation;
                       }
                       if (data.transientDrift) {
                        const transient = data.transientDrift;
                        const statusLabels = {
                          INSUFFICIENT_DATA: 'بيانات غير كافية',
                          NO_TRANSIENT_OFFSET: 'لا يوجد انحراف متقطع مرصود',
                          POSSIBLE_TRANSIENT_OFFSET: 'انحراف متقطع محتمل'
                        };
                        result.textContent += '\\n\\nكشف الانحراف المتقطع قرب المركز:';
                        for (const axis of ['LX','LY','RX','RY']) {
                          const q = transient.axes[axis];
                          if (!q) continue;
                          result.textContent += '\\n' + axis + ': ' + statusLabels[q.status] +
                            ' | نوافذ صالحة: ' + q.stableWindowCount +
                            ' | نوافذ شاذة: ' + q.outlierWindowCount +
                            ' | أقصى فرق: ' + Number(q.maximumDeviation).toFixed(1) +
                            ' | نوافذ مستبعدة بسبب توقيت USB: ' + q.timingExcludedWindowCount;
                        }
                        result.textContent += '\\nالفواصل الزمنية غير الصالحة: ' + transient.invalidTimestampIntervalCount;
                        result.textContent += '\\n' + transient.explanation;
                      } else {
                        result.textContent += '\\nكشف الانحراف المتقطع: لا توجد عينات زمنية كافية أو عينات كافية قرب المركز.';
                      }
                      if (data.transientDriftRepeatability) {
                        const repeatability = data.transientDriftRepeatability;
                        const repeatLabels = {
                          INSUFFICIENT_CAPTURES: 'نحتاج ثلاثة اختبارات مستقلة على الأقل',
                          NO_REPEATED_OFFSET: 'لم يتكرر الانحراف على هذا المحور',
                          ISOLATED_OFFSET: 'ظهر مرة واحدة فقط',
                          REPEATED_OFFSET: 'تكرر في اختبارات مستقلة'
                        };
                        result.textContent += '\\n\\nتكرار الانحراف بين الاختبارات المستقلة (' + repeatability.captureCount + '):';
                        for (const axis of ['LX','LY','RX','RY']) {
                          const q = repeatability.axes[axis];
                          if (!q) continue;
                          result.textContent += '\\n' + axis + ': ' + repeatLabels[q.status] +
                            ' | ' + q.affectedCaptureCount + '/' + q.captureCount;
                        }
                        result.textContent += '\\n' + repeatability.explanation;
                      }
                      if (data.optimizationAdvice) {
                        const advice = data.optimizationAdvice;
                        const findings = Array.isArray(advice.findings) ? advice.findings.filter(finding => finding && typeof finding === 'object' && !Array.isArray(finding)) : [];
                        result.textContent += '\\n\\nمستشار التحسين الذكي (قراءة فقط): ' + findings.length + ' ملاحظات';
                        if (findings.length) {
                          const statusLabels = {
                            INSUFFICIENT_DATA: 'بيانات غير كافية',
                            MOVEMENT_DETECTED: 'تم رصد حركة أثناء اختبار الثبات',
                            EXCESSIVE_NOISE: 'ضوضاء أو تذبذب مرتفع',
                            CENTERED: 'المركز ضمن النطاق المتوقع',
                            POSSIBLE_CENTER_OFFSET: 'احتمال انحراف مركز العصا',
                            INSUFFICIENT_CYCLES: 'دورات غير كافية',
                            REPEATABLE: 'رجوع متكرر ومتقارب',
                            INTERMITTENT_OFFSET: 'انحراف متقطع عند الرجوع',
                            REPEATED_OFFSET: 'انحراف متكرر عند الرجوع',
                            UNSTABLE_BASELINE: 'خط الأساس غير مستقر',
                            UNSTABLE_RETURN: 'الرجوع غير مستقر',
                            RETURN_OFFSET_DETECTED: 'تم رصد فرق بعد الرجوع',
                            CONSISTENT_RETURN: 'رجوع متقارب إلى المركز',
                            INCOMPLETE_SWEEP: 'مسح المدى غير مكتمل',
                            ASYMMETRIC_SWEEP: 'المدى غير متماثل',
                            BALANCED_SWEEP: 'المدى متوازن',
                            CENTER_ONLY: 'العصا بقيت قرب المركز',
                            INCOMPLETE_ANGULAR_COVERAGE: 'التغطية الزاوية غير مكتملة',
                            ANGULAR_GAPS: 'توجد قطاعات زاوية ناقصة',
                            FULL_ANGULAR_COVERAGE: 'التغطية الزاوية مكتملة',
                            NO_SIGNIFICANT_MOVEMENT: 'لم تُرصد حركة كافية للتحليل',
                            REGULAR_TRANSITIONS: 'انتقالات القراءات منتظمة في هذه العينة',
                            IRREGULAR_TRANSITIONS: 'انتقالات القراءات غير منتظمة في هذه العينة',
                            INCOMPARABLE: 'لا يمكن إجراء مقارنة موثوقة',
                            IMPROVED: 'تحسن مقارنة بخط الأساس',
                            UNCHANGED: 'لا يوجد تغير واضح',
                            REGRESSED: 'تراجع مقارنة بخط الأساس',
                            MIXED: 'نتائج مختلطة بين المحاور أو المؤشرات'
                          };
                          const labelStatus = value => statusLabels[value] || value;
                          const findingLabels = {
                            CENTER_OFFSET: 'احتمال انحراف مركز العصا',
                            CENTER_CAPTURE_NOT_TRUSTWORTHY: 'اختبار المركز غير موثوق',
                            REPEATED_STATIONARY_CENTER_OFFSET: 'انحراف مركز متكرر أثناء الثبات',
                            CENTER_CALIBRATION_REVIEW_CANDIDATE: 'مرشح لمراجعة معايرة مركز العصا بعد تأكيد الاختبارات',
                            ISOLATED_STATIONARY_CENTER_OFFSET: 'انحراف مركز ظهر مرة واحدة',
                            DIRECTION_INCONSISTENT_STATIONARY_CENTER_OFFSET: 'اتجاه انحراف المركز غير ثابت',
                            POSSIBLE_TRANSIENT_CENTER_OFFSET: 'احتمال انحراف مؤقت للمركز',
                            REPEATED_TRANSIENT_CENTER_OFFSET: 'انحراف مؤقت متكرر',
                            ISOLATED_TRANSIENT_CENTER_OFFSET: 'انحراف مؤقت معزول',
                            POSSIBLE_TRANSIENT_SESSION_SHIFT: 'تغير مؤقت محتمل للمركز أثناء الجلسة',
                            POSSIBLE_SESSION_CENTER_SHIFT: 'تغير محتمل للمركز أثناء الجلسة',
                            REPEATED_SESSION_CENTER_SHIFT: 'تغير متكرر للمركز عبر الجلسات',
                            DIRECTION_INCONSISTENT_SESSION_CENTER_SHIFT: 'تغير المركز باتجاهات متعاكسة',
                            ISOLATED_SESSION_CENTER_SHIFT: 'تغير مركز معزول',
                            BEFORE_AFTER_PROFILE_DELTAS: 'مقارنة الأداء قبل المعايرة وبعدها',
                            USB_REPORT_TIMING_CONTEXT: 'معلومات توقيت تقارير USB',
                            REPEATED_RETURN_OFFSET: 'انحراف متكرر عند رجوع العصا',
                            INTERMITTENT_RETURN_OFFSET: 'انحراف متقطع عند رجوع العصا',
                            DIRECTIONAL_RANGE_IMBALANCE: 'عدم توازن المدى الاتجاهي',
                            INCOMPLETE_RANGE_CAPTURE: 'مسح المدى غير مكتمل',
                            ANGULAR_COVERAGE_GAPS: 'نقص التغطية الزاوية',
                            MOTION_TRANSITION_OUTLIERS: 'قفزات في انتقالات الحركة'
                          };
                          const priorityLabels = { ACTION: 'يتطلب فحصًا', REVIEW: 'يحتاج مراجعة', INFO: 'معلومة' };
                          const priorityOrder = { ACTION: 0, REVIEW: 1, INFO: 2 };
                          const orderedFindings = findings
                            .map((finding, index) => ({ finding, index }))
                            .sort((a, b) => (priorityOrder[a.finding.priority] ?? 3) - (priorityOrder[b.finding.priority] ?? 3) || a.index - b.index)
                            .map(entry => entry.finding);
                          for (const finding of orderedFindings) {
                            const axes = Array.isArray(finding.axes) ? finding.axes : [];
                            const priority = finding.priority || 'INFO';
                            const code = finding.code || 'UNKNOWN_FINDING';
                            result.textContent += '\\n[' + (priorityLabels[priority] || priority) + '] ' +
                              (findingLabels[code] || code) +
                              (axes.length ? ' — المحاور: ' + axes.join(', ') : '') +
                              '\\nالدليل: ' + (finding.evidence || 'لم يرفق دليل تفصيلي.') +
                              '\\nالخطوة المقترحة: ' + (finding.recommendation || 'أعد الاختبار للحصول على توصية موثوقة.');
                          }
                        } else {
                          result.textContent += '\\nلم تظهر مشكلة مدعومة بالأدلة في هذا الاختبار.';
                        }
                        result.textContent += '\\nلا يغيّر المستشار إعدادات اليد تلقائيًا.';
                      }
                      if (data.axes) {
                        for (const axis of ['LX','LY','RX','RY']) {
                          const a = data.axes[axis];
                          if (a) result.textContent += '\\n' + axis + ': min=' + a.min + ' max=' + a.max +
                            ' مدى=' + a.range + ' عدم تماثل=' + (a.movementObserved ? Number(a.asymmetryPercent).toFixed(1) + '%' : 'غير محسوب (المحور لم يتحرك)');
                        }
                      }
                      if (data.complete || Date.now() - start > 10000) {
                        clearInterval(timer);
                        panel.querySelector('#platine-stick-motion').disabled = false;
                      }
                    } catch (error) {
                      clearInterval(timer);
                      result.textContent = 'خطأ في اختبار الحركة: ' + error.message;
                      panel.querySelector('#platine-stick-motion').disabled = false;
                    }
                  }, 400);
                };
                panel.querySelector('#platine-stick-start').onclick = function () {
                  const result = panel.querySelector('#platine-stick-result');
                  if (!window.AndroidHidBridge || !window.AndroidHidBridge.startStickDiagnostic()) {
                    result.textContent = 'تعذر بدء التشخيص. تأكد من توصيل اليد عبر USB وفتح اتصالها في التطبيق.';
                    return;
                  }
                  this.disabled = true;
                  result.textContent = 'جارٍ جمع العينات... اترك العصوين دون لمس.';
                  const started = Date.now();
                  const timer = setInterval(function () {
                    try {
                      const data = JSON.parse(window.AndroidHidBridge.getStickDiagnostic());
                      result.textContent = 'العينات: ' + data.sampleCount + '\nالحالة: ' + labelStatus(data.status) + '\nموثوقية القياس: ' + (data.confidence * 100).toFixed(1) + '%\n' + data.explanation;
                      if (data.axes) {
                        for (const axis of ['LX','LY','RX','RY']) {
                          const a = data.axes[axis];
                          result.textContent += '\n' + axis + ': الوسيط=' + a.median.toFixed(2) + ' | الانحراف=' + a.offset.toFixed(2) + ' | التذبذب=' + a.mad.toFixed(2) + ' | المدى=' + a.range;
                        }
                      }
                      if (data.complete || Date.now() - started > 7000) {
                        clearInterval(timer);
                        panel.querySelector('#platine-stick-start').disabled = false;
                      }
                    } catch (error) {
                      clearInterval(timer);
                      result.textContent = 'حدث خطأ أثناء قراءة التشخيص: ' + error.message;
                      panel.querySelector('#platine-stick-start').disabled = false;
                    }
                  }, 400);
                };
              });
            })();
        """.trimIndent()
        target.evaluateJavascript(script, null)
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::hidBridge.isInitialized) hidBridge.destroy()
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeJavascriptInterface("AndroidHidBridge")
            webView.destroy()
        }
        super.onDestroy()
    }
}
