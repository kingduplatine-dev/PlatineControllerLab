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
new = "  async nvsLock() {\n    // Lock the NVS and verify the controller reports the locked state.\n    try {\n      await this.withTestChannel(async () => {\n        await this.sendFeatureReport(0x80, [3,1]);\n        await this.receiveFeatureReport(0x81);\n      });\n      const status = await this.queryNvStatus();\n      if (status.status !== \"locked\" || status.locked !== true) {\n        throw new Error(\"NVS lock could not be verified: \" + JSON.stringify(status));\n      }\n      return { ok: true, status };\n    } catch(error) {\n      return { ok: false, error };\n    }\n  }\n\n  async nvsUnlock() {\n    // Unlock only when the controller confirms the resulting NVS state.\n    try {\n      await this.withTestChannel(async () => {\n        await this.sendFeatureReport(0x80, [3,2, 101, 50, 64, 12]);\n        await this.receiveFeatureReport(0x81);\n      });\n      const status = await this.queryNvStatus();\n      if (status.status !== \"unlocked\" || status.locked !== false) {\n        throw new Error(\"NVS unlock could not be verified: \" + JSON.stringify(status));\n      }\n      return status;\n    } catch(error) {\n      await sleep(500);\n      throw new Error(l(\"NVS Unlock failed; memory state was not verified\"), { cause: error });\n    }\n  }"
if old not in source:
    raise SystemExit("Could not find exact upstream NVS lock/unlock implementation")
path.write_text(source.replace(old, new, 1), encoding="utf-8")
PYNVS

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
