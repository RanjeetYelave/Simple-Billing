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
console.log('RUPEECRM HELP & ABOUT, BRANDING, AND SUPPORT CENTRE VERIFICATION');
console.log('═══════════════════════════════════════════════════════════════════');

// 1. Load SupportCentre.js in sandbox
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
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.whatsappUrl, 'https://wa.me/918806390220');
assert.strictEqual(sandbox.RUPEECRM_OFFICIAL_CONTACT.credits, 'Team RupeeCRM in collaboration with Spar Software Solutions & Samrat M/H');
assert.deepStrictEqual(Array.from(sandbox.RUPEECRM_SUPPORT_CATEGORIES), EXPECTED_CATEGORIES);
assert(!supportJs.includes('Name (Optional)'), 'Must not have Name input');
assert(!supportJs.includes('Customer Number (Optional)'), 'Must not have Customer Number input');
assert(!supportJs.includes('Registered Email (Optional)'), 'Must not have Registered Email input');
assert(!supportJs.includes('Licence ID (Optional)'), 'Must not have Licence ID input');
assert(!supportJs.includes('Auto-included diagnostics'), 'Must not have visible diagnostics panel');
assert(supportJs.includes("We're here to help you."), 'Missing initial Support subtitle');
assert(supportJs.includes('Email Support') && supportJs.includes('WhatsApp Support'), 'Missing two-button start');
console.log('  ✓ [PASS] 1: Redesigned SupportCentre.js uses two-button start without manual identity inputs');

// 2. Verify buildRupeeSupportMessage includes customer, licence, all firms, MID, OS/arch and omits null/undefined
const msg = sandbox.buildRupeeSupportMessage({
  category: 'Licence renewal',
  description: 'Need annual renewal',
  channel: 'email',
  context: {
    customerName: 'Spar Traders',
    customerNumber: null,
    registeredEmail: undefined,
    licenseId: 'LIC-1234',
    licenseStatus: 'ACTIVE',
    licensePlan: 'GOLD',
    licenseExpiresAt: '2027-01-01T00:00:00Z',
    firms: [
      { id: 1, firmName: 'Firm Alpha', gstin: '27AAAAA0000A1Z5', phone: '9876543210' },
      { id: 2, firmName: 'Firm Beta', email: 'beta@example.com' }
    ],
    machineId: 'MID-ABCD',
    version: 'v1.0.424',
    buildId: 'abc123',
    os: 'Mac OS X',
    osArch: 'aarch64'
  }
});
assert(msg.includes('Issue Category: Licence renewal'));
assert(msg.includes('Customer Name: Spar Traders'));
assert(msg.includes('Licence ID: LIC-1234'));
assert(msg.includes('Valid Until: 2027-01-01T00:00:00Z'));
assert(msg.includes('Firm 1: Firm Alpha'));
assert(msg.includes('Firm 2: Firm Beta'));
assert(msg.includes('MID: MID-ABCD'));
assert(msg.includes('Architecture: aarch64'));
assert(!msg.includes('null'));
assert(!msg.includes('undefined'));
console.log('  ✓ [PASS] 2: buildRupeeSupportMessage includes all firms, licence expiry, MID, arch and omits nulls');

// 3. Verify Settings restructure, Help & About, Updates & License, and partner logos in index.html
const indexHtml = fs.readFileSync(path.join(webappDir, 'index.html'), 'utf8');
const idxHelp = indexHtml.indexOf("id: 'help-about', label: 'Help & About'");
const idxFirm = indexHtml.indexOf("id: 'firm', label: 'Business & Firm'");
const idxUpdates = indexHtml.indexOf("id: 'updates-license', label: 'Updates & License'");
assert(idxHelp > 0 && idxFirm > idxHelp && idxUpdates > idxFirm, 'Settings tab order must be Help & About first and Updates & License last');

const updatesBlockStart = indexHtml.indexOf('function SettingsSoftwareAndLicensing');
const updatesBlockEnd = indexHtml.indexOf('function SettingsHub');
const updatesBlock = indexHtml.slice(updatesBlockStart, updatesBlockEnd);
assert(updatesBlock.includes("id: 'updates', label: 'Updates'"), 'Updates subtab missing');
assert(updatesBlock.includes("id: 'licensing', label: 'License'"), 'License subtab missing');
assert(!updatesBlock.includes("id: 'about'"), 'Updates & License must not contain About subtab');

assert(indexHtml.includes('Built through collaboration.'), 'Missing partnership heading');
assert(indexHtml.includes('Spar Software Solutions') && indexHtml.includes('Development Partner'), 'Missing Spar role');
assert(indexHtml.includes('Samrat M/H') && indexHtml.includes('Distribution Partner'), 'Missing Samrat M/H role');
assert(indexHtml.includes('Product & Platform'), 'Missing RupeeCRM role');
assert(indexHtml.includes('Team RupeeCRM in collaboration with Spar Software Solutions & Samrat M/H'), 'Missing collaborative credit');
assert(indexHtml.includes('Created 2026'), 'Missing Created 2026');
assert(indexHtml.includes('© 2026 RupeeCRM. All Rights Reserved.'), 'Missing RupeeCRM copyright');
assert(indexHtml.includes('assets/branding/spar-icon.svg') && indexHtml.includes('assets/branding/samrat-icon.svg'), 'Missing partner logo assets');
console.log('  ✓ [PASS] 3: Settings restructure, Help & About, Updates & License, and partnership branding verified');

// 4. Verify shared partner logo files exist in both repos
for (const fname of ['spar-icon.svg', 'samrat-icon.svg', 'spar-icon.png', 'samrat-icon.png']) {
  const appAsset = path.join(webappDir, 'assets/branding', fname);
  const webAsset = path.join(websiteDir, 'assets/images/partners', fname);
  assert(fs.existsSync(appAsset), `Missing app asset ${fname}`);
  assert(fs.existsSync(webAsset), `Missing website asset ${fname}`);
  assert(Buffer.compare(fs.readFileSync(appAsset), fs.readFileSync(webAsset)) === 0, `Asset mismatch: ${fname}`);
}
console.log('  ✓ [PASS] 4: Partner logo SVGs and PNGs match identically across desktop and website');

// 5. Verify rupeecrm-downloads website
const siteHtml = fs.readFileSync(path.join(websiteDir, 'index.html'), 'utf8');
assert(siteHtml.includes('Built through collaboration.'), 'Website missing partnership heading');
assert(siteHtml.includes('Spar Software Solutions') && siteHtml.includes('Development Partner'), 'Website missing Spar');
assert(siteHtml.includes('Samrat M/H') && siteHtml.includes('Distribution Partner'), 'Website missing Samrat M/H');
assert(siteHtml.includes('Team RupeeCRM in collaboration with Spar Software Solutions &amp; Samrat M/H'), 'Website missing collaborative credit');
assert(siteHtml.includes("We're here to help you."), 'Website missing Support subtitle');
assert(siteHtml.includes('Email Support') && siteHtml.includes('WhatsApp Support'), 'Website missing Support buttons');
assert(!siteHtml.includes('id="support-name"') && !siteHtml.includes('id="support-license-id"'), 'Website must not have manual Name/Licence inputs');
for (const cat of EXPECTED_CATEGORIES) {
  assert(siteHtml.includes(cat), `Website Support Centre missing category: ${cat}`);
}
console.log('  ✓ [PASS] 5: rupeecrm-downloads website verified');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('ALL HELP & ABOUT, BRANDING & SUPPORT CENTRE CHECKS PASSED!');
console.log('═══════════════════════════════════════════════════════════════════');
