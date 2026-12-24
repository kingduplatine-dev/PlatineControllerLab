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

# Harden NVS operations: never report success unless the controller confirms
# the expected locked/unlocked state through its read-only status command.
python3 - "$WORK_DIR/js/controllers/ds5-controller.js" <<'PYNVS'
from pathlib import Path
import sys
path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")
old = "  async nvsLock() {\n    // la(\"ds5_nvlock\");\n    try {\n      await this.sendFeatureReport(0x80, [3,1]);\n      await this.receiveFeatureReport(0x81);\n      return { ok: true };\n    } catch(error) {\n      return { ok: false, error };\n    }\n  }\n\n  async nvsUnlock() {\n    // la(\"ds5_nvunlock\");\n    try {\n      await this.sendFeatureReport(0x80, [3,2, 101, 50, 64, 12]);\n      const data = await this.receiveFeatureReport(0x81);\n    } catch(error) {\n      await sleep(500);\n      throw new Error(l(\"NVS Unlock failed\"), { cause: error });\n    }\n  }"
new = "  async nvsLock() {\n    // Lock the NVS and verify the controller reports the locked state.\n    try {\n      await this.withTestChannel(async () => {\n        await this.sendFeatureReport(0x80, [3,1]);\n        await this.receiveFeatureReport(0x81);\n      });\n      const status = await this.queryNvStatus();\n      if (status.status !== \"locked\" || status.locked !== true) {\n        throw new Error(\"NVS lock could not be verified: \" + JSON.stringify(status));\n      }\n      return { ok: true, status };\n    } catch(error) {\n      return { ok: false, error };\n    }\n  }\n\n  async nvsUnlock() {\n    // Unlock only when the controller confirms the resulting NVS state.\n    try {\n      await this.withTestChannel(async () => {\n        await this.sendFeatureReport(0x80, [3,2, 101, 50, 64, 12]);\n        await this.receiveFeatureReport(0x81);\n      });\n      const status = await this.queryNvStatus();\n      if (status.status !== \"unlocked\" || status.locked !== false) {\n        throw new Error(\"NVS unlock could not be verified: \" + JSON.stringify(status));\n      }\n      return status;\n    } catch(error) {\n      // The unlock command may have reached the controller even if status read failed.\n      // Attempt to lock again before returning an error.\n      await sleep(500);\n      const recovery = await this.nvsLock();\n      const recoveryMessage = recovery.ok\n        ? \' NVS was locked again after the failed verification.\'\n        : \' WARNING: NVS lock could not be verified after failed unlock: \' +\n          (recovery.error?.message || \'unknown error\');\n      throw new Error(\n        l(\\"NVS Unlock failed; memory state was not verified\\") + recoveryMessage,\n        { cause: error }\n      );\n    }\n  }"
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
    const serial = await this.controller.getSerialNumber().catch(() => null);
    const identity = String(serial || "unknown").trim();
    const key = "platine_finetune_backup_v1_" + identity;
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
    panel.innerHTML = '<div style="font-weight:700;margin-bottom:8px">نسخة احتياطية لمعايرة Fine-tune</div><div style="font-size:12px;margin-bottom:10px">تحفظ 12 قيمة Fine-tune لهذا الرقم التسلسلي فقط، ولا تشمل جميع بيانات NVS.</div><div style="display:flex;gap:8px;flex-wrap:wrap"><button type="button" class="btn btn-outline-primary" id="platine-backup-save">حفظ نسخة الآن</button><button type="button" class="btn btn-outline-warning" id="platine-backup-restore">استعادة النسخة</button></div><div id="platine-backup-status" style="margin-top:8px;font-size:12px" aria-live="polite"></div>';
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
python3 - "$WORK_DIR/index.html" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
html = path.read_text(encoding="utf-8")
needle = '<script type="module" src="js/core.js"></script>'
replacement = '<script src="android-hid-bridge.js"></script>\n' + needle
if needle not in html:
    raise SystemExit("Could not locate upstream core.js script tag")
html = html.replace(needle, replacement, 1)
css_needle = '<link rel="stylesheet" href="css/finetune.css">'
css_replacement = css_needle + '\n<link rel="stylesheet" href="mobile.css">'
if css_needle not in html:
    raise SystemExit("Could not locate upstream finetune.css link")
path.write_text(html.replace(css_needle, css_replacement, 1), encoding="utf-8")
PY

(cd "$WORK_DIR" && npm ci && npm run build:prod)
mkdir -p app/src/main/assets/www
cp -a "$WORK_DIR/dist/." app/src/main/assets/www/
cp "$WORK_DIR/android-hid-bridge.js" app/src/main/assets/www/android-hid-bridge.js
cp "$WORK_DIR/mobile.css" app/src/main/assets/www/mobile.css
