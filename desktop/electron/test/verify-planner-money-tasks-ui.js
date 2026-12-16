const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webappDir = path.resolve(__dirname, '../../../billsoft/src/main/webapp');
const plannerSrc = fs.readFileSync(path.join(webappDir, 'js/components/PlannerWorkspace.js'), 'utf8');
const styleSrc = fs.readFileSync(path.join(webappDir, 'css/style.css'), 'utf8');

// 1. Verify JS syntax
new vm.Script(plannerSrc, { filename: 'PlannerWorkspace.js' });

// 2. Evaluate PlannerWorkspace in a minimal React/Browser sandbox to test pure calculation helpers
const noop = () => {};
const sandbox = {
  React: {
    useState: (v) => [typeof v === 'function' ? v() : v, noop],
    useEffect: noop,
    useMemo: (fn) => fn(),
    Fragment: 'Fragment',
    createElement: (...args) => ({ args })
  },
  BillsoftUtils: {
    formatCurrency: (n) => '₹' + Number(n || 0).toFixed(2),
    todayStr: () => '2026-12-11'
  },
  window: {},
  console
};
sandbox.window = sandbox;
sandbox.global = sandbox;
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(plannerSrc, sandbox);

const H = sandbox.PlannerWorkspaceHelpers;
assert(H, 'PlannerWorkspaceHelpers must be exported');

const sampleTxns = [
  { id: 1, type: 'INCOME', amount: 60000, category: 'Salary', accountId: 1, transactionDate: '2026-12-05' },
  { id: 2, type: 'INCOME', amount: 40000, category: 'Consulting', accountId: 2, transactionDate: '2026-11-18' },
  { id: 3, type: 'EXPENSE', amount: 15000, category: 'Rent', accountId: 1, transactionDate: '2026-12-02' },
  { id: 4, type: 'EXPENSE', amount: 5000, category: 'Food', accountId: 1, transactionDate: '2026-12-06' },
  { id: 5, type: 'EXPENSE', amount: 2000, category: 'Travel', accountId: 2, transactionDate: '2025-12-20' },
  { id: 6, type: 'TRANSFER', amount: 25000, category: 'Transfer', accountId: 1, transferAccountId: 2, transactionDate: '2026-12-07' }
];

// 3. Income & Expense category aggregation + Transfer exclusion
const inc = H.aggregateCategoryBreakdown(sampleTxns, 'INCOME');
assert.strictEqual(inc.total, 100000);
assert.strictEqual(inc.items.length, 2);
assert.strictEqual(inc.items[0].category, 'Salary');
assert.strictEqual(inc.items[0].pct, 60);
assert.strictEqual(inc.items[1].pct, 40);

const exp = H.aggregateCategoryBreakdown(sampleTxns, 'EXPENSE');
assert.strictEqual(exp.total, 22000);
assert.strictEqual(exp.items.length, 3);
assert.strictEqual(exp.items[0].category, 'Rent');

// 4. Zero-transaction chart state (must not produce NaN)
const emptyInc = H.aggregateCategoryBreakdown([], 'INCOME');
assert.strictEqual(emptyInc.total, 0);
assert.strictEqual(emptyInc.items.length, 0);
const transferOnly = H.aggregateCategoryBreakdown([sampleTxns[5]], 'EXPENSE');
assert.strictEqual(transferOnly.total, 0);

// 5. Account filter calculations (includes incoming/outgoing transfer matching, excludes transfer from income/expense)
const acct1Txns = H.filterOverviewTransactions(sampleTxns, { accountId: '1' });
assert.strictEqual(acct1Txns.length, 4);
assert.strictEqual(H.aggregateCategoryBreakdown(acct1Txns, 'INCOME').total, 60000);
assert.strictEqual(H.aggregateCategoryBreakdown(acct1Txns, 'EXPENSE').total, 20000);

// 6. Date filter calculations
const decTxns = H.filterOverviewTransactions(sampleTxns, { fromDate: '2026-12-01', toDate: '2026-12-31' });
assert.strictEqual(H.aggregateCategoryBreakdown(decTxns, 'INCOME').total, 60000);
assert.strictEqual(H.aggregateCategoryBreakdown(decTxns, 'EXPENSE').total, 20000);

// 7. Monthly aggregation across year boundary (Dec 2025 -> Feb 2026, with zero-value Jan/Feb 2026)
const crossYear = H.aggregateMonthlyIncomeExpense(sampleTxns, {
  fromDate: '2025-12-01',
  toDate: '2026-02-28'
});
assert.strictEqual(crossYear.length, 3);
assert.strictEqual(crossYear[0].key, '2025-12');
assert.strictEqual(crossYear[0].expense, 2000);
assert.strictEqual(crossYear[1].key, '2026-01');
assert.strictEqual(crossYear[1].income, 0);
assert.strictEqual(crossYear[1].expense, 0);
assert.strictEqual(crossYear[2].key, '2026-02');

// Default 6-month series excludes transfers
const sixMonths = H.aggregateMonthlyIncomeExpense(sampleTxns, {
  monthsCount: 6,
  now: new Date('2026-12-11T12:00:00Z')
});
assert.strictEqual(sixMonths.length, 6);
const decBucket = sixMonths.find(b => b.key === '2026-12');
assert(decBucket);
assert.strictEqual(decBucket.income, 60000);
assert.strictEqual(decBucket.expense, 20000);

// 8. Kanban status normalization, reordering & layout classes
assert.strictEqual(H.normalizeTaskStatus('TODO', false), 'TO_DO');
assert.strictEqual(H.normalizeTaskStatus('IN_PROGRESS', false), 'IN_PROGRESS');
assert.strictEqual(H.normalizeTaskStatus('BACKLOG', true), 'DONE');

const kanbanSample = [
  { id: 101, title: 'A', _status: 'TO_DO', sortOrder: 0 },
  { id: 102, title: 'B', _status: 'TO_DO', sortOrder: 1 },
  { id: 103, title: 'C', _status: 'IN_PROGRESS', sortOrder: 0 }
];
const movedWithin = H.reorderKanbanColumn(kanbanSample, 102, 'TO_DO', 0);
assert.strictEqual(movedWithin.length, 2);
assert.strictEqual(movedWithin[0].id, 102);
assert.strictEqual(movedWithin[0].sortOrder, 0);
assert.strictEqual(movedWithin[1].id, 101);
assert.strictEqual(movedWithin[1].sortOrder, 1);

const movedAcross = H.reorderKanbanColumn(kanbanSample, 101, 'IN_PROGRESS', 1);
assert.strictEqual(movedAcross.length, 2);
assert.strictEqual(movedAcross[1].id, 101);
assert.strictEqual(movedAcross[1].status, 'IN_PROGRESS');
assert.strictEqual(movedAcross[1].sortOrder, 1);

assert(plannerSrc.includes('planner-money-filter-bar'), 'Money filter bar class must be used');
assert(plannerSrc.includes('planner-txn-filter-bar'), 'Transactions 2-row filter bar class must be used');
assert(plannerSrc.includes('planner-money-kpi-bar'), 'Money KPI bar class must be used');
assert(plannerSrc.includes('planner-money-charts-grid'), 'Money charts grid class must be used');
assert(plannerSrc.includes('planner-tasks-toolbar'), 'Tasks toolbar class must be used');
assert(plannerSrc.includes('planner-tasks-kanban'), 'Tasks Kanban grid class must be used');
assert(plannerSrc.includes('planner-kanban-drop-line'), 'Kanban drop insertion indicator must be rendered');
assert(plannerSrc.includes('justDraggedRef'), 'Kanban must prevent accidental click after drag');
assert(plannerSrc.includes('handleMoveTask'), 'Kanban drag/drop move handler must be preserved');
assert(plannerSrc.includes('API.reminders.move'), 'Task ordering persistence must be preserved');
assert(plannerSrc.includes('Received Into *') && plannerSrc.includes('Paid From *') && plannerSrc.includes('Transfer From *') && plannerSrc.includes('Transfer To *'), 'Explicit form labels must be present');
assert(plannerSrc.includes('Income Category *') && plannerSrc.includes('Expense Category *'), 'Category labels must be present');

for (const cls of [
  '.planner-money-filter-bar',
  '.planner-txn-filter-bar',
  '.planner-money-kpi-bar',
  '.planner-money-charts-grid',
  '.planner-tasks-toolbar',
  '.planner-tasks-filter-row',
  '.planner-tasks-secondary-row',
  '.planner-tasks-kanban',
  '.planner-kanban-drop-line'
]) {
  assert(styleSrc.includes(cls), `Missing CSS rule ${cls} in style.css`);
}

console.log('✓ ALL PLANNER MONEY & TASKS UI/CALCULATION CHECKS PASSED');
