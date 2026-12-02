/**
 * RupeeCRM — Electron Renderer Failure Detection & Recovery Watchdog Tests
 */

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { createRendererWatchdog, buildRecoveryHtml, sanitizeDiagnosticText } = require('../src/rendererWatchdog');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('RUPEECRM ELECTRON RENDERER FAILURE DETECTION & RECOVERY TEST SUITE');
console.log('═══════════════════════════════════════════════════════════════════\n');

async function run() {
  // 1. Healthy mount cancels watchdog and never triggers false recovery
  {
    let failed = false;
    const wd = createRendererWatchdog({ timeoutMs: 200, onFailure: () => { failed = true; } });
    wd.onDidFinishLoad('http://localhost:28080/?v=1.0.419', async () => true);
    await new Promise(r => setTimeout(r, 260));
    assert.strictEqual(wd.isMountConfirmed(), true, 'Mount must be confirmed');
    assert.strictEqual(failed, false, 'Healthy mount must not trigger false recovery');
    console.log('  ✓ [PASS] 1: Healthy mount cancels watchdog without false recovery');
  }

  // 2. Unmounted root (#root empty due to SyntaxError) triggers MOUNT_TIMEOUT with sanitized console error
  {
    let failureObj = null;
    const wd = createRendererWatchdog({ timeoutMs: 80, onFailure: (f) => { failureObj = f; } });
    wd.recordConsoleError(3, 'Uncaught SyntaxError: missing ) after argument list token=secret123', 'http://localhost:28080/', 46724);
    wd.onDidFinishLoad('http://localhost:28080/?v=1.0.419', async () => false);
    await new Promise(r => setTimeout(r, 150));
    assert(failureObj !== null, 'Unmounted root must trigger recovery');
    assert.strictEqual(failureObj.kind, 'MOUNT_TIMEOUT');
    assert(failureObj.errors.length === 1);
    assert(!failureObj.errors[0].includes('secret123'), 'Sensitive token must be redacted');
    assert(failureObj.errors[0].includes('***REDACTED***'), 'Redaction marker must be present');
    console.log('  ✓ [PASS] 2: Unmounted root triggers MOUNT_TIMEOUT and sanitizes console errors');
  }

  // 3. Renderer process crash triggers RENDERER_CRASH immediately without loop
  {
    let callCount = 0;
    let failureObj = null;
    const wd = createRendererWatchdog({ timeoutMs: 5000, onFailure: (f) => { callCount++; failureObj = f; } });
    wd.onDidFinishLoad('http://localhost:28080/', async () => false);
    wd.onRenderProcessGone('crashed', 139);
    wd.onRenderProcessGone('crashed', 139);
    assert.strictEqual(callCount, 1, 'Recovery must trigger at most once per cycle (no reload loop)');
    assert.strictEqual(failureObj.kind, 'RENDERER_CRASH');
    wd.reset();
    console.log('  ✓ [PASS] 3: Renderer crash triggers RENDERER_CRASH once without reload loops');
  }

  // 4. Data URLs (reconnecting/recovery) and recovery.html are ignored by watchdog
  {
    let failed = false;
    const wd = createRendererWatchdog({ timeoutMs: 50, onFailure: () => { failed = true; } });
    wd.onDidFinishLoad('data:text/html;charset=utf-8,hello', async () => false);
    wd.onDidFinishLoad('http://localhost:28080/recovery.html', async () => false);
    await new Promise(r => setTimeout(r, 90));
    assert.strictEqual(failed, false, 'Watchdog must ignore data: and recovery.html URLs');
    console.log('  ✓ [PASS] 4: Watchdog ignores data: URLs and recovery.html');
  }

  // 5. buildRecoveryHtml includes Retry button, Recovery Console link, and redacts secrets
  {
    const html = buildRecoveryHtml({
      appUrl: 'http://localhost:28080/',
      appVersion: '1.0.419',
      failure: {
        kind: 'MOUNT_TIMEOUT',
        summary: 'Mount failed password=mysecret',
        errors: ['Uncaught SyntaxError at line 46724']
      }
    });
    assert(html.includes('Retry / Reload RupeeCRM'), 'Reload button missing');
    assert(html.includes('/recovery.html'), 'Recovery Console link missing');
    assert(!html.includes('mysecret'), 'Secret must not appear in recovery HTML');
    console.log('  ✓ [PASS] 5: Recovery HTML renders actionable reload UI without leaking secrets');
  }

  // 6. main.js wires rendererWatchdog events cleanly
  {
    const mainJs = fs.readFileSync(path.resolve(__dirname, '../src/main.js'), 'utf8');
    assert(mainJs.includes("require('./rendererWatchdog')"), 'main.js must require rendererWatchdog');
    assert(mainJs.includes('did-finish-load'), 'main.js must listen to did-finish-load');
    assert(mainJs.includes('render-process-gone'), 'main.js must listen to render-process-gone');
    assert(mainJs.includes('console-message'), 'main.js must listen to console-message');
    console.log('  ✓ [PASS] 6: main.js integrates rendererWatchdog lifecycle hooks');
  }

  console.log('\n═══════════════════════════════════════════════════════════════════');
  console.log('ALL RENDERER RECOVERY TESTS PASSED: 6/6');
  console.log('═══════════════════════════════════════════════════════════════════\n');
}

run().catch((err) => {
  console.error('TEST FAILURE:', err);
  process.exit(1);
});
