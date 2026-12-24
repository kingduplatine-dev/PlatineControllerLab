/* Android USB-HID compatibility layer for the upstream DualShock Calibration GUI.
 * The original application continues to own its UI and controller protocol.
 */
(() => {
  if (!window.AndroidHidBridge) return;

  let currentDevice = null;
  let resolveRequest = null;
  let rejectRequest = null;
  const listeners = new Map();

  const featureIds = [0x09, 0x20, 0x22, 0x80, 0x81, 0x82, 0x83];
  const featureReports = featureIds.map(reportId => ({
    reportId,
    items: [{ reportCount: 64 }]
  }));

  class AndroidHidDevice {
    constructor(info) {
      this.vendorId = Number(info.vendorId);
      this.productId = Number(info.productId);
      this.productName = info.productName || "PlayStation Controller";
      this.manufacturerName = info.manufacturerName || "Sony";
      this.opened = false;
      this.oninputreport = null;
      this.collections = [{ featureReports: [] }];
    }

    async open() {
      const result = window.AndroidHidBridge.openDevice();
      // Older APK bridge builds returned Boolean; newer builds return "OK" or a diagnostic string.
      if (result !== "OK" && result !== true) {
        throw new Error(typeof result === "string" && result.length
          ? result
          : "تعذر فتح واجهة USB HID (رد غير متوقع من جسر Android)");
      }
      const reports = JSON.parse(window.AndroidHidBridge.getFeatureReports() || "[]");
      this.collections = [{ featureReports: reports.map(report => ({
        reportId: Number(report.reportId),
        items: [{ reportCount: Number(report.reportCount) }]
      })) }];
      this.opened = true;
    }

    async close() {
      window.AndroidHidBridge.closeDevice();
      this.opened = false;
    }

    async sendFeatureReport(reportId, data) {
      const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
      const encoded = btoa(String.fromCharCode(...bytes));
      if (!window.AndroidHidBridge.sendFeatureReport(reportId, encoded))
        throw new Error("فشل إرسال HID feature report 0x" + reportId.toString(16));
    }

    async receiveFeatureReport(reportId) {
      const encoded = window.AndroidHidBridge.receiveFeatureReport(reportId);
      if (!encoded) throw new Error("لم تصل استجابة feature report 0x" + reportId.toString(16));
      const raw = atob(encoded);
      const bytes = Uint8Array.from(raw, c => c.charCodeAt(0));
      return new DataView(bytes.buffer);
    }

    async sendReport(reportId, data) {
      const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
      const encoded = btoa(String.fromCharCode(...bytes));
      if (!window.AndroidHidBridge.sendOutputReport(reportId, encoded))
        throw new Error("فشل إرسال HID output report 0x" + reportId.toString(16));
    }
  }

  window.__resolveAndroidHidDevice = json => {
    if (!resolveRequest) return;
    try {
      const info = JSON.parse(json);
      currentDevice = new AndroidHidDevice(info);
      resolveRequest([currentDevice]);
    } catch (error) {
      rejectRequest?.(error);
    }
    resolveRequest = null;
    rejectRequest = null;
  };

  window.__rejectAndroidHidDevice = message => {
    rejectRequest?.(new Error(message || "USB permission denied"));
    resolveRequest = null;
    rejectRequest = null;
  };

  window.__androidHidInput = (reportId, payloadBase64) => {
    if (!currentDevice || !currentDevice.opened || typeof currentDevice.oninputreport !== "function") return;
    const raw = atob(payloadBase64);
    const bytes = Uint8Array.from(raw, c => c.charCodeAt(0));
    currentDevice.oninputreport({
      device: currentDevice,
      reportId,
      data: new DataView(bytes.buffer)
    });
  };

  window.__androidHidDisconnected = () => {
    if (currentDevice) {
      currentDevice.opened = false;
      currentDevice.oninputreport = null;
    }
    for (const callback of listeners.get("disconnect") || []) callback({ device: currentDevice });
    currentDevice = null;
  };

  const androidHid = {
    async getDevices() {
      return currentDevice ? [currentDevice] : [];
    },
    requestDevice() {
      if (resolveRequest) return Promise.reject(new Error("USB permission request already pending"));
      return new Promise((resolve, reject) => {
        resolveRequest = resolve;
        rejectRequest = reject;
        window.AndroidHidBridge.requestDevice();
      });
    },
    addEventListener(type, callback) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(callback);
    },
    removeEventListener(type, callback) {
      const list = listeners.get(type) || [];
      listeners.set(type, list.filter(item => item !== callback));
    }
  };

  // Temporary, read-only diagnostics for verifying Android USB feature-report framing.
  const installDiagnostics = () => {
    if (document.getElementById("android-usb-diagnostics")) return;
    const button = document.createElement("button");
    button.id = "android-usb-diagnostics";
    button.type = "button";
    button.textContent = "USB";
    button.setAttribute("aria-label", "USB diagnostics");
    Object.assign(button.style, {
      position: "fixed", right: "8px", bottom: "8px", zIndex: "2147483647",
      padding: "6px 10px", borderRadius: "8px", border: "1px solid #888",
      background: "#202638", color: "#fff", fontSize: "12px", opacity: "0.85"
    });
    button.addEventListener("click", () => {
      try {
        const diagnostics = JSON.parse(window.AndroidHidBridge.getDiagnostics());
        alert("Android USB HID diagnostics\n\n" +
          "LAST SET_REPORT:\n" + (diagnostics.lastFeatureWrite || "not recorded") + "\n\nLAST GET_REPORT:\n" + diagnostics.lastFeatureRead + "\n\nORDERED TRACE:\n" + (diagnostics.featureTrace || []).join("\n") + "\n\nUSB permission: " + diagnostics.usbPermission);
      } catch (error) {
        alert("تعذر قراءة تشخيص USB: " + error);
      }
    });
    document.body.appendChild(button);
  };
  const copyDiagnostics = async () => {
    const diagnostics = JSON.parse(window.AndroidHidBridge.getDiagnostics());
    const report = [
      "Android USB HID diagnostics",
      "LAST SET_REPORT:",
      diagnostics.lastFeatureWrite || "not recorded",
      "LAST GET_REPORT:",
      diagnostics.lastFeatureRead || "not recorded",
      "ORDERED TRACE:",
      ...(diagnostics.featureTrace || []),
      "USB interface:",
      diagnostics.interface || "unknown",
      "USB permission: " + diagnostics.usbPermission
    ].join("\n");
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(report);
      } else {
        const field = document.createElement("textarea");
        field.value = report;
        field.setAttribute("readonly", "");
        Object.assign(field.style, { position: "fixed", left: "-9999px", top: "0" });
        document.body.appendChild(field);
        field.select();
        const copied = document.execCommand("copy");
        field.remove();
        if (!copied) throw new Error("clipboard unavailable");
      }
      alert("تم نسخ التشخيص. ارجع إلى المحادثة واضغط مطولاً ثم لصق.");
    } catch (error) {
      alert("تعذر النسخ تلقائياً: " + error + "\nاضغط USB لعرض التشخيص.");
    }
  };

  const installCopyButton = () => {
    if (document.getElementById("android-usb-copy")) return;
    const button = document.createElement("button");
    button.id = "android-usb-copy";
    button.type = "button";
    button.textContent = "نسخ";
    button.setAttribute("aria-label", "نسخ تشخيص USB");
    Object.assign(button.style, {
      position: "fixed", right: "8px", bottom: "48px", zIndex: "2147483647",
      padding: "7px 12px", borderRadius: "8px", border: "1px solid #888",
      background: "#176b45", color: "#fff", fontSize: "13px", fontWeight: "600"
    });
    button.addEventListener("click", copyDiagnostics);
    document.body.appendChild(button);
  };

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", () => {
      installDiagnostics();
      installCopyButton();
    }, { once: true });
  } else {
    installDiagnostics();
    installCopyButton();
  }

  try {
    Object.defineProperty(navigator, "hid", { configurable: true, value: androidHid });
  } catch (_) {
    navigator.hid = androidHid;
  }
})();
