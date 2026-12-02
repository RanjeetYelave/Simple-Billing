'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const rootDir = path.resolve(__dirname, '../../..');
const webappDir = path.join(rootDir, 'billsoft/src/main/webapp');
const websiteDir = path.resolve(rootDir, '../rupeecrm-downloads');

const EXPECTED_CATEGORIES = [
  'Licence renewal',
  'EMI or payment',
  'Forgot password/PIN',
  'Licence expired, suspended or revoked',
  'Activation issue',
  'Installation or update issue',
  'Backup or data recovery',
  'Invoice, billing or inventory issue',
  'Other'
];

console.log('═══════════════════════════════════════════════════════════════════');
console.log('RUPEECRM SUPPORT CENTRE & OFFICIAL CONTACT VERIFICATION');
console.log('═══════════════════════════════════════════════════════════════════');

// 1. Load and execute SupportCentre.js in a minimal window sandbox
const supportJs = fs.readFileSync(path.join(webappDir, 'js/components/SupportCentre.js'), 'utf8');
const sandbox = {
  window: {},
  navigator: { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)' },
  CustomEvent: function (name, opts) { this.type = name; this.detail = opts && opts.detail; },
  console
};
sandbox.window = sandbox;
vm.runInNewContext(supportJs, sandbox);

assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.email, 'rupeecrm@gmail.com');
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.whatsappDisplay, '+91 88063 90220');
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.whatsappUrl, 'https://wa.me/918806390220');
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.website, 'https://ranjeetyelave.github.io/rupeecrm-downloads/');
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.credits, 'Team RupeeCRM in collaboration with Spar Software Solutions – 2026');
assert.deepStrictEqual(Array.from(sandbox.RUPEECRM_SUPPORT_CATEGORIES), EXPECTED_CATEGORIES);
assert.strictEqual(typeof sandbox.buildRupeeSupportMessage, 'function');
assert.strictEqual(typeof sandbox.SupportCentrePanel, 'function');
assert.strictEqual(typeof sandbox.SupportCentreModal, 'function');
assert.strictEqual(typeof sandbox.openRupeeSupportCentre, 'function');
console.log('  ✓ [PASS] 1: SupportCentre.js exports official contacts, 9 categories, and components');

// 2. Verify buildRupeeSupportMessage omits null/undefined cleanly and formats available metadata
const msg = sandbox.buildRupeeSupportMessage({
  category: 'Licence renewal',
  name: 'Spar Traders',
  registeredEmail: null,
  customerNumber: undefined,
  licenseId: 'LIC-1234',
  machineId: 'MID-ABCD',
  version: 'v1.0.423',
  buildId: 'abc123',
  os: 'Mac OS X',
  description: 'Need annual renewal'
});
assert(msg.includes('Issue Category: Licence renewal'));
assert(msg.includes('Name: Spar Traders'));
assert(msg.includes('Licence ID: LIC-1234'));
assert(msg.includes('MID: MID-ABCD'));
assert(msg.includes('RupeeCRM Version: v1.0.423 (abc123)'));
assert(msg.includes('Operating System: Mac OS X'));
assert(!msg.includes('null'));
assert(!msg.includes('undefined'));
assert(!msg.includes('Registered Email:'));
assert(!msg.includes('Customer Number:'));
console.log('  ✓ [PASS] 2: buildRupeeSupportMessage includes valid metadata and omits null/undefined');

// 3. Verify index.html, utils.js, recovery.html, rendererWatchdog.js
const indexHtml = fs.readFileSync(path.join(webappDir, 'index.html'), 'utf8');
const utilsJs = fs.readFileSync(path.join(webappDir, 'js/utils.js'), 'utf8');
const recoveryHtml = fs.readFileSync(path.join(webappDir, 'recovery.html'), 'utf8');
const watchdogJs = fs.readFileSync(path.join(rootDir, 'desktop/electron/src/rendererWatchdog.js'), 'utf8');

for (const [label, content] of [
  ['index.html', indexHtml],
  ['utils.js', utilsJs],
  ['recovery.html', recoveryHtml],
  ['rendererWatchdog.js', watchdogJs]
]) {
  assert(content.includes('rupeecrm@gmail.com'), `${label} missing rupeecrm@gmail.com`);
  assert(content.includes('918806390220') || content.includes('+91 88063 90220'), `${label} missing official WhatsApp`);
  assert(!content.includes('yelaveranjeet@gmail.com'), `${label} still contains old email`);
}
assert(indexHtml.includes('js/components/SupportCentre.js'), 'index.html must load SupportCentre.js');
assert(indexHtml.includes('UniversalSupportOverlay'), 'index.html must mount UniversalSupportOverlay');
assert(indexHtml.includes('rupee-universal-support-pill'), 'index.html must include floating support pill');
assert(indexHtml.includes('Team RupeeCRM in collaboration with Spar Software Solutions – 2026'), 'index.html missing official credits');
assert(utilsJs.includes('Team RupeeCRM in collaboration with Spar Software Solutions – 2026'), 'utils.js missing official credits');
console.log('  ✓ [PASS] 3: Desktop UI, recovery, and watchdog screens updated cleanly');

// 4. Verify rupeecrm-downloads website
if (fs.existsSync(websiteDir)) {
  const siteHtml = fs.readFileSync(path.join(websiteDir, 'index.html'), 'utf8');
  const siteJs = fs.readFileSync(path.join(websiteDir, 'assets/js/main.js'), 'utf8');
  assert(siteHtml.includes('rupeecrm@gmail.com'), 'Website index.html missing rupeecrm@gmail.com');
  assert(siteHtml.includes('918806390220'), 'Website index.html missing 918806390220');
  assert(siteHtml.includes('+91 88063 90220'), 'Website index.html missing +91 88063 90220');
  assert(siteHtml.includes('Team RupeeCRM in collaboration with Spar Software Solutions – 2026'), 'Website index.html missing official credits');
  assert(!siteHtml.includes('918830546789'), 'Website index.html still contains old WhatsApp');
  assert(!siteJs.includes('918830546789'), 'Website main.js still contains old WhatsApp');
  for (const cat of EXPECTED_CATEGORIES) {
    assert(siteHtml.includes(cat), `Website Support Centre missing category: ${cat}`);
  }
  console.log('  ✓ [PASS] 4: rupeecrm-downloads website updated with official contact, credits, and 9 categories');
}

console.log('═══════════════════════════════════════════════════════════════════');
console.log('ALL SUPPORT CENTRE VERIFICATION CHECKS PASSED!');
console.log('═══════════════════════════════════════════════════════════════════');
