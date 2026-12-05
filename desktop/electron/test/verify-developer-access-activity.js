const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

const {
  createActivityStore,
  verifyDeveloperPinOffline,
  sanitizeText,
  sanitizeValue
} = require('../src/activityStore');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('RUPEECRM DEVELOPER ACCESS ACTIVITY & UNIVERSAL ENTRY VERIFICATION');
console.log('═══════════════════════════════════════════════════════════════════');

// 1. Offline PIN verification without backend
assert.strictEqual(verifyDeveloperPinOffline('9999'), true, 'Valid Developer PIN must verify offline');
assert.strictEqual(verifyDeveloperPinOffline('000000'), false, 'Invalid Developer PIN must be rejected offline');
assert.strictEqual(verifyDeveloperPinOffline(''), false, 'Empty PIN must be rejected offline');
console.log('  ✓ [PASS] 1: Offline Developer PIN verification works without backend');

// 2. Redaction before persistence & export
const redacted = sanitizeValue({
  password: 'myPassword123',
  pin: '9988',
  licenseKey: 'QKNG-1234-ABCD',
  githubPat: 'ghp_1234567890abcdef',
  botToken: '12345678:AABBCCDDEEFFGGHH',
  productId: 101,
  qty: 3
});
assert.strictEqual(redacted.password, '***REDACTED***');
assert.strictEqual(redacted.pin, '***REDACTED***');
assert.strictEqual(redacted.licenseKey, '***REDACTED***');
assert.strictEqual(redacted.githubPat, '***REDACTED***');
assert.strictEqual(redacted.botToken, '***REDACTED***');
assert.strictEqual(redacted.productId, 101);
assert.strictEqual(redacted.qty, 3);
assert(sanitizeText('Bearer eyJhbGciOiJIUzI1NiJ9.abcdef12345.sig12345').includes('***REDACTED***'));
console.log('  ✓ [PASS] 2: Sensitive fields, tokens, and licence keys are redacted');

// 3. Offline Activity store, crash recovery, and truncated JSONL tolerance
const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'rcrm-activity-test-'));
try {
  const store = createActivityStore({ dataDir: tmpDir, appVersion: '1.0.432' });
  const evt1 = store.record({
    traceId: 'crash-trace-1',
    source: 'ELECTRON',
    category: 'LIFECYCLE',
    component: 'ElectronRenderer',
    operation: 'RendererProcessGone',
    status: 'FAILURE',
    errorMessage: 'Renderer crashed with exitCode=139',
    metadata: { password: 'should-be-redacted' }
  });
  assert(evt1 && evt1.eventId, 'Event must be recorded');

  // Simulate abrupt crash leaving a partially written JSON line
  const electronFile = path.join(tmpDir, 'diagnostics', 'activity', 'activity-electron.jsonl');
  fs.appendFileSync(electronFile, '{"eventId":"partial_corrupt_line', 'utf8');

  // Startup crash detection should survive partial line and record IncompleteSessionDetected
  store.detectAbruptTerminationOnStartup();

  const res = store.queryEvents({ filter: 'ERRORS', page: 0, size: 50 });
  assert(res.totalCount >= 2, 'Should list RendererProcessGone and IncompleteSessionDetected');
  assert.strictEqual(res.offlineMode, true);

  const trace = store.getTrace('crash-trace-1');
  assert(trace.events.length >= 2, 'Incomplete marker should correlate to crash-trace-1');
  assert.strictEqual(trace.incomplete, true);

  const exported = store.exportPackage({ scope: 'full' });
  assert.strictEqual(exported.format, 'rupeecrm-diagnostic-package-v1');
  assert.strictEqual(exported.offlineExport, true);
  assert(!JSON.stringify(exported).includes('should-be-redacted'), 'Export must never leak secrets');
  console.log('  ✓ [PASS] 3: Offline Activity storage, crash recovery, and export verified');
} finally {
  fs.rmSync(tmpDir, { recursive: true, force: true });
}

// 4. Universal Developer Access entry points across all blocking/recovery screens
const rootDir = path.resolve(__dirname, '..', '..', '..');
const indexHtml = fs.readFileSync(path.join(rootDir, 'billsoft/src/main/webapp/index.html'), 'utf8');
const recoveryHtml = fs.readFileSync(path.join(rootDir, 'billsoft/src/main/webapp/recovery.html'), 'utf8');
const splashHtml = fs.readFileSync(path.join(rootDir, 'desktop/electron/src/splash/splash.html'), 'utf8');
const watchdogJs = fs.readFileSync(path.join(rootDir, 'desktop/electron/src/rendererWatchdog.js'), 'utf8');
const mainJs = fs.readFileSync(path.join(rootDir, 'desktop/electron/src/main.js'), 'utf8');
const diagHtml = fs.readFileSync(path.join(rootDir, 'desktop/electron/src/diagnostics/diagnostics.html'), 'utf8');
const devJs = fs.readFileSync(path.join(rootDir, 'billsoft/src/main/webapp/js/components/DeveloperAccessActivity.js'), 'utf8');

assert(indexHtml.includes('DeveloperAccessActivity.js'), 'index.html must load DeveloperAccessActivity.js');
assert(indexHtml.includes('DeveloperAccessUniversalModal'), 'index.html must mount DeveloperAccessUniversalModal');
assert(indexHtml.includes('DeveloperAccessTriggerButton'), 'index.html must render DeveloperAccessTriggerButton on blocking screens');
assert(indexHtml.includes('dev-subtab-activity'), 'Settings Developer Access must expose Activity tab');
assert(recoveryHtml.includes('developer-access-btn'), 'recovery.html must include Developer Access button');
assert(splashHtml.includes('developer-access-btn'), 'splash.html must include Developer Access button on startup failure');
assert(watchdogJs.includes('developer-access-btn'), 'rendererWatchdog recovery HTML must include Developer Access button');
assert(mainJs.includes('developer-access-btn'), 'main.js did-fail-load HTML must include Developer Access button');
assert(diagHtml.includes('offlineActivityPanel'), 'diagnostics.html must include offline Activity panel');
assert(devJs.includes('does not unlock the business application'), 'Universal modal must preserve licence/PIN restriction notice');
assert(devJs.includes('Incorrect PIN. Please try again.'), 'Universal modal must show clear incorrect PIN error');
assert(devJs.includes('formatActivityTimestamp'), 'Activity UI must format 12-hour millisecond timestamps');
assert(devJs.includes('Activity Recording: Enabled'), 'Activity UI must show Recording Enabled/Disabled kill switch');
assert(devJs.includes('groupEventsForDisplay'), 'Activity UI must support grouped logical operations');

const apiJs = fs.readFileSync(path.join(rootDir, 'billsoft/src/main/webapp/js/api.js'), 'utf8');
assert(apiJs.includes("!url.includes('/api/system/developer-access')"), '401 on Developer PIN must not trigger billsoft:unauthorized lock redirect');
assert(apiJs.includes('withOperationGroup'), 'api.js must support explicit operation grouping');

const healthMatrixBlock = indexHtml.slice(indexHtml.indexOf('function SystemHealthMatrix'), indexHtml.indexOf('function Login('));
assert(!healthMatrixBlock.includes('setStep(2);'), 'SystemHealthMatrix must not use artificial 6-step setTimeout cascade');
assert(healthMatrixBlock.includes('prefers-reduced-motion: reduce'), 'SystemHealthMatrix must respect reduced-motion preference');
assert(healthMatrixBlock.includes('scaleX('), 'SystemHealthMatrix must use GPU-composited transform: scaleX');
assert(devJs.includes('zIndex: 200000'), 'Universal Developer Access modal must render above lock-screen overlay (zIndex >= 200000 > 99999)');
assert(devJs.includes('bottom: 12') && devJs.includes('right: 16'), 'DeveloperAccessTriggerButton corner mode must anchor subtly in bottom-right');
assert(indexHtml.includes('{ corner: true }'), 'Lock screens must use subtle corner Developer Access link');
console.log('  ✓ [PASS] 4: Universal Developer Access, PIN handling, 12h timestamps, grouping, and 6-check animation optimizations verified');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('ALL DEVELOPER ACCESS ACTIVITY CHECKS PASSED (4/4)');
console.log('═══════════════════════════════════════════════════════════════════');
