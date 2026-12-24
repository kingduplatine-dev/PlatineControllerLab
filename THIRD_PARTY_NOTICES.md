# Third-party notices

This Android application embeds the original **DualShock Calibration GUI** web application at build time.

- Upstream repository: https://github.com/dualshock-tools/dualshock-tools.github.io
- Upstream website: https://dualshock-tools.github.io
- Pinned upstream commit: `f957fccbd37ae508e2c5f7fbf272f26811a131ed`
- License: MIT
- Copyright: (c) 2024 the_al

The upstream source is cloned at the pinned commit by `scripts/prepare-android-web.sh`, built with its original Gulp pipeline, and packaged in the Android APK. Its original interface, translations, controller implementations, tests, dialogs, and assets are retained. The Android-specific compatibility layer is in `android/android-hid-bridge.js` and `AndroidHidBridge.kt`.

The upstream MIT license text is available in the source repository's `LICENSE.txt` and is included in the upstream source checkout used during the build.

The Android USB transport and calibration workflows have passed compilation, but have not yet been validated against the user's physical controller and firmware. Do not treat a successful APK build as proof that calibration or permanent saving has succeeded. Calibration can worsen an already drifting or mechanically worn stick; permanent writes should only be attempted after the USB transport and report lengths are confirmed on the target hardware.

This project is independent and is not affiliated with or endorsed by Sony Interactive Entertainment.
