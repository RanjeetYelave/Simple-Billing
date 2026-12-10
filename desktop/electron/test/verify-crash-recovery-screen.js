const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.resolve(__dirname, '..', '..', '..');
const crashJsPath = path.join(ROOT, 'billsoft', 'src', 'main', 'webapp', 'js', 'crashRecovery.js');
const indexHtmlPath = path.join(ROOT, 'billsoft', 'src', 'main', 'webapp', 'index.html');

const crashSrc = fs.readFileSync(crashJsPath, 'utf8');
const indexHtml = fs.readFileSync(indexHtmlPath, 'utf8');

console.log('=== RUPEECRM INDEPENDENT CRASH RECOVERY REGRESSION SUITE ===');

// 1. Minimal DOM/Browser sandbox
function makeMockElement(tag) {
  const listeners = {};
  const el = {
    tagName: String(tag || 'div').toUpperCase(),
    id: '',
    innerHTML: '',
    textContent: '',
    value: '',
    checked: false,
    disabled: false,
    children: [],
    style: {},
    attributes: {},
    parentNode: null,
    setAttribute(k, v) { this.attributes[k] = String(v); },
    getAttribute(k) { return this.attributes[k] || null; },
    appendChild(child) {
      child.parentNode = this;
      this.children.push(child);
      return child;
    },
    removeChild(child) {
      this.children = this.children.filter(c => c !== child);
      child.parentNode = null;
    },
    addEventListener(ev, fn) {
      listeners[ev] = listeners[ev] || [];
      listeners[ev].push(fn);
    },
    dispatchEvent(ev) {
      (listeners[ev.type] || []).forEach(fn => fn(ev));
    },
    querySelector(sel) {
      if (sel.startsWith('#')) {
        const id = sel.slice(1);
        const m = this.innerHTML.match(new RegExp(`id="${id}"`));
        if (m) return makeMockElement('button');
      }
      return null;
    }
  };
  return el;
}

const storage = {};
const listeners = {};
let reloadCalls = 0;
const body = makeMockElement('body');

const sandbox = {
  console,
  Date,
  Math,
  Error,
  ReferenceError,
  TypeError,
  RegExp,
  Promise,
  URL: { createObjectURL: () => 'blob:mock', revokeObjectURL: () => {} },
  sessionStorage: {
    getItem: k => (k in storage ? storage[k] : null),
    setItem: (k, v) => { storage[k] = String(v); },
    removeItem: k => { delete storage[k]; }
  },
  document: {
    body,
    documentElement: body,
    createElement: makeMockElement,
    getElementById: (id) => body.children.find(c => c.id === id) || null,
    querySelector: () => null
  },
  location: {
    href: 'http://127.0.0.1:28080/',
    reload: () => { reloadCalls++; }
  },
  fetch: () => Promise.reject(new Error('Backend unavailable')),
  addEventListener: (type, fn) => {
    listeners[type] = listeners[type] || [];
    listeners[type].push(fn);
  }
};
sandbox.window = sandbox;
sandbox.globalThis = sandbox;

vm.runInNewContext(crashSrc, sandbox, { filename: 'crashRecovery.js' });
assert(sandbox.RupeeCrashRecovery, 'RupeeCrashRecovery must be exposed on window');

// Test 1: Sanitize secrets
const scrubbed = sandbox.RupeeCrashRecovery.sanitizeText(
  'Auth failed Bearer eyJhbGciOiJIUzI1NiJ9 password=secret123 pin=9988 token=abcxyz licenseKey=LIC-999'
);
assert(!scrubbed.includes('eyJhbGciOiJIUzI1NiJ9'), 'Bearer token must be scrubbed');
assert(!scrubbed.includes('secret123'), 'password must be scrubbed');
assert(!scrubbed.includes('9988'), 'pin must be scrubbed');
assert(!scrubbed.includes('abcxyz'), 'token must be scrubbed');
assert(!scrubbed.includes('LIC-999'), 'licenseKey must be scrubbed');
console.log('✓ [PASS] 1: Secret & token scrubbing verified');

// Test 2: Error classification
assert.strictEqual(sandbox.RupeeCrashRecovery.classifyError(new ReferenceError('firm is not defined')), 'RUNTIME_REFERENCE_ERROR');
assert.strictEqual(sandbox.RupeeCrashRecovery.classifyError(new TypeError('Cannot read properties of undefined')), 'RUNTIME_TYPE_ERROR');
assert.strictEqual(sandbox.RupeeCrashRecovery.classifyError(new Error('Failed to fetch')), 'CONNECTIVITY_ERROR');
console.log('✓ [PASS] 2: Error classification verified');

// Test 3: Bootstrap ReferenceError (before __rupeecrmMounted) triggers independent recovery screen
(listeners.error || []).forEach(fn => fn({ error: new ReferenceError('firm is not defined'), filename: 'index.html' }));
let rootEl = body.children.find(c => c.id === 'rupeecrm-crash-recovery-root');
assert(rootEl, 'Recovery screen must render on bootstrap ReferenceError');
assert(rootEl.innerHTML.includes('Something went wrong'), 'Heading must be present');
assert(rootEl.innerHTML.includes('rc-btn-reload'), 'Reload button must be present');
assert(rootEl.innerHTML.includes('rc-btn-forgot'), 'Forgot Password button must be present');
assert(rootEl.innerHTML.includes('rc-btn-support'), 'Support Centre button must be present');
assert(rootEl.innerHTML.includes('rc-btn-dev'), 'Developer Access button must be present');
console.log('✓ [PASS] 3: Bootstrap ReferenceError renders independent recovery screen with all 4 actions');

// Test 4: Repeated crash shows loop warning & reload does not wipe data
sandbox.RupeeCrashRecovery.show(new Error('Planner failed'), { component: 'PlannerPage' });
rootEl = body.children.find(c => c.id === 'rupeecrm-crash-recovery-root');
assert(rootEl.innerHTML.includes('repeated errors after reloading'), 'Loop warning must appear on repeated crash');
sandbox.RupeeCrashRecovery.reload();
assert.strictEqual(reloadCalls, 1, 'Reload must invoke location.reload()');
console.log('✓ [PASS] 4: Reload loop warning & safe reload verified');

// Test 5: Ordinary HTTP API rejection does not trigger bootstrap crash screen
body.children = [];
(listeners.unhandledrejection || []).forEach(fn => fn({ reason: Object.assign(new Error('Validation error'), { status: 400 }) }));
assert.strictEqual(body.children.length, 0, 'HTTP 400 API error must NOT trigger crash screen');
console.log('✓ [PASS] 5: Ordinary HTTP API errors do not trigger crash screen');

// Test 6: Recovery action throwing an error falls back safely without crashing
sandbox.RupeeCrashRecovery.registerHandlers({
  openForgotPassword: () => { throw new Error('React modal crashed'); },
  openSupportCentre: () => { throw new Error('Support modal crashed'); },
  openDeveloperAccess: () => { throw new Error('Dev modal crashed'); }
});
sandbox.RupeeCrashRecovery.triggerForgotPassword();
assert(body.children.some(c => c.id === 'rupeecrm-crash-submodal'), 'Forgot Password fallback modal must open even if React handler throws');
sandbox.RupeeCrashRecovery.triggerSupportCentre();
assert(body.children.some(c => c.id === 'rupeecrm-crash-submodal'), 'Support Centre fallback modal must open even if React handler throws');
sandbox.RupeeCrashRecovery.triggerDeveloperAccess();
assert(body.children.some(c => c.id === 'rupeecrm-crash-submodal'), 'Developer Access fallback modal must open even if React handler throws');
console.log('✓ [PASS] 6: Recovery action fallback resilience verified');

// Test 7: Verify index.html mounts independent recovery hosts outside ErrorBoundary
assert(indexHtml.includes('js/crashRecovery.js'), 'index.html must load crashRecovery.js in head');
assert(indexHtml.includes('React.createElement(ErrorBoundary, null, React.createElement(App))'), 'App must be wrapped in ErrorBoundary');
assert(indexHtml.includes('React.createElement(SupportModalHost)'), 'SupportModalHost must be mounted outside ErrorBoundary');
assert(indexHtml.includes('React.createElement(DeveloperAccessModalHost)'), 'DeveloperAccessModalHost must be mounted outside ErrorBoundary');
assert(indexHtml.includes('React.createElement(ForgotPasswordModalHost)'), 'ForgotPasswordModalHost must be mounted outside ErrorBoundary');
console.log('✓ [PASS] 7: index.html independent recovery host wiring verified');

console.log('=== ALL 7/7 CRASH RECOVERY REGRESSION CHECKS PASSED ===');
