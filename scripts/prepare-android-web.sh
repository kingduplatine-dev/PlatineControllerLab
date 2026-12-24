#!/usr/bin/env bash
set -euo pipefail

UPSTREAM_COMMIT="f957fccbd37ae508e2c5f7fbf272f26811a131ed"
WORK_DIR="$RUNNER_TEMP/dualshock-tools"
rm -rf "$WORK_DIR"
git clone --filter=blob:none https://github.com/dualshock-tools/dualshock-tools.github.io.git "$WORK_DIR"
git -C "$WORK_DIR" checkout "$UPSTREAM_COMMIT"

cp android/android-hid-bridge.js "$WORK_DIR/android-hid-bridge.js"
python3 - "$WORK_DIR/index.html" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
html = path.read_text(encoding="utf-8")
needle = '<script type="module" src="js/core.js"></script>'
replacement = '<script src="android-hid-bridge.js"></script>\n' + needle
if needle not in html:
    raise SystemExit("Could not locate upstream core.js script tag")
path.write_text(html.replace(needle, replacement, 1), encoding="utf-8")
PY

(cd "$WORK_DIR" && npm ci && npm run build:prod)
mkdir -p app/src/main/assets/www
cp -a "$WORK_DIR/dist/." app/src/main/assets/www/
cp "$WORK_DIR/android-hid-bridge.js" app/src/main/assets/www/android-hid-bridge.js
