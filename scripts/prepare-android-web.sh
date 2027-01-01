#!/usr/bin/env bash
set -euo pipefail

UPSTREAM_COMMIT="f957fccbd37ae508e2c5f7fbf272f26811a131ed"
WORK_DIR="$RUNNER_TEMP/dualshock-tools"
rm -rf "$WORK_DIR"
git clone --filter=blob:none https://github.com/dualshock-tools/dualshock-tools.github.io.git "$WORK_DIR"
git -C "$WORK_DIR" checkout "$UPSTREAM_COMMIT"

cp android/android-hid-bridge.js "$WORK_DIR/android-hid-bridge.js"
cp android/mobile.css "$WORK_DIR/mobile.css"

# Patch upstream finetune detection: serialize its complete 0x80/0x81 exchange.
python3 - "$WORK_DIR/js/controllers/ds5-controller.js" <<'PYFIX'
from pathlib import Path
import sys
path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
old = """  async getInMemoryModuleData() {
    // DualSense
    await this.sendFeatureReport(0x80, [12, 2]);
    await sleep(100);
    const data = await this.receiveFeatureReport(0x81);
    const cmd = data.getUint8(0, true);
    const [p1, p2, p3] = [1, 2, 3].map(i => data.getUint8(i, true));

    if(cmd != 129 || p1 != 12 || (p2 != 2 && p2 != 4) || p3 != 2)
      return null;

    return Array.from({ length: 12 }, (_, i) => data.getUint16(4 + i * 2, true));
  }"""
new = """  async getInMemoryModuleData() {
    // This response shares the 0x80/0x81 channel with other test commands.
    // Serialize the complete request/wait/read exchange to prevent response theft.
    return this.withTestChannel(async () => {
      await this.sendFeatureReport(0x80, [12, 2]);
      await sleep(100);
      const data = await this.receiveFeatureReport(0x81);
      const cmd = data.getUint8(0, true);
      const [p1, p2, p3] = [1, 2, 3].map(i => data.getUint8(i, true));

      if(cmd != 129 || p1 != 12 || (p2 != 2 && p2 != 4) || p3 != 2)
        return null;

      return Array.from({ length: 12 }, (_, i) => data.getUint16(4 + i * 2, true));
    });
  }"""
if old not in source:
    raise SystemExit("Could not find exact upstream getInMemoryModuleData implementation")
path.write_text(source.replace(old, new, 1), encoding="utf-8")
PYFIX

# Do not report binary-search success when the iteration limit is reached.
# Restore the original directional value when the target was not reached.
python3 - "$WORK_DIR/js/modals/finetune-modal.js" <<'PYSEARCH'
from pathlib import Path
import sys
path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
old_start = """      lastAdjustedValue: currentValue,
      inputSuffix: inputSuffix,"""
new_start = """      lastAdjustedValue: currentValue,
      originalValue: currentValue,
      inputSuffix: inputSuffix,"""
if source.count(old_start) != 1:
    raise SystemExit("Could not locate unique binary-search state")
source = source.replace(old_start, new_start, 1)
old_method = """  _isBinarySearchConverged(absAxis) {
    const convergenceThreshold = 0.005;
    const diff = Math.abs(absAxis - this.binarySearch.targetAxisMin);
    const hasConverged = diff < convergenceThreshold;
    const maxIterationsReached = this.binarySearch.searchIterations >= this.binarySearch.maxIterations;
    return hasConverged || maxIterationsReached;
  }"""
new_method = """  _isBinarySearchConverged(absAxis) {
    const convergenceThreshold = 0.005;
    const diff = Math.abs(absAxis - this.binarySearch.targetAxisMin);
    return diff < convergenceThreshold;
  }"""
if source.count(old_method) != 1:
    raise SystemExit("Could not locate unique binary-search convergence method")
source = source.replace(old_method, new_method, 1)
old_check = """    if (this._isBinarySearchConverged(absAxis)) {
      this.binarySearch.active = false;
      this.stopContinuousDpadAdjustment();
      return;
    }

    this._updateBinarySearchBounds(midValue, absAxis);"""
new_check = """    if (this._isBinarySearchConverged(absAxis)) {
      this.binarySearch.active = false;
      this.stopContinuousDpadAdjustment();
      return;
    }

    if (this.binarySearch.searchIterations >= this.binarySearch.maxIterations) {
      const failed = this.binarySearch;
      failed.active = false;
      this.stopContinuousDpadAdjustment();
      const originalElement = $(`#finetune${failed.inputSuffix}`);
      originalElement.val(failed.originalValue);
      await this._onFinetuneChange();
      console.warn(
        "Circularity binary search did not converge; original value restored.",
        { suffix: failed.inputSuffix, target: failed.targetAxisMin,
          measured: absAxis, iterations: failed.searchIterations }
      );
      return;
    }

    this._updateBinarySearchBounds(midValue, absAxis);"""
if source.count(old_check) != 1:
    raise SystemExit("Could not locate unique binary-search step completion block")
source = source.replace(old_check, new_check, 1)
path.write_text(source, encoding="utf-8")
PYSEARCH

# Keep the center-calibration dialog visible when a protocol step fails.
# Never auto-retry a command whose acknowledgement was unexpected.
python3 - "$WORK_DIR/js/modals/calib-center-modal.js" <<'PYMODAL'
from pathlib import Path
import sys
path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
old = """  async next() {
    la("calib_next");
    const result = await this.calibrationGenerator.next();
    if (result.done) {
      this.calibrationGenerator = null;
    }
  }"""
new = """  async next() {
    if (this.calibrationFailed) return;
    la("calib_next");
    try {
      const result = await this.calibrationGenerator.next();
      if (result.done) this.calibrationGenerator = null;
    } catch (error) {
      this.calibrationFailed = true;
      await this._hideSpinner();
      $("#calibNext").prop("disabled", true);
      const detail = error?.cause?.message || error?.message || String(error || "Unknown calibration error");
      let usbDiagnostics = null;
      try {
        if (typeof window.AndroidHidBridge?.getDiagnostics === "function") {
          usbDiagnostics = JSON.parse(window.AndroidHidBridge.getDiagnostics() || "null");
        }
      } catch (diagnosticError) {
        usbDiagnostics = { diagnosticReadError: diagnosticError?.message || String(diagnosticError) };
      }
      const diagnosticText = usbDiagnostics
        ? " | USB diagnostics: " + JSON.stringify(usbDiagnostics)
        : "";
      let panel = document.getElementById("platine-calibration-error");
      if (!panel) {
        panel = document.createElement("div");
        panel.id = "platine-calibration-error";
        panel.className = "alert alert-danger mt-3";
        panel.setAttribute("role", "alert");
        document.querySelector("#calibCenterModal .modal-body")?.appendChild(panel);
      }
      panel.textContent = "توقفت المعايرة لحماية اليد. لم تكتمل العملية. لا تعاود المحاولة قبل فحص الاتصال. التفاصيل: " + detail + diagnosticText;
      console.error("Stick center calibration stopped safely:", error);
    }
  }"""
if source.count(old) != 1:
    raise SystemExit("Could not find unique calibration next() implementation")
source = source.replace(old, new, 1)

# The upstream DS5 methods report protocol failures as {ok:false,error}
# instead of throwing. Convert those failures into exceptions so next()
# stops the generator instead of silently advancing to the next sample.
old_helpers = """  async _multiCalibSticksBegin() {
    await this.controller.calibrateSticksBegin();
  }

  async _multiCalibSticksEnd() {
    await this.controller.calibrateSticksEnd();
  }

  async _multiCalibSticksSample() {
    await this.controller.calibrateSticksSample();
  }"""
new_helpers = """  async _runCenterCalibrationCommand(methodName, stage) {
    const controller = this.controller;
    const method = controller && controller[methodName];
    const controllerType = controller?.constructor?.name || typeof controller;
    if (typeof method !== "function") {
      throw new Error(
        "Center calibration API mismatch at " + stage +
        ": controller=" + controllerType +
        ", method=" + methodName + " is " + typeof method
      );
    }

    // Clear any prior result so a stale ACK can never authorize this stage.
    try { window.__platineLastCalibrationAck = null; } catch (_) {}
    // Reset only the cross-adapter channel. Do not write to controller instances:
    // some Android adapters expose a read-only/frozen proxy around the real controller.

    let result;
    try {
      result = await method.call(controller);
    } catch (error) {
      throw new Error(
        "Center calibration " + stage + " threw: " +
        (error?.stack || error?.message || String(error))
      );
    }

    console.info("[Platine calibration]", JSON.stringify({
      stage,
      controllerType,
      methodName,
      resultType: typeof result,
      resultKeys: result && typeof result === "object" ? Object.keys(result) : [],
      ok: result?.ok,
      error: result?.error?.message || result?.error || null
    }));

    if (result === undefined || result === null) {
      // Some wrapped/minified controller adapters discard the method return value.
      // Accept that case only when this exact command produced its own verified ACK.
      const expectedStage = "center-" + stage;
      const ack = controller?.lastCalibrationAck ||
        window.__platineLastCalibrationAck;
      if (ack?.stage !== expectedStage || ack.acknowledged !== true ||
          !Number.isFinite(ack.at) || Date.now() - ack.at > 5000) {
        throw new Error(
          "Center calibration " + stage + " returned " + result +
          " and no matching verified ACK was recorded; controller=" +
          controllerType + "; method=" + methodName
        );
      }
      console.warn("[Platine calibration] verified ACK recovered missing wrapper return", {
        stage, controllerType, methodName, ack
      });
      return { ok: true, recoveredFromVerifiedAck: true, ack };
    }
    if (result.ok !== true) {
      const detail = result.error?.stack || result.error?.message ||
        result.error || JSON.stringify(result);
      throw new Error(
        "Stick center calibration " + stage +
        " was not acknowledged; controller=" + controllerType +
        "; result=" + detail
      );
    }
    return result;
  }

  async _multiCalibSticksBegin() {
    return this._runCenterCalibrationCommand("calibrateSticksBegin", "begin");
  }

  async _multiCalibSticksEnd() {
    return this._runCenterCalibrationCommand("calibrateSticksEnd", "end");
  }

  async _multiCalibSticksSample() {
    return this._runCenterCalibrationCommand("calibrateSticksSample", "sample");
  }"""
if source.count(old_helpers) != 1:
    raise SystemExit("Could not find unique center calibration helper methods")
source = source.replace(old_helpers, new_helpers, 1)

# Center calibration is not considered complete until the controller's NVS
# unlock/lock commit cycle succeeds. Never show the success screen otherwise.
old_finish = """    await this._multiCalibSticksEnd();
    await this._hideSpinner();"""
new_finish = """    await this._multiCalibSticksEnd();
    const saveResult = await this.controller.flash();
    if (!saveResult?.success) {
      throw new Error("Stick center calibration was acknowledged, but persistent save was not confirmed");
    }
    await this._hideSpinner();"""
if source.count(old_finish) != 1:
    raise SystemExit("Could not find unique final center-calibration save point")
source = source.replace(old_finish, new_finish, 1)
path.write_text(source, encoding="utf-8")
PYMODAL

# Serialize each calibration SET_REPORT/GET_REPORT pair on the dedicated 0x82/0x83 channel.
# This prevents concurrent calibration actions from consuming one another's acknowledgements.
python3 - "$WORK_DIR/js/controllers/ds5-controller.js" <<'PYCAL'
from pathlib import Path
import sys

path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
anchor = "  async calibrateSticksBegin() {"
helper = """  async calibrationExchange(payload) {
    const result = (this.calibrationChannel ?? Promise.resolve()).then(async () => {
      await this.sendFeatureReport(0x82, payload);
      const data = await this.receiveFeatureReport(0x83);
      const command = payload.join(",");
      const stages = {
        "1,1,1": ["center-begin", 0x83010101],
        "3,1,1": ["center-sample", 0x83010101],
        "2,1,1": ["center-end", 0x83010102],
        "1,1,2": ["range-begin", 0x83010201],
        "2,1,2": ["range-end", 0x83010202]
      };
      const [stage, expected] = stages[command] || ["unknown", null];
      const actual = data.byteLength >= 4 ? data.getUint32(0, false) : null;
      const acknowledged = expected !== null && actual === expected;
      this.lastCalibrationAck = { stage, expected, actual, acknowledged, at: Date.now() };
      // Publish the protocol result outside the controller instance as some
      // browser adapters proxy methods but do not expose instance properties.
      window.__platineLastCalibrationAck = this.lastCalibrationAck;
      const bytes = Array.from(
        new Uint8Array(data.buffer, data.byteOffset, Math.min(data.byteLength, 16))
      ).map(value => value.toString(16).padStart(2, "0")).join(" ");
      console.info("[Platine calibration ACK]", JSON.stringify({
        stage, expected: expected === null ? null : "0x" + expected.toString(16),
        actual: actual === null ? null : "0x" + actual.toString(16),
        acknowledged, byteLength: data.byteLength, bytes
      }));
      if (!acknowledged) {
        throw new Error("Calibration " + stage + " ACK mismatch: expected " +
          (expected === null ? "known command" : "0x" + expected.toString(16)) +
          ", received " + (actual === null ? "no valid 4-byte ACK" : "0x" + actual.toString(16)));
      }
      try {
        window.AndroidHidBridge?.recordCalibrationAck?.(
          stage,
          expected === null ? "" : "0x" + expected.toString(16),
          actual === null ? "" : "0x" + actual.toString(16),
          bytes
        );
      } catch (_) {}
      return data;
    });
    this.calibrationChannel = result.catch(() => {});
    return result;
  }

"""
if source.count(anchor) != 1:
    raise SystemExit("Could not locate unique calibration method insertion point")
source = source.replace(anchor, helper + anchor, 1)
pairs = {
  "await this.sendFeatureReport(0x82, [1,1,1]);\n\n      // Assert\n      const data = await this.receiveFeatureReport(0x83);":
    "const data = await this.calibrationExchange([1,1,1]);",
  "await this.sendFeatureReport(0x82, [3,1,1]);\n\n      // Assert\n      const data = await this.receiveFeatureReport(0x83);":
    "const data = await this.calibrationExchange([3,1,1]);",
  "await this.sendFeatureReport(0x82, [2,1,1]);\n\n      const data = await this.receiveFeatureReport(0x83);":
    "const data = await this.calibrationExchange([2,1,1]);",
  "await this.sendFeatureReport(0x82, [1,1,2]);\n\n      // Assert\n      const data = await this.receiveFeatureReport(0x83);":
    "const data = await this.calibrationExchange([1,1,2]);",
  "await this.sendFeatureReport(0x82, [2,1,2]);\n\n      // Assert\n      const data = await this.receiveFeatureReport(0x83);":
    "const data = await this.calibrationExchange([2,1,2]);",
}
for old, new in pairs.items():
    if old not in source:
        raise SystemExit("Could not find expected calibration exchange: " + old.splitlines()[0])
    source = source.replace(old, new, 1)
path.write_text(source, encoding="utf-8")
PYCAL

# Harden NVS operations: verify the controller's reported memory state.
python3 - "$WORK_DIR/js/controllers/ds5-controller.js" <<'PYNVS'
from pathlib import Path
import sys

path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
old = """  async nvsLock() {
    // la("ds5_nvlock");
    try {
      await this.sendFeatureReport(0x80, [3,1]);
      await this.receiveFeatureReport(0x81);
      return { ok: true };
    } catch(error) {
      return { ok: false, error };
    }
  }

  async nvsUnlock() {
    // la("ds5_nvunlock");
    try {
      await this.sendFeatureReport(0x80, [3,2, 101, 50, 64, 12]);
      const data = await this.receiveFeatureReport(0x81);
    } catch(error) {
      await sleep(500);
      throw new Error(l("NVS Unlock failed"), { cause: error });
    }
  }"""
new = '''  async nvsLock() {
    // Lock the NVS and verify the controller reports the locked state.
    try {
      await this.withTestChannel(async () => {
        await this.sendFeatureReport(0x80, [3,1]);
        await this.receiveFeatureReport(0x81);
      });
      const status = await this.queryNvStatus();
      if (status.status !== "locked" || status.locked !== true) {
        throw new Error("NVS lock could not be verified: " + JSON.stringify(status));
      }
      return { ok: true, status };
    } catch(error) {
      return { ok: false, error };
    }
  }

  async nvsUnlock() {
    // Unlock only when the controller confirms the resulting NVS state.
    try {
      await this.withTestChannel(async () => {
        await this.sendFeatureReport(0x80, [3,2, 101, 50, 64, 12]);
        await this.receiveFeatureReport(0x81);
      });
      const status = await this.queryNvStatus();
      if (status.status !== "unlocked" || status.locked !== false) {
        throw new Error("NVS unlock could not be verified: " + JSON.stringify(status));
      }
      return status;
    } catch(error) {
      // The unlock command may have reached the controller even if status read failed.
      // Attempt to lock again before returning an error.
      await sleep(500);
      const recovery = await this.nvsLock();
      const recoveryMessage = recovery.ok
        ? " NVS was locked again after the failed verification."
        : " WARNING: NVS lock could not be verified after failed unlock: " +
          (recovery.error?.message || "unknown error");
      throw new Error(
        l("NVS Unlock failed; memory state was not verified") + recoveryMessage,
        { cause: error }
      );
    }
  }'''
if old not in source:
    raise SystemExit("Could not find exact upstream NVS lock/unlock implementation")
path.write_text(source.replace(old, new, 1), encoding="utf-8")
PYNVS
python3 - "$WORK_DIR/js/modals/finetune-modal.js" <<'PYBACKUP'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text(encoding="utf-8")
needle = "    this.original_data = data;\n"
insert = """    this.original_data = data;
    await this._installFineTuneBackup(data);
"""
if needle not in s:
    raise SystemExit("Fine-tune backup insertion point not found")
s = s.replace(needle, insert, 1)
anchor = "  _initEventListeners() {\n"
methods = """  async _installFineTuneBackup(currentValues) {
    // Scope every backup to the actual controller serial; never restore one pad's
    // calibration into another pad. If serial lookup fails, disable backup actions.
    let identity = null;
    try {
      identity = await this.controller.getSerialNumber();
    } catch (error) {
      console.warn("Fine-tune backup unavailable: controller serial could not be read.", error);
    }
    if (typeof identity !== "string" || !identity.trim()) {
      const body = document.querySelector("#finetuneModal .modal-body");
      if (body && !document.getElementById("platine-finetune-backup")) {
        const warning = document.createElement("div");
        warning.id = "platine-finetune-backup";
        warning.className = "alert alert-warning mt-3";
        warning.textContent = "لم نتمكن من قراءة الرقم التسلسلي لليد؛ تم تعطيل النسخ والاستعادة لحماية معايرتها.";
        body.appendChild(warning);
      }
      return;
    }
    identity = identity.trim();
    const key = "platine_finetune_backup_v1_" + encodeURIComponent(identity);
    const valid = values => Array.isArray(values) && values.length === 12 && values.every(v => Number.isInteger(v) && v >= 0 && v <= 65535);
    if (!valid(currentValues)) return;
    const readBackup = () => {
      try {
        const record = JSON.parse(localStorage.getItem(key) || "null");
        return record && record.version === 1 && record.serial === identity && valid(record.values) ? record : null;
      } catch (_) { return null; }
    };
    const saveBackup = values => {
      if (!valid(values)) throw new Error("Invalid 12-value Fine-tune data");
      localStorage.setItem(key, JSON.stringify({version:1, serial:identity, values, savedAt:new Date().toISOString()}));
    };
    if (!readBackup()) saveBackup(currentValues);
    const body = document.querySelector("#finetuneModal .modal-body");
    if (!body || document.getElementById("platine-finetune-backup")) return;
    const panel = document.createElement("section");
    panel.id = "platine-finetune-backup";
    panel.className = "alert alert-secondary mt-3";
    panel.innerHTML = '<div style="font-weight:700;margin-bottom:8px">نسخة احتياطية لمعايرة Fine-tune</div><div style="font-size:12px;margin-bottom:10px">تحفظ 12 قيمة Fine-tune لهذه اليد في هذا التطبيق، ولا تشمل جميع بيانات NVS.</div><div style="display:flex;gap:8px;flex-wrap:wrap"><button type="button" class="btn btn-outline-primary" id="platine-backup-save">حفظ نسخة الآن</button><button type="button" class="btn btn-outline-warning" id="platine-backup-restore">استعادة النسخة</button></div><div id="platine-backup-status" style="margin-top:8px;font-size:12px" aria-live="polite"></div>';
    body.appendChild(panel);
    const status = message => { document.getElementById("platine-backup-status").textContent = message; };
    document.getElementById("platine-backup-save").addEventListener("click", async () => {
      try { const values = await this._readFinetuneData(); saveBackup(values); status("تم حفظ النسخة محليًا لهذا الجهاز."); }
      catch (e) { status("تعذر حفظ النسخة: " + e.message); }
    });
    document.getElementById("platine-backup-restore").addEventListener("click", async () => {
      const record = readBackup();
      if (!record) { status("لا توجد نسخة صالحة لهذا الرقم التسلسلي."); return; }
      if (!window.confirm("سيتم استبدال قيم Fine-tune الحالية بالنسخة الاحتياطية. هل تريد المتابعة؟")) return;
      const button = document.getElementById("platine-backup-restore");
      button.disabled = true;
      try {
        const before = await this._readFinetuneData();
        localStorage.setItem(key + "_before_restore", JSON.stringify({version:1,serial:identity,values:before,savedAt:new Date().toISOString()}));
        await this._writeFinetuneData(record.values);
        const verified = await this._readFinetuneData();
        if (!valid(verified) || verified.some((v,i) => v !== record.values[i])) throw new Error("قراءة التحقق لا تطابق النسخة؛ لم يتم تأكيد الاستعادة.");
        this._initializeFinetuneInputs(verified);
        this.original_data = before;
        this.controller.setHasChangesToWrite(true);
        this.refresh_finetune_sticks();
        status("تمت الاستعادة والتحقق من القيم. اضغط حفظ التغييرات المعتاد لتثبيتها.");
      } catch (e) { status("فشلت الاستعادة أو لم يمكن التحقق منها: " + e.message); }
      finally { button.disabled = false; }
    });
  }

"""
if anchor not in s:
    raise SystemExit("Fine-tune class insertion point not found")
s = s.replace(anchor, methods + anchor, 1)
p.write_text(s, encoding="utf-8")
PYBACKUP
# Add a monotonically increasing raw-input sequence for trustworthy live sampling.
python3 - "$WORK_DIR/js/controller-manager.js" <<'PYSEQ'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text(encoding="utf-8")
needle = "    this.lastRawInput = data;\n"
replacement = needle + "    this.lastRawInputSequence = (this.lastRawInputSequence || 0) + 1;\n"
if s.count(needle) != 1:
    raise SystemExit("Could not locate unique raw input capture point")
p.write_text(s.replace(needle, replacement, 1), encoding="utf-8")
PYSEQ

# Add evidence-based automatic center correction. It uses raw HID bytes, robust
# medians and a reversible local sensitivity probe; noisy axes are never offset-tuned.
python3 - "$WORK_DIR/js/modals/finetune-modal.js" <<'PYAUTO'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text(encoding="utf-8")
needle = "    await this._installFineTuneBackup(data);\n"
replacement = needle + "    await this._installAutoCenterCalibration();\n"
if s.count(needle) != 1:
    raise SystemExit("Could not locate fine-tune initialization hook")
s = s.replace(needle, replacement, 1)

anchor = "  _initEventListeners() {\n"
methods = r'''  async _installAutoCenterCalibration() {
    const body = document.querySelector("#finetuneModal .modal-body");
    if (!body || document.getElementById("platine-auto-center-panel")) return;
    const panel = document.createElement("section");
    panel.id = "platine-auto-center-panel";
    panel.className = "alert alert-secondary mt-3";
    panel.innerHTML = '<div style="font-weight:700;margin-bottom:6px">التصحيح الذكي لمركز العصوين</div><div style="font-size:12px;margin-bottom:9px">يقيس بيانات USB الخام، ويصحح الانحراف الثابت فقط. إذا رصد اهتزازًا أو حركة أثناء القياس فلن يغيّر ذلك المحور.</div><button type="button" class="btn btn-primary" id="platine-auto-center-start">قياس وتصحيح المركز تلقائيًا</button><div id="platine-auto-center-status" style="margin-top:8px;font-size:12px" aria-live="polite">اترك العصوين دون لمس أثناء العملية.</div>';
    body.appendChild(panel);
    const button = document.getElementById("platine-auto-center-start");
    const status = document.getElementById("platine-auto-center-status");
    button.addEventListener("click", async () => {
      button.disabled = true;
      try {
        const result = await this._runAutoCenterCalibration(message => { status.textContent = message; });
        status.textContent = result.message;
      } catch (error) {
        status.textContent = "توقف التصحيح بأمان: " + (error?.message || String(error));
      } finally {
        button.disabled = false;
      }
    });
  }

  async _sampleRawCenterAxis(byte, count = 31) {
    const values = [];
    let lastSequence = this.controller.lastRawInputSequence || 0;
    const deadline = Date.now() + 3500;
    while (values.length < count && Date.now() < deadline) {
      const sequence = this.controller.lastRawInputSequence || 0;
      const report = this.controller.lastRawInput;
      if (sequence > lastSequence && report && typeof report.getUint8 === "function" &&
          report.byteLength >= 4) {
        lastSequence = sequence;
        values.push(report.getUint8(byte));
      }
      await new Promise(resolve => setTimeout(resolve, 4));
    }
    if (values.length < Math.ceil(count * 0.8)) {
      throw new Error("لم تصل تقارير USB خام كافية لقياس المحور بأمان.");
    }
    const sorted = [...values].sort((a, b) => a - b);
    const median = sorted[Math.floor(sorted.length / 2)];
    const spread = sorted[sorted.length - 1] - sorted[0];
    return { median, spread, count: values.length };
  }

  async _runAutoCenterCalibration(report) {
    if (!this.controller?.isConnected?.()) throw new Error("اليد غير متصلة.");
    const current = await this._readFinetuneData();
    if (!Array.isArray(current) || current.length !== 12 ||
        current.some(value => !Number.isInteger(value) || value < 0 || value > 65535)) {
      throw new Error("تعذر قراءة قيم المعايرة الأصلية بشكل صحيح.");
    }
    const original = [...current];
    let working = [...current];
    const inputConfig = this.controller.currentController?.getInputConfig?.();
    const bytes = inputConfig?.stickBytes || { lx: 0, ly: 1, rx: 2, ry: 3 };
    const axes = [
      { suffix: "LX", index: 8, byte: bytes.lx ?? 0 },
      { suffix: "LY", index: 9, byte: bytes.ly ?? 1 },
      { suffix: "RX", index: 10, byte: bytes.rx ?? 2 },
      { suffix: "RY", index: 11, byte: bytes.ry ?? 3 }
    ];
    const reportText = typeof report === "function" ? report : () => {};
    const results = [];
    let changed = false;
    const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
    const writeAndSettle = async values => {
      await this._writeFinetuneData(values);
      await wait(120);
    };
    try {
      for (const axis of axes) {
        reportText("قياس " + axis.suffix + " — اترك العصوين دون لمس...");
        const baseline = await this._sampleRawCenterAxis(axis.byte);
        if (baseline.spread > 2) {
          results.push(axis.suffix + ": اهتزاز/عدم استقرار (" + baseline.spread + " درجات خام)، لم يتم التعديل");
          continue;
        }
        let measured = baseline.median;
        let error = 127.5 - measured;
        if (Math.abs(error) <= 0.5) {
          results.push(axis.suffix + ": المركز مضبوط");
          continue;
        }

        // Probe the local response of this exact center parameter. Every probe is
        // restored before proceeding; no guessed direction or fixed offset is used.
        let slope = null;
        for (const probeStep of [256, 1024, 2048]) {
          const probe = [...working];
          const direction = probe[axis.index] <= 65535 - probeStep ? 1 : -1;
          probe[axis.index] += direction * probeStep;
          await writeAndSettle(probe);
          const probeSample = await this._sampleRawCenterAxis(axis.byte);
          await writeAndSettle(working);
          if (probeSample.spread > 2 || Math.abs(probeSample.median - measured) > 8) continue;
          const observed = probeSample.median - measured;
          if (Math.abs(observed) >= 0.5) {
            slope = observed / (direction * probeStep);
            break;
          }
        }
        if (!Number.isFinite(slope) || Math.abs(slope) < 0.00001) {
          results.push(axis.suffix + ": لم تثبت استجابة آمنة لقيمة المركز؛ لم يتم التعديل");
          continue;
        }

        let axisValue = working[axis.index];
        let bestError = Math.abs(error);
        let accepted = false;
        for (let iteration = 0; iteration < 6; iteration++) {
          let correction = Math.round(error / slope);
          correction = Math.max(-8192, Math.min(8192, correction));
          if (Math.abs(correction) < 1) break;
          const candidateValue = Math.max(0, Math.min(65535, axisValue + correction));
          if (candidateValue === axisValue) break;
          const candidate = [...working];
          candidate[axis.index] = candidateValue;
          await writeAndSettle(candidate);
          const sample = await this._sampleRawCenterAxis(axis.byte);
          if (sample.spread > 2) {
            await writeAndSettle(working);
            results.push(axis.suffix + ": ظهرت حركة/ذبذبة أثناء التصحيح؛ أُعيدت آخر قيمة مستقرة");
            break;
          }
          const nextError = 127.5 - sample.median;
          if (Math.abs(nextError) + 0.01 < bestError) {
            const deltaParameter = candidateValue - axisValue;
            const deltaRaw = sample.median - measured;
            if (deltaParameter !== 0 && deltaRaw !== 0) slope = deltaRaw / deltaParameter;
            working = candidate;
            axisValue = candidateValue;
            measured = sample.median;
            error = nextError;
            bestError = Math.abs(nextError);
            accepted = true;
            changed = true;
            if (bestError <= 0.5) break;
          } else {
            await writeAndSettle(working);
            // A local correction that did not improve is not safe to keep.
            break;
          }
        }
        results.push(axis.suffix + ": " + measured + " (الهدف 127.5)" +
          (accepted ? " — تم تحسين المركز" : " — لم يثبت تحسن"));
      }

      // Read back all 12 values; never claim a correction that did not stick in RAM.
      const verified = await this._readFinetuneData();
      if (!Array.isArray(verified) || verified.length !== 12 ||
          verified.some((value, index) => value !== working[index])) {
        await this._writeFinetuneData(original);
        throw new Error("قراءة التحقق لم تطابق القيم؛ أُعيدت القيم الأصلية.");
      }
      if (changed) {
        this._initializeFinetuneInputs(verified);
        this.controller.setHasChangesToWrite?.(true);
        this.refresh_finetune_sticks();
      }
      const summary = results.join(" | ");
      return {
        changed,
        message: (changed
          ? "اكتمل التصحيح المبدئي والتحقق من قيم الذاكرة. اضغط زر حفظ التغييرات المعتاد لتثبيتها في اليد. "
          : "لم تُغيّر أي قيمة؛ القياسات لا تبرر تعديلًا آمنًا. ") + summary
      };
    } catch (error) {
      // Roll back any partially applied automatic adjustments on an unexpected failure.
      try {
        await this._writeFinetuneData(original);
        const rollback = await this._readFinetuneData();
        if (!Array.isArray(rollback) || rollback.some((value, index) => value !== original[index])) {
          throw new Error("تعذر التحقق من استعادة القيم الأصلية.");
        }
        this._initializeFinetuneInputs(rollback);
      } catch (rollbackError) {
        throw new Error((error?.message || String(error)) + " — تحذير: " +
          (rollbackError?.message || String(rollbackError)));
      }
      throw error;
    }
  }

'''
if s.count(anchor) != 1:
    raise SystemExit("Could not locate unique Finetune event initialization point")
s = s.replace(anchor, methods + anchor, 1)
p.write_text(s, encoding="utf-8")
PYAUTO
python3 - "$WORK_DIR/index.html" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
html = path.read_text(encoding="utf-8")
needle = '<script type="module" src="js/core.js"></script>'
replacement = '''<script src="android-hid-bridge.js"></script>
<script>
/* Android System WebView before API 32 may lack crypto.randomUUID(). */
if (window.crypto && !window.crypto.randomUUID) {
  window.crypto.randomUUID = function () {
    if (window.crypto.getRandomValues) {
      const bytes = new Uint8Array(16);
      window.crypto.getRandomValues(bytes);
      bytes[6] = (bytes[6] & 15) | 64;
      bytes[8] = (bytes[8] & 63) | 128;
      const hex = Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
      return hex.slice(0,8) + "-" + hex.slice(8,12) + "-" + hex.slice(12,16) + "-" + hex.slice(16,20) + "-" + hex.slice(20);
    }
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, c => {
      const r = Math.random() * 16 | 0;
      return (c === "x" ? r : (r & 3 | 8)).toString(16);
    });
  };
}
</script>
''' + needle
if needle not in html:
    raise SystemExit("Could not locate upstream core.js script tag")
html = html.replace(needle, replacement, 1)
css_needle = '<link rel="stylesheet" href="css/finetune.css">'
css_replacement = css_needle + '\n<link rel="stylesheet" href="mobile.css">'
if css_needle not in html:
    raise SystemExit("Could not locate upstream finetune.css link")
path.write_text(html.replace(css_needle, css_replacement, 1), encoding="utf-8")
PY

(cd "$WORK_DIR" && npm ci)
# Remove unused or vulnerable upstream build tooling and pin patched compatible releases.
# Production JavaScript/CSS are minified by Rollup/Terser and clean-css; HTML minification
# is intentionally omitted because html-minifier-terser has unresolved security advisories.
python3 - "$WORK_DIR/package.json" "$WORK_DIR/gulpfile.js" <<'PYDEPS'
import json
import sys
from pathlib import Path
package_path, gulp_path = map(Path, sys.argv[1:])
package = json.loads(package_path.read_text(encoding="utf-8"))
removed = ("gulp-htmlmin", "gulp-svgmin", "rollup-stream", "html-minifier-terser", "gulp-sourcemaps")
for name in removed:
    package.get("devDependencies", {}).pop(name, None)
package.setdefault("devDependencies", {})["@rollup/plugin-terser"] = "^1.1.0"
package["devDependencies"]["glob"] = "^15.0.14"
package_path.write_text(json.dumps(package, indent=4) + "\n", encoding="utf-8")
gulp = gulp_path.read_text(encoding="utf-8")
gulp = "\n".join(line for line in gulp.splitlines() if
    "import htmlmin from 'gulp-htmlmin';" not in line and
    "import sourcemaps from 'gulp-sourcemaps';" not in line) + "\n"
gulp = gulp.replace("    .pipe(gulpif(!isProduction, sourcemaps.init()))\n", "")
gulp = gulp.replace("    stream = stream.pipe(sourcemaps.write());\n", "")
html_start = "  if (isProduction) {\n    // Use htmlmin to minify the content"
html_end = "\n  // Write the processed HTML file"
if html_start in gulp:
    block_start = gulp.index(html_start)
    block_end = gulp.index(html_end, block_start)
    gulp = gulp[:block_start] + "  // HTML whitespace is preserved; JavaScript and CSS are minified separately.\n" + gulp[block_end:]
for forbidden in ("htmlmin from 'gulp-htmlmin'", "sourcemaps from 'gulp-sourcemaps'", "sourcemaps.init()", "sourcemaps.write()", "html-minifier-terser"):
    if forbidden in gulp:
        raise SystemExit("Removed build dependency is still referenced: " + forbidden)
if any(name in package.get("devDependencies", {}) for name in removed):
    raise SystemExit("A removed build dependency remains in package.json")
if package["devDependencies"]["glob"] != "^15.0.14" or package["devDependencies"]["@rollup/plugin-terser"] != "^1.1.0":
    raise SystemExit("Patched build dependency versions were not applied")
gulp_path.write_text(gulp, encoding="utf-8")
print("Removed unused/vulnerable HTML minifier and sourcemap tooling; updated glob and Rollup Terser.")
PYDEPS
(cd "$WORK_DIR" && npm install --package-lock-only --ignore-scripts)
python3 - "$WORK_DIR/package-lock.json" <<'PYLOCK'
import json
import sys
from pathlib import Path
lock = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
packages = lock.get("packages", {})
removed = ("node_modules/gulp-htmlmin", "node_modules/gulp-svgmin", "node_modules/rollup-stream", "node_modules/html-minifier-terser", "node_modules/gulp-sourcemaps", "node_modules/html-minifier")
present = [name for name in removed if name in packages]
if present:
    raise SystemExit("Unused vulnerable build dependency trees remain in lockfile: " + ", ".join(present))
print("Unused legacy build plugins and vulnerable dependency trees removed from manifest and lockfile.")
PYLOCK
(cd "$WORK_DIR" && npm ci)
# Apply only non-breaking fixes allowed by the pinned dependency ranges.
# Keep unresolved advisories visible in the dedicated audit step; never force major upgrades.
(cd "$WORK_DIR" && npm audit fix || echo "npm audit fix reported remaining advisories; continuing to the explicit audit and build checks.")
(cd "$WORK_DIR" && npm run build:prod)
# Bundle all runtime UI dependencies locally. The Android app must render fully offline;
# remote CDN failures previously left Bootstrap and Font Awesome styles unavailable.
(cd "$WORK_DIR" && npm install --no-save --package-lock=false bootstrap@5.3.3 jquery@3.7.1 @fortawesome/fontawesome-free@6.6.0)

mkdir -p "$WORK_DIR/dist/vendor/bootstrap" "$WORK_DIR/dist/vendor/fontawesome" "$WORK_DIR/dist/vendor/jquery"
cp "$WORK_DIR/node_modules/bootstrap/dist/css/bootstrap.min.css" "$WORK_DIR/dist/vendor/bootstrap/"
cp "$WORK_DIR/node_modules/bootstrap/dist/css/bootstrap.rtl.min.css" "$WORK_DIR/dist/vendor/bootstrap/"
cp "$WORK_DIR/node_modules/bootstrap/dist/js/bootstrap.bundle.min.js" "$WORK_DIR/dist/vendor/bootstrap/"
cp "$WORK_DIR/node_modules/jquery/dist/jquery.min.js" "$WORK_DIR/dist/vendor/jquery/"
cp "$WORK_DIR/node_modules/@fortawesome/fontawesome-free/css/fontawesome.min.css" "$WORK_DIR/dist/vendor/fontawesome/"
cp "$WORK_DIR/node_modules/@fortawesome/fontawesome-free/css/all.min.css" "$WORK_DIR/dist/vendor/fontawesome/"
cp -a "$WORK_DIR/node_modules/@fortawesome/fontawesome-free/webfonts" "$WORK_DIR/dist/vendor/fontawesome/"
# Some Font Awesome CSS builds resolve font URLs from the app root; keep both paths available.
cp -a "$WORK_DIR/node_modules/@fortawesome/fontawesome-free/webfonts" "$WORK_DIR/dist/vendor/webfonts"
cp "$WORK_DIR/node_modules/bootstrap/LICENSE" "$WORK_DIR/dist/vendor/bootstrap/LICENSE"
cp "$WORK_DIR/node_modules/jquery/LICENSE.txt" "$WORK_DIR/dist/vendor/jquery/LICENSE.txt"
cp "$WORK_DIR/node_modules/@fortawesome/fontawesome-free/LICENSE.txt" "$WORK_DIR/dist/vendor/fontawesome/LICENSE.txt"

# Rewrite both HTML and bundled JS (including runtime RTL/LTR switching) to local assets.
python3 - "$WORK_DIR/dist" <<'PYVENDOR'
from pathlib import Path
import sys
root = Path(sys.argv[1])
replacements = {
  "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css": "vendor/bootstrap/bootstrap.min.css",
  "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.rtl.min.css": "vendor/bootstrap/bootstrap.rtl.min.css",
  "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/js/bootstrap.bundle.min.js": "vendor/bootstrap/bootstrap.bundle.min.js",
  "https://cdn.jsdelivr.net/npm/@fortawesome/fontawesome-free@6.6.0/css/fontawesome.min.css": "vendor/fontawesome/fontawesome.min.css",
  "https://cdn.jsdelivr.net/npm/@fortawesome/fontawesome-free@6.6.0/css/all.min.css": "vendor/fontawesome/all.min.css",
  "https://code.jquery.com/jquery-3.7.1.min.js": "vendor/jquery/jquery.min.js",
}
for path in list(root.rglob("*.html")) + list(root.rglob("*.js")):
  try: source = path.read_text(encoding="utf-8")
  except (UnicodeDecodeError, OSError): continue
  updated = source
  for remote, local in replacements.items(): updated = updated.replace(remote, local)
  if updated != source: path.write_text(updated, encoding="utf-8")
# Fail the build if any app runtime dependency still points to a CDN.
for path in list(root.rglob("*.html")) + list(root.rglob("*.js")):
  try: source = path.read_text(encoding="utf-8")
  except (UnicodeDecodeError, OSError): continue
  if any(host in source for host in ("cdn.jsdelivr.net/npm/bootstrap", "cdn.jsdelivr.net/npm/@fortawesome", "code.jquery.com")):
    raise SystemExit("External UI dependency remains in Android bundle: " + str(path))
PYVENDOR
mkdir -p app/src/main/assets/www
cp -a "$WORK_DIR/dist/." app/src/main/assets/www/
cp "$WORK_DIR/android-hid-bridge.js" app/src/main/assets/www/android-hid-bridge.js
cp "$WORK_DIR/mobile.css" app/src/main/assets/www/mobile.css
