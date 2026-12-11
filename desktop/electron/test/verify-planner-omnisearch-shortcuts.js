const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webappDir = path.resolve(__dirname, '../../../billsoft/src/main/webapp');
const pipelineSrc = fs.readFileSync(path.join(webappDir, 'js/omnibarPipeline.js'), 'utf8');
const utilsSrc = fs.readFileSync(path.join(webappDir, 'js/utils.js'), 'utf8');
const plannerSrc = fs.readFileSync(path.join(webappDir, 'js/components/PlannerWorkspace.js'), 'utf8');
const indexSrc = fs.readFileSync(path.join(webappDir, 'index.html'), 'utf8');

// 1. Verify syntax of all modified frontend scripts
new vm.Script(pipelineSrc, { filename: 'omnibarPipeline.js' });
new vm.Script(utilsSrc, { filename: 'utils.js' });
new vm.Script(plannerSrc, { filename: 'PlannerWorkspace.js' });
console.log('✓ JS syntax valid (omnibarPipeline.js, utils.js, PlannerWorkspace.js)');

// 2. Verify OmniSearch PlannerNlpHelper -> BillsoftSearchEngine.search integration
const sandbox = {
  location: { hash: '' },
  dispatchEvent: () => {},
  showToast: () => {},
  document: {
    documentElement: { getAttribute: () => 'light', setAttribute: () => {} }
  },
  localStorage: { getItem: () => null, setItem: () => {} },
  sessionStorage: { getItem: () => null, setItem: () => {} },
  CustomEvent: function (name, init) { return { type: name, detail: init && init.detail }; },
  API: { firmId: 1 },
  console
};
sandbox.window = sandbox;
sandbox.self = sandbox;
sandbox.global = sandbox;
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(pipelineSrc, sandbox);
vm.runInContext(utilsSrc, sandbox);

const ctx = {
  customers: [],
  invoices: [],
  estimates: [],
  products: [],
  parties: [],
  staff: [],
  purchaseOrders: [],
  expenses: [],
  returns: [],
  letters: [],
  reminders: [],
  notes: [],
  goals: [],
  plannerAccounts: [{ id: 10, name: 'Cash', archived: false, calculatedBalance: 5000 }],
  plannerRecurring: []
};

const Engine = sandbox.BillsoftSearchEngine || sandbox.window.BillsoftSearchEngine;
assert(Engine && typeof Engine.search === 'function', 'BillsoftSearchEngine.search must be defined');

const expenseRes = Engine.search('spent 250 on coffee', ctx);
assert(expenseRes.utilities.length >= 1, 'Expected Planner expense action preview in utilities');
assert.strictEqual(expenseRes.utilities[0].itemType, 'assistant_action_preview');
assert.strictEqual(expenseRes.utilities[0].editableConfig.kind, 'expense');
assert.strictEqual(expenseRes.utilities[0].editableConfig.initialValues.amount, 250);

const incomeRes = Engine.search('received 15000 salary', ctx);
assert(incomeRes.utilities.length >= 1, 'Expected Planner income action preview');
assert.strictEqual(incomeRes.utilities[0].editableConfig.kind, 'planner_income');

const transferRes = Engine.search('transfer 1000 from Cash to HDFC', ctx);
assert(transferRes.utilities.length >= 1, 'Expected Planner transfer action preview');
assert.strictEqual(transferRes.utilities[0].editableConfig.kind, 'planner_transfer');

const recurringRes = Engine.search('recurring 5000 monthly rent', ctx);
assert(recurringRes.utilities.length >= 1, 'Expected Planner recurring action preview');
assert.strictEqual(recurringRes.utilities[0].editableConfig.kind, 'planner_recurring');

const goalRes = Engine.search('add goal read 12 books', ctx);
assert(goalRes.utilities.length >= 1, 'Expected Planner goal action preview');
assert.strictEqual(goalRes.utilities[0].editableConfig.kind, 'planner_goal');

const habitRes = Engine.search('check in meditation', ctx);
assert(habitRes.utilities.length >= 1, 'Expected Planner habit check-in action preview');
assert.strictEqual(habitRes.utilities[0].editableConfig.kind, 'planner_habit_checkin');

const navRes = Engine.search('open money', ctx);
assert(navRes.actions.length >= 1, 'Expected Planner navigate action');
assert.strictEqual(navRes.actions[0].target.page, 'planner');
assert.strictEqual(navRes.actions[0].target.plannerTab, 'money');
console.log('✓ BillsoftSearchEngine handles all PlannerNlpHelper ACTION intents');

// 3. Verify index.html keyboard shortcuts, lock event fix, and flattenedItems deps
assert(indexSrc.includes("window.dispatchEvent(new CustomEvent('billsoft:lock-session'))"), 'Expected /lock to dispatch billsoft:lock-session');
assert(!indexSrc.includes("billsoft:lock-screen"), 'Legacy broken billsoft:lock-screen event must not remain');
assert(indexSrc.includes("notes, goals, plannerAccounts, plannerRecurring, firmProfile, firm]"), 'flattenedItems useMemo must include Planner arrays');
for (const keyCode of ['KeyN', 'KeyT', 'KeyE', 'KeyI', 'KeyM', 'KeyL']) {
  assert(indexSrc.includes(`'${keyCode}'`), `Expected global keyboard shortcut handler for ${keyCode}`);
}
console.log('✓ Global keyboard shortcuts, /lock fix, and flattenedItems deps verified');
