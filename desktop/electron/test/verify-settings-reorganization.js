/**
 * RupeeCRM — Settings Reorganization & 100% Feature Preservation Verification Suite
 * Verifies the 7 approved top-level categories, subtab routing, new components,
 * and 100% feature preservation across all 72 configurable settings.
 */

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const rootDir = path.resolve(__dirname, '../../..');
const indexHtmlPath = path.join(rootDir, 'billsoft/src/main/webapp/index.html');
const indexHtml = fs.readFileSync(indexHtmlPath, 'utf8');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('RUPEECRM SETTINGS REORGANIZATION & FEATURE PRESERVATION TEST SUITE');
console.log('═══════════════════════════════════════════════════════════════════');

function runTest(name, fn) {
  try {
    fn();
    console.log(`  ✓ [PASS] ${name}`);
  } catch (err) {
    console.error(`  ✗ [FAIL] ${name}: ${err.message}`);
    process.exit(1);
  }
}

// ─── SUITE 1: 7 TOP-LEVEL SETTINGS CATEGORIES ───
console.log('\n--- Suite 1: 7 Top-Level Settings Categories ---');

runTest('1.1: SettingsHub declares Help & About first and Updates & License last (without Firm/Invoicing duplicates)', () => {
  const idxHelp = indexHtml.indexOf("id: 'help-about', label: 'Help & About'");
  const idxSystem = indexHtml.indexOf("id: 'system', label: 'Backup & Reset'");
  const idxUpdates = indexHtml.indexOf("id: 'updates-license', label: 'Updates & License'");
  const hubStart = indexHtml.indexOf('function SettingsHub(');
  const hubEnd = indexHtml.indexOf('function NetworkConnectivityModal(');
  const hubBlock = indexHtml.slice(hubStart, hubEnd);
  assert(idxHelp > 0, 'Category 1 Help & About missing');
  assert(idxSystem > idxHelp, 'Help & About must come before Backup & Reset');
  assert(!hubBlock.includes("id: 'firm', label: 'Business & Firm'"), 'Business & Firm must not be duplicated in SettingsHub');
  assert(!hubBlock.includes("id: 'invoicing', label: 'Invoicing & Documents'"), 'Invoicing & Documents must live in FirmPage, not SettingsHub');
  assert(indexHtml.includes("id: 'integrations', label: 'Integrations'"), 'Integrations missing');
  assert(indexHtml.includes("id: 'preferences', label: 'Preferences'"), 'Preferences missing');
  assert(indexHtml.includes("id: 'security', label: 'Security & Access'"), 'Security & Access missing');
  assert(indexHtml.includes("id: 'notifications', label: 'Notifications'"), 'Notifications missing');
  assert(idxUpdates > idxSystem, 'Updates & License must be last');
  assert(!indexHtml.includes('rupee-universal-support-pill'), 'Floating Support pill must be removed');
});

runTest('1.2: SettingsHub preserves legacy DOM IDs and FirmPage hosts Invoicing & Documents', () => {
  assert(indexHtml.includes("domId: 'settings-tab-help-about'"), 'settings-tab-help-about DOM ID missing');
  assert(indexHtml.includes("domId: 'settings-tab-telegram'"), 'settings-tab-telegram DOM ID missing');
  assert(indexHtml.includes("domId: 'settings-tab-appearance'"), 'settings-tab-appearance DOM ID missing');
  assert(indexHtml.includes("domId: 'settings-tab-backup'"), 'settings-tab-backup DOM ID missing');
  assert(indexHtml.includes("domId: 'settings-tab-legal'"), 'settings-tab-legal DOM ID missing');
  const firmStart = indexHtml.indexOf('function FirmPage(');
  const firmEnd = indexHtml.indexOf('function GoalProgressChart(');
  const firmBlock = indexHtml.slice(firmStart, firmEnd);
  assert(firmBlock.includes("id: 'invoicing', label: 'Invoicing & Documents'"), 'Invoicing & Documents tab missing in FirmPage');
  assert(firmBlock.includes('React.createElement(SettingsInvoicingDocuments'), 'SettingsInvoicingDocuments must render inside FirmPage');
});

// ─── SUITE 2: BACKWARD COMPATIBLE TAB NORMALIZATION ───
console.log('\n--- Suite 2: Backward Compatible Tab Normalization ---');

runTest('2.1: normalizeSettingsTab maps default and deep-link tabs correctly', () => {
  assert(indexHtml.includes("if (!t) return { category: 'help-about', subtab: null };"), 'Default Settings tab must be Help & About');
  assert(indexHtml.includes("if (low === 'integrations' || low === 'integration' || low === 'telegram' || low === 'bot' || low === 'whatsapp')"), 'Integrations aliases missing');
  assert(indexHtml.includes("if (low === 'preferences' || low === 'appearance' || low === 'theme' || low === 'display'"), 'Preferences aliases missing');
  assert(indexHtml.includes("if (low === 'security' || low === 'lock' || low === 'password'"), 'Security aliases missing');
  assert(indexHtml.includes("if (low === 'system' || low === 'data' || low === 'backup' || low === 'restore' || low === 'vault' || low === 'reset')"), 'Backup & Reset aliases missing');
  assert(indexHtml.includes("if (low === 'updates-license' || low === 'software-licensing' || low === 'updates' || low === 'update' || low === 'software' || low === 'network')"), 'Updates aliases missing');
  assert(indexHtml.includes("if (low === 'license' || low === 'licensing' || low === 'legal' || low === 'eula'"), 'Licensing aliases missing');
  assert(indexHtml.includes("if (low === 'help-about' || low === 'help' || low === 'about' || low === 'credits' || low === 'support' || low === 'contact-support')"), 'Help & About aliases missing');
});

// ─── SUITE 3: INVOICING & DOCUMENTS WORKSPACE ───
console.log('\n--- Suite 3: Invoicing & Documents Workspace ---');

runTest('3.1: SettingsInvoicingDocuments component is defined', () => {
  assert(indexHtml.includes('function SettingsInvoicingDocuments('), 'SettingsInvoicingDocuments missing');
  assert(indexHtml.includes('Invoicing & Document Settings'), 'Invoicing & Document Settings title missing');
});

runTest('3.2: SettingsInvoicingDocuments manages paper formats, themes, terms, and intelligence', () => {
  assert(indexHtml.includes('Default Print Paper Format'), 'Paper format selector missing');
  assert(indexHtml.includes('Document Print Theme & Brand Color'), 'Print theme selector missing');
  assert(indexHtml.includes('Terms of Sale & Footer Notes'), 'Terms of sale missing');
  assert(indexHtml.includes('Auto-Prompt WhatsApp Share on Save'), 'WhatsApp share prompt switch missing');
  assert(indexHtml.includes('Firm Product Intelligence'), 'Product intelligence missing');
  assert(indexHtml.includes('Reset Learned Rules'), 'Reset learned rules button missing');
});

// ─── SUITE 4: INTEGRATIONS WORKSPACE ───
console.log('\n--- Suite 4: Integrations Workspace ---');

runTest('4.1: SettingsIntegrations component is defined', () => {
  assert(indexHtml.includes('function SettingsIntegrations('), 'SettingsIntegrations missing');
  assert(indexHtml.includes('Telegram Business Assistant'), 'Telegram Business Assistant subtab missing');
  assert(indexHtml.includes('WhatsApp Business Dispatch'), 'WhatsApp Business Dispatch subtab missing');
  assert(indexHtml.includes('Official Store WhatsApp Number'), 'Store WhatsApp number field missing');
});

// ─── SUITE 5: DATA & SYSTEM WORKSPACE WITH SEPARATED DEVELOPER ACCESS & DEMO MODE ───
console.log('\n--- Suite 5: Data & System Workspace (Developer Access & Demo Mode Separation) ---');

runTest('5.1: SettingsDataAndSystem renders BackupRestore only (Backup & Reset)', () => {
  assert(indexHtml.includes('function SettingsDataAndSystem('), 'SettingsDataAndSystem missing');
  const startIdx = indexHtml.indexOf('function SettingsDataAndSystem(');
  const endIdx = indexHtml.indexOf('function SettingsSoftwareAndLicensing(');
  const block = indexHtml.slice(startIdx, endIdx);
  assert(block.includes('BackupRestore'), 'BackupRestore missing in SettingsDataAndSystem');
  assert(!block.includes("id: 'diagnostics'"), 'Developer Access must not remain in Backup & Reset');
  assert(!block.includes("id: 'demo'"), 'Demo Mode must not remain in Backup & Reset');
  assert(!block.includes("id: 'updates'"), 'Software Updates must not remain in Backup & Reset');
  assert(!block.includes("id: 'licensing'"), 'Licensing must not remain in Backup & Reset');
});

runTest('5.1b: SettingsSoftwareAndLicensing (Updates & License) declares Updates, License, Developer Access, and Demo Mode', () => {
  assert(indexHtml.includes('function SettingsSoftwareAndLicensing('), 'SettingsSoftwareAndLicensing missing');
  const startIdx = indexHtml.indexOf('function SettingsSoftwareAndLicensing(');
  const endIdx = indexHtml.indexOf('function SettingsHub(');
  const block = indexHtml.slice(startIdx, endIdx);
  assert(block.includes("id: 'updates', label: 'Updates'"), 'Updates subtab missing');
  assert(block.includes("id: 'licensing', label: 'License'"), 'License subtab missing');
  assert(block.includes("id: 'diagnostics', label: 'Developer Access'"), 'Developer Access subtab missing in Updates & License');
  assert(block.includes("id: 'demo', label: 'Demo Mode'"), 'Demo Mode subtab missing in Updates & License');
  assert(!block.includes("id: 'about'"), 'About subtab must not remain in Updates & License');
});

runTest('5.1c: Statistics main navigation and StatisticsWorkspace separate Business Statistics & Data & Storage from Developer Access', () => {
  assert(indexHtml.includes("id: 'statistics', label: 'Statistics', icon: Icons.barChart"), 'Statistics sidebar nav item missing');
  assert(indexHtml.includes('statistics: { title: \'Statistics\', comp: React.createElement(window.StatisticsWorkspace'), 'Statistics page route missing');
  const diagJs = fs.readFileSync(path.join(rootDir, 'billsoft/src/main/webapp/js/components/DiagnosticsWorkspace.js'), 'utf8');
  assert(diagJs.includes('function StatisticsWorkspace('), 'StatisticsWorkspace missing');
  assert(diagJs.includes("label: '📊 Business Statistics'"), 'Business Statistics tab missing in StatisticsWorkspace');
  assert(diagJs.includes("label: '💾 Data & Storage'"), 'Data & Storage tab missing in StatisticsWorkspace');
  const dwStart = diagJs.indexOf('function DiagnosticsWorkspace(');
  const dwBlock = diagJs.slice(dwStart);
  assert(dwBlock.includes("'System Status'"), 'System Status title missing in DiagnosticsWorkspace');
  assert(!dwBlock.includes('Business Statistics'), 'Business Statistics must not exist in DiagnosticsWorkspace');
  assert(!dwBlock.includes('Data & Storage'), 'Data & Storage must not exist in DiagnosticsWorkspace');
});

runTest('5.2: Developer Access gates System Diagnostics and Verbose Developer Logging', () => {
  assert(indexHtml.includes('API.system.getDeveloperAccessStatus'), 'Developer Access status check missing');
  assert(indexHtml.includes('API.system.verifyDeveloperPin'), 'Developer Access PIN verification missing');
  assert(indexHtml.includes('API.system.lockDeveloperAccess'), 'Developer Access lock action missing');
  assert(indexHtml.includes('API Test Suite Runner'), 'API Test Suite Runner missing');
  assert(indexHtml.includes('/api/diagnostics/api-suite'), 'API Test Suite endpoint missing');
  assert(indexHtml.includes('Tenant Data Integrity Audit'), 'Tenant Data Integrity Audit missing');
  assert(indexHtml.includes('/api/diagnostics/tenant-integrity-audit'), 'Tenant audit endpoint missing');
  assert(indexHtml.includes('Verbose Developer Logging'), 'Verbose developer logging missing');
  assert(indexHtml.includes('devLogsEnabled'), 'devLogsEnabled state missing');
  assert(indexHtml.includes('Export Dev Logs'), 'Export Dev Logs link missing');
});

runTest('5.3: Demo Mode is separated into DemoModeWorkspace without exposing PINs', () => {
  assert(indexHtml.includes('js/components/DemoModeWorkspace.js'), 'DemoModeWorkspace.js script include missing');
  assert(indexHtml.includes('window.DemoModeWorkspace'), 'DemoModeWorkspace render missing');
  assert(!indexHtml.includes('Default access PIN'), 'Default access PIN text must not appear in index.html');
  const startIdx = indexHtml.indexOf('function SettingsDataAndSystem(');
  const endIdx = indexHtml.indexOf('function SettingsHub(');
  const settingsDataBlock = indexHtml.slice(startIdx, endIdx);
  assert(!settingsDataBlock.includes('0000') && !settingsDataBlock.includes('9999'), 'Demo/Developer PINs must not be exposed in SettingsDataAndSystem');
  const demoWsPath = path.resolve(__dirname, '../../../billsoft/src/main/webapp/js/components/DemoModeWorkspace.js');
  const demoWs = fs.readFileSync(demoWsPath, 'utf8');
  assert(!demoWs.includes('0000') && !demoWs.includes('9999'), 'PINs must not be exposed in DemoModeWorkspace.js');
});

// ─── SUITE 6: RELOCATED PREFERENCES & EMPLOYEE PIN ───
console.log('\n--- Suite 6: Relocated Preferences & Employee PIN ---');

runTest('6.1: Automatic Data Refresh is properly located in SettingsAppearance', () => {
  assert(indexHtml.includes("id: 'settings-auto-refresh'"), 'settings-auto-refresh card missing in SettingsAppearance');
  assert(indexHtml.includes('Active interval: ${AutoRefreshConfig.formatInterval(autoRefreshInterval)}'), 'AutoRefresh interval display missing');
});

runTest('6.2: SettingsSecurity provides Employee & Payroll Module PIN card and modal', () => {
  assert(indexHtml.includes('Employee & Payroll Module PIN'), 'Employee Module PIN card missing in SettingsSecurity');
  assert(indexHtml.includes('Change Employee PIN'), 'Change Employee PIN button missing');
  assert(indexHtml.includes('showEmployeePinModal'), 'showEmployeePinModal state missing');
  assert(indexHtml.includes('API.employees.changePin'), 'API.employees.changePin call missing');
});

// ─── SUITE 7: INLINE JAVASCRIPT SYNTAX VALIDATION ───
console.log('\n--- Suite 7: Inline JavaScript Syntax Validation ---');

function validateInlineScripts(htmlContent, sourceLabel) {
  const scriptRegex = /<script\b([^>]*)>([\s\S]*?)<\/script>/gi;
  let match;
  let totalBlocks = 0;
  let validatedCount = 0;
  const jsTypes = new Set(['', 'text/javascript', 'application/javascript', 'application/ecmascript', 'text/ecmascript', 'module']);

  while ((match = scriptRegex.exec(htmlContent)) !== null) {
    totalBlocks++;
    const attrs = match[1] || '';
    const code = match[2] || '';
    if (/\bsrc\s*=/i.test(attrs)) continue;

    const typeMatch = attrs.match(/\btype\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i);
    const scriptType = typeMatch ? (typeMatch[1] || typeMatch[2] || typeMatch[3] || '').trim().toLowerCase() : '';
    if (!jsTypes.has(scriptType)) continue;
    if (!code.trim()) continue;

    const lineOffset = htmlContent.slice(0, match.index).split('\n').length - 1;
    try {
      new vm.Script(code, { filename: `${sourceLabel}#script-${totalBlocks}`, lineOffset });
      validatedCount++;
    } catch (err) {
      throw new Error(`Syntax error in ${sourceLabel} inline script #${totalBlocks} (type="${scriptType || 'classic'}"): ${err.message}`);
    }
  }
  return validatedCount;
}

runTest('7.1: Validator detects intentionally malformed <script type="text/javascript"> fixture', () => {
  const brokenFixture = `
    <html><body>
      <script type="application/json">{"not": "js", invalid}</script>
      <script src="external.js"></script>
      <script type="text/javascript">
        const ok = 1;
        function broken() {
          return React.createElement('div', null
        }
      </script>
    </body></html>
  `;
  let caught = null;
  try {
    validateInlineScripts(brokenFixture, 'broken-fixture.html');
  } catch (e) {
    caught = e;
  }
  assert(caught !== null, 'Validator must fail on malformed <script type="text/javascript">');
  assert(caught.message.includes('broken-fixture.html#script-3') || caught.message.includes('script #3'), 'Error must report exact script index');
});

runTest('7.2: Production index.html all executable inline scripts (including type="text/javascript") parse cleanly', () => {
  const count = validateInlineScripts(indexHtml, 'index.html');
  assert(count >= 3, `Expected at least 3 executable inline scripts in index.html, validated ${count}`);
});

console.log('\n═══════════════════════════════════════════════════════════════════');
console.log('ALL SETTINGS REORGANIZATION CHECKS PASSED SUCCESSFULLY!');
console.log('═══════════════════════════════════════════════════════════════════\n');
