import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const activity = readFileSync(
  new URL('../app/src/main/java/com/platinelab/controller/MainActivity.kt', import.meta.url),
  'utf8'
);
const manifest = readFileSync(
  new URL('../app/src/main/AndroidManifest.xml', import.meta.url),
  'utf8'
);

test('WebView bridge is restricted to the bundled HTTPS asset origin', () => {
  assert.match(activity, /fun isTrustedAssetUrl\(url: android\.net\.Uri\)/);
  assert.match(activity, /url\.scheme == "https"/);
  assert.match(activity, /url\.host == "appassets\.androidplatform\.net"/);
  assert.match(activity, /url\.path\?\.startsWith\("\/assets\/"\)/);
  assert.match(activity, /override fun shouldOverrideUrlLoading[\s\S]*?return !allowed/);
  assert.match(activity, /if \(!isTrustedAssetUrl\(url\)\)[\s\S]*?return blockedWebResponse\(\)/);
});

test('WebView cannot access file/content URLs and app does not request internet', () => {
  assert.match(activity, /settings\.allowFileAccess = false/);
  assert.match(activity, /settings\.allowContentAccess = false/);
  assert.match(activity, /settings\.allowFileAccessFromFileURLs = false/);
  assert.match(activity, /settings\.allowUniversalAccessFromFileURLs = false/);
  assert.match(activity, /settings\.databaseEnabled = false/);
  assert.match(activity, /settings\.setSupportMultipleWindows\(false\)/);
  assert.match(activity, /settings\.safeBrowsingEnabled = true/);
  assert.doesNotMatch(manifest, /android\.permission\.INTERNET/);
});
