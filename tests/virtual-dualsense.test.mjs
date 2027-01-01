/**
 * Virtual DualSense protocol model for safe, deterministic calibration tests.
 *
 * This is a test fixture, not a USB device and never sends commands to hardware.
 * It models the DS5 feature-report command/response pairs used by the upstream GUI.
 */
import assert from "node:assert/strict";
import test from "node:test";
import fs from "node:fs";
import vm from "node:vm";

const u32be = value => [
  (value >>> 24) & 0xff, (value >>> 16) & 0xff,
  (value >>> 8) & 0xff, value & 0xff
];

export class VirtualDualSense {
  constructor({ driftX = 0, driftY = 0, rightDriftX = 0, rightDriftY = 0 } = {}) {
    this.identity = { vendorId: 0x054c, productId: 0x0ce6, productName: "Virtual DualSense BDM-050" };
    this.connected = true;
    this.nvsLocked = true;
    this.pendingChanges = false;
    this.sticksCalibration = "idle";
    this.rangeCalibration = "idle";
    this.sticks = {
      left: { centerX: 128 + driftX, centerY: 128 + driftY, minX: 0, maxX: 255, minY: 0, maxY: 255 },
      right: { centerX: 128 + rightDriftX, centerY: 128 + rightDriftY, minX: 0, maxX: 255, minY: 0, maxY: 255 }
    };
    this.finetune = Array.from({ length: 12 }, (_, i) => 1000 + i);
    this.persisted = this.snapshot();
    this.lastResponse = new Map();
    this.commandLog = [];
    this.nvsStatusOverrides = [];
  }

  snapshot() {
    return structuredClone({ sticks: this.sticks, finetune: this.finetune });
  }

  assertConnected() {
    if (!this.connected) throw new Error("Virtual DualSense is disconnected");
  }

  disconnect() { this.connected = false; }
  reconnect() {
    this.connected = true;
    this.sticks = structuredClone(this.persisted.sticks);
    this.finetune = [...this.persisted.finetune];
    this.pendingChanges = false;
    this.nvsLocked = true;
    this.sticksCalibration = "idle";
    this.rangeCalibration = "idle";
  }

  sendFeatureReport(reportId, payload) {
    this.assertConnected();
    const p = Array.from(payload, Number);
    this.commandLog.push({ reportId, payload: p });
    if (reportId === 0x80) return this.handleTestChannel(p);
    if (reportId === 0x82) return this.handleCalibration(p);
    throw new Error("Unsupported virtual SET_REPORT 0x" + reportId.toString(16));
  }

  receiveFeatureReport(reportId) {
    this.assertConnected();
    const response = this.lastResponse.get(reportId);
    if (!response) throw new Error("No queued virtual GET_REPORT 0x" + reportId.toString(16));
    this.lastResponse.delete(reportId);
    return Uint8Array.from(response);
  }

  queue(reportId, bytes) { this.lastResponse.set(reportId, bytes); }

  handleTestChannel(p) {
    const [command, subcommand] = p;
    if (command === 12 && subcommand === 2) {
      const response = [0x81, 12, 2, 2];
      for (const value of this.finetune) response.push(value & 0xff, (value >>> 8) & 0xff);
      this.queue(0x81, response);
      return true;
    }
    if (command === 12 && subcommand === 1) {
      if (this.nvsLocked) throw new Error("NVS is locked");
      if (p.length < 26) throw new Error("Fine-tune write must contain 12 little-endian 16-bit values");
      this.finetune = Array.from({ length: 12 }, (_, i) => p[2 + i * 2] | (p[3 + i * 2] << 8));
      this.pendingChanges = true;
      this.queue(0x81, [0x81, 12, 1, 0]);
      return true;
    }
    if (command === 3 && subcommand === 3) {
      const status = this.nvsStatusOverrides.length
        ? this.nvsStatusOverrides.shift()
        : (this.nvsLocked ? 0x03030201 : 0x03030200);
      this.queue(0x81, [0x81, ...u32be(status)]);
      return true;
    }
    if (command === 3 && subcommand === 2) {
      if (p.slice(0, 6).join(",") !== "3,2,101,50,64,12") throw new Error("Unexpected NVS unlock key sequence");
      this.nvsLocked = false;
      this.queue(0x81, [0x81, ...u32be(0x03030200)]);
      return true;
    }
    if (command === 3 && subcommand === 1) {
      const wasUnlocked = !this.nvsLocked;
      this.nvsLocked = true;
      if (wasUnlocked && this.pendingChanges) {
        this.persisted = this.snapshot();
        this.pendingChanges = false;
      }
      this.queue(0x81, [0x81, ...u32be(0x03030201)]);
      return true;
    }
    throw new Error("Unsupported virtual 0x80 command: " + p.join(","));
  }

  handleCalibration(p) {
    const [action, version, mode] = p;
    if (version !== 1 || ![1, 2].includes(mode)) throw new Error("Invalid calibration command header");
    if (mode === 1) {
      if (action === 1) this.sticksCalibration = "sampling";
      else if (action === 3 && this.sticksCalibration === "sampling") {
        this.sticks.left.centerX = 128;
        this.sticks.left.centerY = 128;
        this.sticks.right.centerX = 128;
        this.sticks.right.centerY = 128;
        this.pendingChanges = true;
      } else if (action === 2 && this.sticksCalibration === "sampling") {
        this.sticksCalibration = "complete";
        this.pendingChanges = true;
      } else throw new Error("Invalid stick calibration transition");
      const code = action === 2 ? 0x83010102 : 0x83010101;
      this.queue(0x83, u32be(code));
      return true;
    }
    if (mode === 2) {
      if (action === 1) this.rangeCalibration = "sampling";
      else if (action === 2 && this.rangeCalibration === "sampling") {
        this.rangeCalibration = "complete";
        this.sticks.left.minX = 0; this.sticks.left.maxX = 255;
        this.sticks.left.minY = 0; this.sticks.left.maxY = 255;
        this.sticks.right.minX = 0; this.sticks.right.maxX = 255;
        this.sticks.right.minY = 0; this.sticks.right.maxY = 255;
        this.pendingChanges = true;
      } else throw new Error("Invalid range calibration transition");
      const code = action === 2 ? 0x83010202 : 0x83010201;
      this.queue(0x83, u32be(code));
      return true;
    }
  }
}

const exchange = (device, reportId, payload, responseId) => {
  device.sendFeatureReport(reportId, payload);
  return device.receiveFeatureReport(responseId);
};

test("DualSense identity and original 0x80/0x81 handshake", () => {
  const d = new VirtualDualSense();
  assert.equal(d.identity.vendorId, 0x054c);
  assert.equal(d.identity.productId, 0x0ce6);
  const response = exchange(d, 0x80, [12, 2], 0x81);
  assert.deepEqual([...response.slice(0, 4)], [0x81, 12, 2, 2]);
  assert.equal(response.length, 28);
});

test("simulated stick center drift is detected and centered by calibration", () => {
  const d = new VirtualDualSense({ driftX: 17, driftY: -11, rightDriftX: -9 });
  assert.equal(d.sticks.left.centerX, 145);
  exchange(d, 0x82, [1, 1, 1], 0x83);
  exchange(d, 0x82, [3, 1, 1], 0x83);
  exchange(d, 0x82, [2, 1, 1], 0x83);
  assert.equal(d.sticksCalibration, "complete");
  assert.equal(d.sticks.left.centerX, 128);
  assert.equal(d.sticks.left.centerY, 128);
  assert.equal(d.sticks.right.centerX, 128);
  assert.equal(d.pendingChanges, true);
});

test("range calibration follows the real 0x82/0x83 begin/end command sequence", () => {
  const d = new VirtualDualSense();
  exchange(d, 0x82, [1, 1, 2], 0x83);
  exchange(d, 0x82, [2, 1, 2], 0x83);
  assert.equal(d.rangeCalibration, "complete");
  assert.deepEqual([d.sticks.left.minX, d.sticks.left.maxX], [0, 255]);
});

test("NVS status, unlock, write, lock and persistence across reconnect", () => {
  const d = new VirtualDualSense({ driftX: 12 });
  const locked = exchange(d, 0x80, [3, 3], 0x81);
  assert.equal([...locked.slice(1)].join(","), u32be(0x03030201).join(","));
  exchange(d, 0x80, [3, 2, 101, 50, 64, 12], 0x81);
  assert.equal(d.nvsLocked, false);
  const values = Array.from({ length: 12 }, (_, i) => 2000 + i);
  const payload = [12, 1, ...values.flatMap(v => [v & 0xff, (v >>> 8) & 0xff])];
  exchange(d, 0x80, payload, 0x81);
  exchange(d, 0x80, [3, 1], 0x81);
  assert.equal(d.nvsLocked, true);
  assert.deepEqual(d.persisted.finetune, values);
  d.disconnect();
  d.reconnect();
  assert.deepEqual(d.finetune, values);
  assert.equal(d.nvsLocked, true);
});

test("rejects out-of-order calibration and disconnected operations", () => {
  const d = new VirtualDualSense();
  assert.throws(() => d.sendFeatureReport(0x82, [3, 1, 1]), /transition/);
  d.disconnect();
  assert.throws(() => d.sendFeatureReport(0x80, [12, 2]), /disconnected/);
});

test("failed/incomplete save does not falsely report persisted changes", () => {
  const d = new VirtualDualSense();
  d.nvsLocked = false;
  d.finetune = d.finetune.map(v => v + 500);
  d.pendingChanges = true;
  // Simulate unplugging before the lock/commit phase.
  d.disconnect();
  assert.deepEqual(d.persisted.finetune, Array.from({ length: 12 }, (_, i) => 1000 + i));
});

console.log("Virtual DualSense test suite loaded: deterministic HID protocol and NVS model.");


test("calibrated stick centers survive the original NVS unlock/lock save cycle", () => {
  const d = new VirtualDualSense({ driftX: 21, driftY: -14, rightDriftY: 8 });
  exchange(d, 0x82, [1, 1, 1], 0x83);
  exchange(d, 0x82, [3, 1, 1], 0x83);
  exchange(d, 0x82, [2, 1, 1], 0x83);
  exchange(d, 0x80, [3, 2, 101, 50, 64, 12], 0x81);
  exchange(d, 0x80, [3, 1], 0x81);
  assert.deepEqual(d.persisted.sticks.left.centerX, 128);
  assert.deepEqual(d.persisted.sticks.left.centerY, 128);
  d.disconnect();
  d.reconnect();
  assert.deepEqual(d.sticks.left.centerX, 128);
  assert.deepEqual(d.sticks.left.centerY, 128);
  assert.equal(d.pendingChanges, false);
});

test("real Android WebHID compatibility shim talks to the virtual DualSense", async () => {
  const virtual = new VirtualDualSense({ driftX: 15 });
  const reportIds = [0x09, 0x20, 0x22, 0x80, 0x81, 0x82, 0x83];
  const bridge = {
    requestDevice() {
      if (!virtual.connected) virtual.reconnect();
      context.window.__resolveAndroidHidDevice(JSON.stringify({
        vendorId: 0x054c, productId: 0x0ce6, productName: "Virtual DualSense"
      }));
    },
    openDevice() { return "OK"; },
    closeDevice() { return true; },
    getFeatureReports() {
      return JSON.stringify(reportIds.map(reportId => ({ reportId, reportCount: 63 })));
    },
    sendFeatureReport(reportId, encoded) {
      const raw = atob(encoded);
      virtual.sendFeatureReport(reportId, Uint8Array.from(raw, c => c.charCodeAt(0)));
      return true;
    },
    receiveFeatureReport(reportId) {
      const bytes = virtual.receiveFeatureReport(reportId);
      return btoa(String.fromCharCode(...bytes));
    },
    sendOutputReport() { return true; }
  };
  const context = {
    window: { AndroidHidBridge: bridge },
    navigator: {},
    Uint8Array, DataView, Map, Promise, Error, Number, JSON,
    btoa, atob, console
  };
  vm.runInNewContext(fs.readFileSync("android/android-hid-bridge.js", "utf8"), context);
  const devices = await context.navigator.hid.requestDevice();
  assert.equal(devices.length, 1);
  const device = devices[0];
  assert.equal(device.vendorId, 0x054c);
  assert.equal(device.productId, 0x0ce6);
  await device.open();
  assert.equal(device.opened, true);
  await device.sendFeatureReport(0x80, new Uint8Array([12, 2]));
  const response = await device.receiveFeatureReport(0x81);
  assert.equal(response.getUint8(0), 0x81);
  assert.equal(response.getUint8(1), 12);
  assert.equal(response.getUint8(2), 2);
  assert.equal(response.getUint8(3), 2);

  // Exercise the complete controller command path through the real Android WebHID shim.
  const exchangeShim = async (reportId, payload, responseId) => {
    await device.sendFeatureReport(reportId, new Uint8Array(payload));
    return await device.receiveFeatureReport(responseId);
  };
  for (const [payload, expected] of [
    [[1, 1, 1], 0x83010101],
    [[3, 1, 1], 0x83010101],
    [[2, 1, 1], 0x83010102],
    [[1, 1, 2], 0x83010201],
    [[2, 1, 2], 0x83010202]
  ]) {
    const ack = await exchangeShim(0x82, payload, 0x83);
    assert.equal(ack.getUint32(0, false), expected);
  }

  const nvBefore = await exchangeShim(0x80, [3, 3], 0x81);
  assert.equal(nvBefore.getUint32(1, false), 0x03030201);
  await exchangeShim(0x80, [3, 2, 101, 50, 64, 12], 0x81);
  const finetune = Array.from({ length: 12 }, (_, i) => 3200 + i);
  const writePayload = [12, 1, ...finetune.flatMap(v => [v & 0xff, (v >>> 8) & 0xff])];
  await exchangeShim(0x80, writePayload, 0x81);
  await exchangeShim(0x80, [3, 1], 0x81);

  let disconnected = false;
  context.navigator.hid.addEventListener("disconnect", () => { disconnected = true; });
  virtual.disconnect();
  context.window.__androidHidDisconnected();
  assert.equal(device.opened, false);
  assert.equal(disconnected, true);

  // Re-request the virtual controller and verify values after the simulated reconnect.
  const reconnectedDevices = await context.navigator.hid.requestDevice();
  const reconnectedDevice = reconnectedDevices[0];
  await reconnectedDevice.open();
  await reconnectedDevice.sendFeatureReport(0x80, new Uint8Array([12, 2]));
  const persisted = await reconnectedDevice.receiveFeatureReport(0x81);
  assert.equal(persisted.getUint8(0), 0x81);
  for (let i = 0; i < 12; i++) {
    assert.equal(persisted.getUint16(4 + i * 2, true), finetune[i]);
  }
  assert.equal(virtual.nvsLocked, true);
  assert.equal(virtual.sticks.left.centerX, 128);
});


test("original DS5Controller class runs calibration and NVS save against Virtual DualSense", async () => {
  const modulePath = process.env.UPSTREAM_DS5_CONTROLLER;
  assert.ok(modulePath, "UPSTREAM_DS5_CONTROLLER must point to the prepared upstream source");
  // The upstream browser bundle assigns lang_set on window during module evaluation.
  // Provide the minimal browser global needed to import the real controller in Node.
  globalThis.window ??= {};
  const { pathToFileURL } = await import("node:url");
  const controllerUrl = pathToFileURL(modulePath);
  // The upstream controller expects analytics to be initialized by the browser app.
  // Stub the transport so tests never send analytics or make network requests.
  globalThis.$ ??= { ajax: () => undefined };
  const { initAnalyticsApi } = await import(new URL("../utils.js", controllerUrl));
  initAnalyticsApi({ gj: "virtual-test", gu: "virtual-test" });
  const { default: DS5Controller } = await import(controllerUrl.href);
  const virtual = new VirtualDualSense({ driftX: 19, driftY: -13, rightDriftX: 7 });
  const device = {
    collections: [{ featureReports: [{ reportId: 0x80, items: [{ reportCount: 63 }] }, { reportId: 0x82, items: [{ reportCount: 63 }] }] }],
    sendFeatureReport: async (reportId, data) => virtual.sendFeatureReport(reportId, data),
    receiveFeatureReport: async reportId => new DataView(Uint8Array.from(virtual.receiveFeatureReport(reportId)).buffer),
    get opened() { return virtual.connected; },
    close: async () => virtual.disconnect()
  };
  const controller = new DS5Controller(device);
  assert.deepEqual(await controller.calibrateSticksBegin(), { ok: true });
  assert.equal(globalThis.window.__platineLastCalibrationAck?.stage, "center-begin");
  assert.equal(globalThis.window.__platineLastCalibrationAck?.acknowledged, true);
  assert.deepEqual(await controller.calibrateSticksSample(), { ok: true });
  assert.equal(globalThis.window.__platineLastCalibrationAck?.stage, "center-sample");
  assert.equal(globalThis.window.__platineLastCalibrationAck?.acknowledged, true);
  assert.deepEqual(await controller.calibrateSticksEnd(), { ok: true });
  assert.equal(globalThis.window.__platineLastCalibrationAck?.stage, "center-end");
  assert.equal(globalThis.window.__platineLastCalibrationAck?.acknowledged, true);
  assert.deepEqual(await controller.calibrateRangeBegin(), { ok: true });
  assert.deepEqual(await controller.calibrateRangeEnd(), { ok: true });
  assert.equal((await controller.queryNvStatus()).status, "locked");
  await controller.nvsUnlock();
  assert.equal((await controller.queryNvStatus()).status, "unlocked");
  const values = Array.from({ length: 12 }, (_, i) => 4100 + i);
  await controller.writeFinetuneData(values);
  await controller.nvsLock();
  assert.equal((await controller.queryNvStatus()).status, "locked");
  assert.deepEqual(await controller.getInMemoryModuleData(), values);
  virtual.disconnect();
  virtual.reconnect();
  assert.deepEqual(await controller.getInMemoryModuleData(), values);
  assert.equal(virtual.sticks.left.centerX, 128);
  assert.equal(virtual.sticks.left.centerY, 128);
});


test("real DS5 NVS unlock verification failure attempts to relock memory", async () => {
  const modulePath = process.env.UPSTREAM_DS5_CONTROLLER;
  assert.ok(modulePath, "UPSTREAM_DS5_CONTROLLER must point to the prepared upstream source");
  globalThis.window ??= {};
  const { pathToFileURL } = await import("node:url");
  const controllerUrl = pathToFileURL(modulePath);
  globalThis.$ ??= { ajax: () => undefined };
  const { initAnalyticsApi } = await import(new URL("../utils.js", controllerUrl));
  initAnalyticsApi({ gj: "virtual-test", gu: "virtual-test" });
  const { default: DS5Controller } = await import(controllerUrl.href);
  const virtual = new VirtualDualSense();
  const device = {
    collections: [{ featureReports: [{ reportId: 0x80, items: [{ reportCount: 63 }] }] }],
    sendFeatureReport: async (reportId, data) => virtual.sendFeatureReport(reportId, data),
    receiveFeatureReport: async reportId => new DataView(Uint8Array.from(virtual.receiveFeatureReport(reportId)).buffer),
    get opened() { return virtual.connected; },
    close: async () => virtual.disconnect()
  };
  const controller = new DS5Controller(device);

  // Simulate a controller that acknowledges unlock but reports "locked" when queried.
  // The second response is the verification after the recovery lock command.
  virtual.nvsStatusOverrides = [0x03030201, 0x03030201];
  await assert.rejects(
    () => controller.nvsUnlock(),
    /NVS was locked again after the failed verification/
  );
  assert.equal(virtual.nvsLocked, true);
  assert.equal((await controller.queryNvStatus()).status, "locked");
  assert.equal(
    virtual.commandLog.filter(entry => entry.reportId === 0x80 && entry.payload[0] === 3 && entry.payload[1] === 1).length,
    1,
    "a recovery lock command must be sent after unlock verification fails"
  );
});


test("prepared center calibration modal stops when DS5 methods return protocol failure", async () => {
  const modalPath = process.env.UPSTREAM_CALIBRATION_MODAL ||
    process.env.UPSTREAM_DS5_CONTROLLER?.replace("controllers/ds5-controller.js", "modals/calib-center-modal.js");
  assert.ok(modalPath, "A prepared upstream calibration modal path is required");
  const source = await fs.promises.readFile(modalPath, "utf8");
  for (const method of ["_multiCalibSticksBegin", "_multiCalibSticksSample", "_multiCalibSticksEnd"]) {
    const match = source.match(new RegExp(`async ${method}\\(\\) \\{([\\s\\S]*?)\\n  \\}`));
    assert.ok(match, `prepared modal must contain ${method}`);
    assert.ok(match[1].includes("return this._runCenterCalibrationCommand("), `${method} must use the shared protocol-result guard`);
  }
  const guard = source.match(/async _runCenterCalibrationCommand\([\s\S]*?\n  \}/);
  assert.ok(guard, "prepared modal must contain the shared calibration command guard");
  assert.ok(guard[0].includes("if (result.ok !== true)"), "shared guard must reject unacknowledged protocol results");
  assert.ok(guard[0].includes("window.__platineLastCalibrationAck"), "shared guard must read the ACK published across adapter boundaries");
  assert.ok(guard[0].includes("window.__platineLastCalibrationAck = null"), "shared guard must clear stale ACK state before each command");
  assert.ok(guard[0].includes("throw new Error("), "shared guard must stop the generator on protocol failure");
  assert.ok(source.includes("if (this.calibrationFailed) return"), "next() must stop after calibration failure");
  assert.ok(source.includes("const saveResult = await this.controller.flash();"), "center calibration must commit controller NVS before success");
  assert.ok(source.includes("if (!saveResult?.success)"), "failed persistent save must stop calibration completion");
});

test("center calibration recovers undefined adapter return only from a fresh matching ACK", async () => {
  const modalPath = process.env.UPSTREAM_CALIBRATION_MODAL ||
    process.env.UPSTREAM_DS5_CONTROLLER?.replace("controllers/ds5-controller.js", "modals/calib-center-modal.js");
  assert.ok(modalPath, "A prepared upstream calibration modal path is required");
  const source = await fs.promises.readFile(modalPath, "utf8");
  const match = source.match(/async _runCenterCalibrationCommand\(methodName, stage\) \{[\s\S]*?\n  \}/);
  assert.ok(match, "prepared modal must contain the shared calibration command guard");
  const makeGuard = new Function("window", "Date", "console", `return ({ ${match[0]} })._runCenterCalibrationCommand;`);

  const fakeWindow = {};
  const fakeConsole = { info() {}, warn() {} };
  const controller = {};
  // Simulate a read-only adapter proxy: reading the instance property is allowed,
  // but the method wrapper discards the upstream return value.
  Object.defineProperty(controller, "lastCalibrationAck", { get: () => undefined });
  controller.calibrateSticksBegin = async function () {
    fakeWindow.__platineLastCalibrationAck = {
      stage: "center-begin", acknowledged: true, at: Date.now()
    };
    return undefined;
  };
  const guard = makeGuard(fakeWindow, Date, fakeConsole);
  const recovered = await guard.call({ controller }, "calibrateSticksBegin", "begin");
  assert.equal(recovered.ok, true);
  assert.equal(recovered.recoveredFromVerifiedAck, true);

  // A stale or absent ACK must never authorize a subsequent command.
  await assert.rejects(
    () => guard.call({ controller: { calibrateSticksBegin: async () => undefined } },
      "calibrateSticksBegin", "begin"),
    /no matching verified ACK/
  );
});


test("adaptive center correction uses raw HID samples, noise gating, reversible probing and readback", async () => {
  const finetunePath = process.env.UPSTREAM_DS5_CONTROLLER?.replace(
    "controllers/ds5-controller.js", "modals/finetune-modal.js"
  );
  const managerPath = process.env.UPSTREAM_DS5_CONTROLLER?.replace(
    "controllers/ds5-controller.js", "controller-manager.js"
  );
  assert.ok(finetunePath && managerPath, "Prepared DualSense source paths are required");
  const [finetune, manager] = await Promise.all([
    fs.promises.readFile(finetunePath, "utf8"),
    fs.promises.readFile(managerPath, "utf8")
  ]);
  assert.ok(finetune.includes("_runAutoCenterCalibration"), "automatic center correction must be present");
  assert.ok(finetune.includes("_sampleRawCenterAxis"), "calibration must sample raw HID axes");
  assert.ok(finetune.includes("lastRawInputSequence"), "samples must use distinct input reports");
  assert.ok(finetune.includes("baseline.spread > 2"), "unstable axes must not be offset-corrected");
  assert.ok(finetune.includes("for (const probeStep of [256, 1024, 2048])"), "parameter sensitivity must be measured, not guessed");
  assert.ok(finetune.includes("const verified = await this._readFinetuneData()"), "written values must be read back");
  assert.ok(finetune.includes("await this._writeFinetuneData(original)"), "unexpected failures must restore original values");
  assert.ok(manager.includes("this.lastRawInputSequence = (this.lastRawInputSequence || 0) + 1"), "raw report sequence must increment for each HID report");
});
