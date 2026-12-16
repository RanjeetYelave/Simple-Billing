(function () {
  const { useState, useEffect, useMemo, useRef, Fragment } = React;

  const KANBAN_COLS = [
    { id: 'BACKLOG', label: 'Backlog', color: '#64748b' },
    { id: 'TO_DO', label: 'To Do', color: '#2563eb' },
    { id: 'IN_PROGRESS', label: 'In Progress', color: '#d97706' },
    { id: 'DONE', label: 'Done', color: '#059669' },
  ];

  const PRIORITIES = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
  const PRIORITY_COLORS = {
    URGENT: { bg: '#fee2e2', fg: '#991b1b' },
    HIGH: { bg: '#ffedd5', fg: '#9a3412' },
    MEDIUM: { bg: '#e0f2fe', fg: '#075985' },
    LOW: { bg: '#f1f5f9', fg: '#475569' },
  };

  const ACCOUNT_TYPES = [
    { id: 'BANK', label: 'Bank Account' },
    { id: 'CASH', label: 'Cash Wallet' },
    { id: 'INVESTMENT', label: 'Investment' },
    { id: 'SIP_MF', label: 'SIP / Mutual Fund' },
    { id: 'FD_RD', label: 'FD / RD' },
    { id: 'CRYPTO', label: 'Crypto / Bitcoin' },
    { id: 'CUSTOM', label: 'Custom' },
  ];
  const INVESTMENT_TYPES = new Set(['INVESTMENT', 'SIP_MF', 'FD_RD', 'CRYPTO']);

  const WEEKDAYS = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'];
  const INCOME_PALETTE = ['#059669', '#10b981', '#0d9488', '#16a34a', '#65a30d', '#047857', '#34d399'];
  const EXPENSE_PALETTE = ['#dc2626', '#ea580c', '#d97706', '#e11d48', '#7c3aed', '#0284c7', '#64748b'];

  function filterOverviewTransactions(transactions, { accountId = '', fromDate = '', toDate = '' } = {}) {
    return (transactions || []).filter(t => {
      if (!t) return false;
      if (accountId && String(t.accountId) !== String(accountId) && String(t.transferAccountId) !== String(accountId)) return false;
      if (fromDate && t.transactionDate && String(t.transactionDate).slice(0, 10) < fromDate) return false;
      if (toDate && t.transactionDate && String(t.transactionDate).slice(0, 10) > toDate) return false;
      return true;
    });
  }

  function aggregateCategoryBreakdown(transactions, txnType) {
    const map = {};
    let total = 0;
    (transactions || []).forEach(t => {
      if (!t || t.type !== txnType || t.type === 'TRANSFER') return;
      const amt = Number(t.amount || 0);
      if (!(amt > 0)) return;
      const cat = (t.category || 'General').trim() || 'General';
      map[cat] = (map[cat] || 0) + amt;
      total += amt;
    });
    const sorted = Object.entries(map)
      .map(([category, amount]) => ({
        category,
        amount,
        pct: total > 0 ? Math.round((amount / total) * 1000) / 10 : 0
      }))
      .sort((a, b) => b.amount - a.amount);
    return { items: sorted, total };
  }

  function aggregateMonthlyIncomeExpense(transactions, { monthsCount = 6, fromDate = '', toDate = '', now = new Date() } = {}) {
    const n = Math.max(2, Math.min(12, Number(monthsCount || 6)));
    const buckets = [];
    const bucketByKey = {};

    if (fromDate && toDate && fromDate <= toDate) {
      const startParts = fromDate.slice(0, 7).split('-').map(Number);
      const endParts = toDate.slice(0, 7).split('-').map(Number);
      let y = startParts[0];
      let m = startParts[1] - 1;
      const endY = endParts[0];
      const endM = endParts[1] - 1;
      let guard = 0;
      while ((y < endY || (y === endY && m <= endM)) && guard < 24) {
        const d = new Date(y, m, 1);
        const key = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
        const label = d.toLocaleDateString('en-US', { month: 'short', year: '2-digit' });
        const item = { key, label, income: 0, expense: 0 };
        buckets.push(item);
        bucketByKey[key] = item;
        m += 1;
        if (m > 11) { m = 0; y += 1; }
        guard += 1;
      }
    } else {
      const anchor = toDate ? new Date(`${toDate.slice(0, 7)}-01T00:00:00`) : now;
      const baseYear = isNaN(anchor.getTime()) ? now.getFullYear() : anchor.getFullYear();
      const baseMonth = isNaN(anchor.getTime()) ? now.getMonth() : anchor.getMonth();
      for (let i = n - 1; i >= 0; i--) {
        const d = new Date(baseYear, baseMonth - i, 1);
        const key = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
        const label = d.toLocaleDateString('en-US', { month: 'short', year: '2-digit' });
        const item = { key, label, income: 0, expense: 0 };
        buckets.push(item);
        bucketByKey[key] = item;
      }
    }

    (transactions || []).forEach(t => {
      if (!t || !t.transactionDate || t.type === 'TRANSFER') return;
      const dateStr = String(t.transactionDate).slice(0, 10);
      if (fromDate && dateStr < fromDate) return;
      if (toDate && dateStr > toDate) return;
      const ym = dateStr.slice(0, 7);
      const b = bucketByKey[ym];
      if (!b) return;
      const amt = Number(t.amount || 0);
      if (!(amt > 0)) return;
      if (t.type === 'INCOME') b.income += amt;
      else if (t.type === 'EXPENSE') b.expense += amt;
    });
    return buckets;
  }

  function PlannerCategoryPieChart({ title, transactions = [], txnType = 'EXPENSE', selectedCategory, onSelectCategory }) {
    const [hoveredCat, setHoveredCat] = useState(null);
    const palette = txnType === 'INCOME' ? INCOME_PALETTE : EXPENSE_PALETTE;
    const { items, total } = useMemo(() => aggregateCategoryBreakdown(transactions, txnType), [transactions, txnType]);

    const size = 136;
    const cx = size / 2;
    const cy = size / 2;
    const outerR = 56;
    const innerR = 36;

    const slices = useMemo(() => {
      if (!(total > 0)) return [];
      let angle = -Math.PI / 2;
      return items.map((item, idx) => {
        const frac = item.amount / total;
        const sweep = frac >= 0.9999 ? (Math.PI * 1.9999) : (frac * Math.PI * 2);
        const start = angle;
        const end = angle + sweep;
        angle = end;
        const largeArc = sweep > Math.PI ? 1 : 0;
        const rOut = (hoveredCat === item.category || selectedCategory === item.category) ? outerR + 3 : outerR;
        const x1 = cx + rOut * Math.cos(start);
        const y1 = cy + rOut * Math.sin(start);
        const x2 = cx + rOut * Math.cos(end);
        const y2 = cy + rOut * Math.sin(end);
        const x3 = cx + innerR * Math.cos(end);
        const y3 = cy + innerR * Math.sin(end);
        const x4 = cx + innerR * Math.cos(start);
        const y4 = cy + innerR * Math.sin(start);
        const d = `M ${x1} ${y1} A ${rOut} ${rOut} 0 ${largeArc} 1 ${x2} ${y2} L ${x3} ${y3} A ${innerR} ${innerR} 0 ${largeArc} 0 ${x4} ${y4} Z`;
        return {
          ...item,
          color: palette[idx % palette.length],
          d
        };
      });
    }, [items, total, hoveredCat, selectedCategory, palette]);

    const activeSlice = hoveredCat ? slices.find(s => s.category === hoveredCat) : null;

    return React.createElement('div', { className: 'card rcrm-dash-card', style: { padding: '12px 14px' } },
      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 } },
        React.createElement('strong', { style: { fontSize: '0.9rem' } }, title),
        React.createElement('span', { style: { fontSize: '0.8rem', fontWeight: 700, fontVariantNumeric: 'tabular-nums', color: txnType === 'INCOME' ? 'var(--status-success, #059669)' : 'var(--status-error, #dc2626)' } },
          activeSlice ? `${activeSlice.category}: ${BillsoftUtils.formatCurrency(activeSlice.amount)} (${activeSlice.pct}%)` : `Total: ${BillsoftUtils.formatCurrency(total)}`
        )
      ),
      !(total > 0)
        ? React.createElement('div', { style: { padding: '18px 10px', textAlign: 'center', color: 'var(--text-muted)', fontSize: '0.82rem' } },
            `No ${txnType.toLowerCase()} transactions in this period.`
          )
        : React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap' } },
            React.createElement('svg', { width: size, height: size, viewBox: `0 0 ${size} ${size}`, style: { flexShrink: 0 } },
              slices.map(s => React.createElement('path', {
                key: s.category,
                d: s.d,
                fill: s.color,
                stroke: 'var(--bg-card, #fff)',
                strokeWidth: 1.5,
                style: { cursor: 'pointer', transition: 'all 140ms ease' },
                onMouseEnter: () => setHoveredCat(s.category),
                onMouseLeave: () => setHoveredCat(null),
                onClick: () => onSelectCategory && onSelectCategory(selectedCategory === s.category ? null : s.category)
              }, React.createElement('title', null, `${s.category}: ${BillsoftUtils.formatCurrency(s.amount)} (${s.pct}%)`))),
              React.createElement('text', { x: cx, y: cy - 3, textAnchor: 'middle', fontSize: 9.5, fill: 'var(--text-muted, #64748b)' }, txnType === 'INCOME' ? 'Income' : 'Expenses'),
              React.createElement('text', { x: cx, y: cy + 11, textAnchor: 'middle', fontSize: 11, fontWeight: 700, fill: 'var(--text, #0f172a)' }, BillsoftUtils.formatCurrency(total))
            ),
            React.createElement('div', { style: { flex: 1, minWidth: 150, display: 'flex', flexDirection: 'column', gap: 4, maxHeight: 148, overflowY: 'auto' } },
              slices.map(s => {
                const isSel = selectedCategory === s.category;
                return React.createElement('button', {
                  key: s.category,
                  type: 'button',
                  onClick: () => onSelectCategory && onSelectCategory(isSel ? null : s.category),
                  style: {
                    display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8,
                    padding: '4px 7px', borderRadius: 6, textAlign: 'left', cursor: 'pointer',
                    background: isSel ? 'var(--bg-hover, #f1f5f9)' : 'transparent',
                    border: isSel ? '1px solid var(--primary)' : '1px solid transparent',
                    color: 'var(--text, #0f172a)', fontSize: '0.78rem'
                  }
                },
                  React.createElement('span', { style: { display: 'inline-flex', alignItems: 'center', gap: 6, minWidth: 0 } },
                    React.createElement('span', { style: { width: 9, height: 9, borderRadius: 3, background: s.color, flexShrink: 0 } }),
                    React.createElement('span', { style: { overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } }, s.category)
                  ),
                  React.createElement('span', { style: { fontWeight: 600, fontVariantNumeric: 'tabular-nums', whiteSpace: 'nowrap' } }, `${BillsoftUtils.formatCurrency(s.amount)} (${s.pct}%)`)
                );
              })
            )
          )
    );
  }

  function PlannerMonthlyTrendChart({ transactions = [], monthsCount = 6, fromDate = '', toDate = '', onChangeMonths }) {
    const [hoveredIdx, setHoveredIdx] = useState(null);
    const series = useMemo(
      () => aggregateMonthlyIncomeExpense(transactions, { monthsCount, fromDate, toDate }),
      [transactions, monthsCount, fromDate, toDate]
    );

    const w = 760;
    const h = 210;
    const padL = 52;
    const padR = 16;
    const padT = 14;
    const padB = 26;
    const plotW = w - padL - padR;
    const plotH = h - padT - padB;
    const maxVal = Math.max(100, ...series.map(s => Math.max(s.income, s.expense)));
    const xAt = (idx) => series.length <= 1 ? padL + plotW / 2 : padL + (idx / (series.length - 1)) * plotW;
    const yAt = (val) => padT + plotH - (val / maxVal) * plotH;

    const incomePath = series.map((s, i) => `${i === 0 ? 'M' : 'L'} ${xAt(i)} ${yAt(s.income)}`).join(' ');
    const expensePath = series.map((s, i) => `${i === 0 ? 'M' : 'L'} ${xAt(i)} ${yAt(s.expense)}`).join(' ');
    const hovered = hoveredIdx != null ? series[hoveredIdx] : null;

    return React.createElement('div', { className: 'card rcrm-dash-card', style: { padding: '12px 14px', marginBottom: 12, width: '100%' } },
      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10, marginBottom: 8 } },
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap' } },
          React.createElement('strong', { style: { fontSize: '0.9rem' } }, 'Monthly Income vs Expenses'),
          React.createElement('div', { style: { display: 'flex', gap: 12, fontSize: '0.78rem' } },
            React.createElement('span', { style: { display: 'inline-flex', alignItems: 'center', gap: 5 } },
              React.createElement('span', { style: { width: 12, height: 3, background: '#059669', borderRadius: 2 } }), 'Income'
            ),
            React.createElement('span', { style: { display: 'inline-flex', alignItems: 'center', gap: 5 } },
              React.createElement('span', { style: { width: 12, height: 3, background: '#dc2626', borderRadius: 2 } }), 'Expenses'
            )
          )
        ),
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
          hovered && React.createElement('span', { style: { fontSize: '0.76rem', padding: '3px 8px', borderRadius: 6, background: 'var(--bg-hover, #f1f5f9)', fontVariantNumeric: 'tabular-nums' } },
            `${hovered.label}: In ${BillsoftUtils.formatCurrency(hovered.income)} • Out ${BillsoftUtils.formatCurrency(hovered.expense)}`
          ),
          React.createElement('select', {
            className: 'select select-sm',
            style: { width: 'auto', height: 30, fontSize: '0.8rem', padding: '0 28px 0 10px' },
            value: String(monthsCount),
            onChange: e => onChangeMonths && onChangeMonths(Number(e.target.value))
          },
            React.createElement('option', { value: '3' }, 'Last 3 Months'),
            React.createElement('option', { value: '6' }, 'Last 6 Months'),
            React.createElement('option', { value: '12' }, 'Last 12 Months')
          )
        )
      ),
      React.createElement('div', { style: { width: '100%' } },
        React.createElement('svg', { viewBox: `0 0 ${w} ${h}`, style: { width: '100%', height: 'auto', display: 'block' } },
          [0, 0.25, 0.5, 0.75, 1].map(frac => {
            const y = padT + plotH * (1 - frac);
            const val = Math.round(maxVal * frac);
            return React.createElement(Fragment, { key: frac },
              React.createElement('line', { x1: padL, y1: y, x2: w - padR, y2: y, stroke: 'var(--border-light, #e2e8f0)', strokeDasharray: '3 3' }),
              React.createElement('text', { x: padL - 6, y: y + 4, textAnchor: 'end', fontSize: 10, fill: 'var(--text-muted, #64748b)' }, val >= 1000 ? `${Math.round(val / 100) / 10}k` : val)
            );
          }),
          React.createElement('path', { d: incomePath, fill: 'none', stroke: '#059669', strokeWidth: 2.5, strokeLinecap: 'round', strokeLinejoin: 'round' }),
          React.createElement('path', { d: expensePath, fill: 'none', stroke: '#dc2626', strokeWidth: 2.5, strokeLinecap: 'round', strokeLinejoin: 'round' }),
          series.map((s, idx) => {
            const cx = xAt(idx);
            return React.createElement(Fragment, { key: s.key },
              React.createElement('circle', {
                cx, cy: yAt(s.income), r: hoveredIdx === idx ? 5 : 3.5, fill: '#059669', stroke: '#fff', strokeWidth: 1.5,
                style: { cursor: 'pointer' },
                onMouseEnter: () => setHoveredIdx(idx),
                onMouseLeave: () => setHoveredIdx(null)
              }, React.createElement('title', null, `${s.label} Income: ${BillsoftUtils.formatCurrency(s.income)}`)),
              React.createElement('circle', {
                cx, cy: yAt(s.expense), r: hoveredIdx === idx ? 5 : 3.5, fill: '#dc2626', stroke: '#fff', strokeWidth: 1.5,
                style: { cursor: 'pointer' },
                onMouseEnter: () => setHoveredIdx(idx),
                onMouseLeave: () => setHoveredIdx(null)
              }, React.createElement('title', null, `${s.label} Expenses: ${BillsoftUtils.formatCurrency(s.expense)}`)),
              React.createElement('text', { x: cx, y: h - 7, textAnchor: 'middle', fontSize: 10.5, fill: 'var(--text-secondary, #475569)' }, s.label)
            );
          })
        )
      )
    );
  }

  function normalizeTaskStatus(s, completed) {
    if (completed) return 'DONE';
    const up = (s || 'TO_DO').toUpperCase();
    if (up === 'TODO') return 'TO_DO';
    return KANBAN_COLS.some(c => c.id === up) ? up : 'TO_DO';
  }

  function reorderKanbanColumn(tasks, taskId, targetStatus, targetIndex = null) {
    const normTarget = normalizeTaskStatus(targetStatus, false);
    const moving = (tasks || []).find(t => String(t.id) === String(taskId));
    if (!moving) return [];
    const targetColTasks = (tasks || [])
      .filter(t => String(t.id) !== String(taskId) && normalizeTaskStatus(t._status || t.status, t.completed) === normTarget)
      .sort((a, b) => (a.sortOrder || 0) - (b.sortOrder || 0) || (b.id - a.id));
    const idx = targetIndex == null
      ? targetColTasks.length
      : Math.max(0, Math.min(targetColTasks.length, Number(targetIndex)));
    targetColTasks.splice(idx, 0, moving);
    return targetColTasks.map((t, order) => ({
      id: t.id,
      status: normTarget,
      sortOrder: order,
      completed: normTarget === 'DONE',
      isMoved: String(t.id) === String(taskId)
    }));
  }

  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatInlineMarkdown(text) {
    let out = escapeHtml(text);
    out = out.replace(/`([^`]+)`/g, '<code style="background:var(--bg-hover);padding:1px 5px;border-radius:4px;font-size:0.85em;">$1</code>');
    out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    out = out.replace(/(https?:\/\/[^\s<]+)/g, '<a href="$1" target="_blank" rel="noopener noreferrer" style="color:var(--primary);text-decoration:underline;">$1</a>');
    return out;
  }

  function renderFormattedNote(content) {
    const lines = String(content || '').split('\n');
    const nodes = [];
    let inCode = false;
    let codeBuf = [];

    lines.forEach((raw, idx) => {
      if (raw.trim().startsWith('```')) {
        if (!inCode) {
          inCode = true;
          codeBuf = [];
        } else {
          nodes.push(React.createElement('pre', {
            key: 'code-' + idx,
            style: { background: 'var(--bg-secondary)', padding: 12, borderRadius: 8, overflowX: 'auto', fontSize: '0.82rem', border: '1px solid var(--border)' }
          }, codeBuf.join('\n')));
          inCode = false;
          codeBuf = [];
        }
        return;
      }
      if (inCode) {
        codeBuf.push(raw);
        return;
      }
      const trimmed = raw.trim();
      if (!trimmed) {
        nodes.push(React.createElement('div', { key: 'sp-' + idx, style: { height: 8 } }));
      } else if (trimmed.startsWith('### ')) {
        nodes.push(React.createElement('h4', { key: idx, style: { margin: '10px 0 4px', fontSize: '0.98rem' }, dangerouslySetInnerHTML: { __html: formatInlineMarkdown(trimmed.slice(4)) } }));
      } else if (trimmed.startsWith('## ')) {
        nodes.push(React.createElement('h3', { key: idx, style: { margin: '12px 0 6px', fontSize: '1.08rem' }, dangerouslySetInnerHTML: { __html: formatInlineMarkdown(trimmed.slice(3)) } }));
      } else if (trimmed.startsWith('# ')) {
        nodes.push(React.createElement('h2', { key: idx, style: { margin: '12px 0 6px', fontSize: '1.22rem' }, dangerouslySetInnerHTML: { __html: formatInlineMarkdown(trimmed.slice(2)) } }));
      } else if (/^- \[(x|X| )\] /.test(trimmed)) {
        const checked = trimmed[3] === 'x' || trimmed[3] === 'X';
        nodes.push(React.createElement('div', { key: idx, style: { display: 'flex', alignItems: 'center', gap: 8, margin: '4px 0' } },
          React.createElement('input', { type: 'checkbox', checked, readOnly: true }),
          React.createElement('span', {
            style: { textDecoration: checked ? 'line-through' : 'none', color: checked ? 'var(--text-muted)' : 'var(--text)' },
            dangerouslySetInnerHTML: { __html: formatInlineMarkdown(trimmed.slice(6)) }
          })
        ));
      } else if (trimmed.startsWith('- ') || trimmed.startsWith('* ')) {
        nodes.push(React.createElement('div', { key: idx, style: { paddingLeft: 14, margin: '3px 0' }, dangerouslySetInnerHTML: { __html: '&bull; ' + formatInlineMarkdown(trimmed.slice(2)) } }));
      } else {
        nodes.push(React.createElement('div', { key: idx, style: { margin: '3px 0', lineHeight: 1.5 }, dangerouslySetInnerHTML: { __html: formatInlineMarkdown(raw) } }));
      }
    });
    return nodes;
  }

  function PlannerPage({
    reminders = [],
    notes = [],
    goals = [],
    firms = [],
    customers = [],
    onMarkDone,
    onUpdateReminder,
    onDeleteReminder,
    onCreateReminder,
    onCreateTask,
    onCreateNote,
    onUpdateNote,
    onDeleteNote,
    onCreateGoal,
    onUpdateGoal,
    onDeleteGoal,
    onCheckInGoal,
    onIncrementGoal,
    onResetGoal,
    onRefreshPlanner,
  }) {
    const resolveNav = (nav) => {
      if (!nav || nav.page !== 'planner') return null;
      const raw = (nav.plannerTab || nav.tab || nav.subTab || '').toLowerCase();
      let section = 'tasks';
      let moneySub = null;
      let taskType = null;
      let txnFilter = null;
      if (raw === 'money') section = 'money';
      else if (raw === 'expenses') { section = 'money'; moneySub = 'transactions'; txnFilter = 'EXPENSE'; }
      else if (raw === 'savings' || raw === 'accounts') { section = 'money'; moneySub = 'accounts'; }
      else if (raw === 'recurring') { section = 'money'; moneySub = 'recurring'; }
      else if (raw === 'goals' || raw === 'trackers') section = 'goals';
      else if (raw === 'notes' || raw === 'memos') section = 'notes';
      else if (raw === 'reminders' || (nav.taskFilter && String(nav.taskFilter).toLowerCase() === 'reminders')) { section = 'tasks'; taskType = 'reminder'; }
      else section = 'tasks';
      return { section, moneySub: nav.moneySubTab || moneySub, taskType, txnFilter: nav.moneyType || txnFilter, recordId: nav.recordId || null };
    };

    const initial = useMemo(() => {
      const pending = typeof window !== 'undefined' && window.__billsoftPendingNav;
      if (pending && pending.page === 'planner' && (!pending.ts || Date.now() - pending.ts < 15000)) {
        return resolveNav(pending);
      }
      return { section: 'tasks' };
    }, []);

    const [activeSection, setActiveSection] = useState(initial ? initial.section : 'tasks');

    // ── Tasks state ──
    const [taskViewMode, setTaskViewMode] = useState('board'); // 'board' | 'list'
    const [taskTypeFilter, setTaskTypeFilter] = useState(initial && initial.taskType ? initial.taskType : 'all');
    const [taskSearch, setTaskSearch] = useState('');
    const [taskPriorityFilter, setTaskPriorityFilter] = useState('ALL');
    const [taskSort, setTaskSort] = useState('order');
    const [showArchivedTasks, setShowArchivedTasks] = useState(false);
    const [draggedTaskId, setDraggedTaskId] = useState(null);
    const [dragOverCol, setDragOverCol] = useState(null);
    const [dragOverInsertion, setDragOverInsertion] = useState(null);
    const justDraggedRef = useRef(false);
    const movingTaskRef = useRef(false);
    const [localTaskOverrides, setLocalTaskOverrides] = useState({});
    const [highlightedTaskId, setHighlightedTaskId] = useState(initial ? initial.recordId : null);
    const [taskModal, setTaskModal] = useState(null);
    const [goalsSubTab, setGoalsSubTab] = useState('habits'); // 'habits' | 'goals' | 'quit'
    const [showArchivedGoals, setShowArchivedGoals] = useState(false);
    const [isNarrow, setIsNarrow] = useState(() => (typeof window !== 'undefined' ? window.innerWidth < 768 : false));
    const [fetchedCustomers, setFetchedCustomers] = useState([]);
    const effectiveCustomers = (customers && customers.length > 0) ? customers : fetchedCustomers;

    useEffect(() => {
      if (typeof window === 'undefined') return;
      const onResize = () => setIsNarrow(window.innerWidth < 768);
      window.addEventListener('resize', onResize);
      return () => window.removeEventListener('resize', onResize);
    }, []);

    useEffect(() => {
      if (customers && customers.length > 0) return;
      if (typeof API !== 'undefined' && API.customers && API.customers.list) {
        API.customers.list().then(res => setFetchedCustomers(Array.isArray(res) ? res : [])).catch(() => {});
      }
    }, [customers]);

    // ── Money state ──
    const [moneySubTab, setMoneySubTab] = useState(initial && initial.moneySub ? initial.moneySub : 'overview');
    const [accounts, setAccounts] = useState([]);
    const [transactions, setTransactions] = useState([]);
    const [recurringRules, setRecurringRules] = useState([]);
    const [moneyCategories, setMoneyCategories] = useState([]);
    const [moneySummary, setMoneySummary] = useState(null);
    const [moneyLoading, setMoneyLoading] = useState(false);
    const [showArchivedAccounts, setShowArchivedAccounts] = useState(false);
    const [categoryModal, setCategoryModal] = useState(null);
    const [inlineCategoryDraft, setInlineCategoryDraft] = useState(null);
    const [categoryFormError, setCategoryFormError] = useState('');
    const [txnFilterType, setTxnFilterType] = useState(initial && initial.txnFilter ? initial.txnFilter : 'ALL');
    const [txnFilterAccount, setTxnFilterAccount] = useState('');
    const [txnFrom, setTxnFrom] = useState('');
    const [txnTo, setTxnTo] = useState('');
    const [txnSearch, setTxnSearch] = useState('');
    const [accountModal, setAccountModal] = useState(null);
    const [valuationModal, setValuationModal] = useState(null);
    const [valuationHistory, setValuationHistory] = useState([]);
    const [txnModal, setTxnModal] = useState(null);
    const [txnShowNotes, setTxnShowNotes] = useState(false);
    const [txnFormError, setTxnFormError] = useState('');
    const [accountFormError, setAccountFormError] = useState('');
    const [selectedTaskDetail, setSelectedTaskDetail] = useState(null);
    const [overviewAccountId, setOverviewAccountId] = useState('');
    const [chartMonths, setChartMonths] = useState(6);
    const [selectedChartCategory, setSelectedChartCategory] = useState(null); // { type: 'INCOME'|'EXPENSE', category: string }
    const [recurringModal, setRecurringModal] = useState(null);

    // ── Goals state ──
    const [goalModal, setGoalModal] = useState(null);
    const [goalTimelineModal, setGoalTimelineModal] = useState(null);
    const [backdateModal, setBackdateModal] = useState(null);
    const [progressModal, setProgressModal] = useState(null);

    // ── Notes state ──
    const [noteSearch, setNoteSearch] = useState('');
    const [noteTagFilter, setNoteTagFilter] = useState('');
    const [noteSort, setNoteSort] = useState('updated');
    const [selectedNoteId, setSelectedNoteId] = useState(null);
    const [noteEditing, setNoteEditing] = useState(false);
    const [noteDraft, setNoteDraft] = useState(null);

    const loadMoneyData = async () => {
      if (!window.API || !API.plannerMoney) return;
      setMoneyLoading(true);
      try {
        const [accts, txns, recs, sum, cats] = await Promise.all([
          API.plannerMoney.accounts(true).catch(() => []),
          API.plannerMoney.transactions({ from: txnFrom || undefined, to: txnTo || undefined }).catch(() => []),
          API.plannerMoney.recurring().catch(() => []),
          API.plannerMoney.summary({ from: txnFrom || undefined, to: txnTo || undefined }).catch(() => null),
          API.plannerMoney.categories ? API.plannerMoney.categories(null, true).catch(() => []) : Promise.resolve([]),
        ]);
        setAccounts(Array.isArray(accts) ? accts : []);
        setTransactions(Array.isArray(txns) ? txns : []);
        setRecurringRules(Array.isArray(recs) ? recs : []);
        setMoneySummary(sum);
        setMoneyCategories(Array.isArray(cats) ? cats : []);
      } finally {
        setMoneyLoading(false);
      }
    };

    useEffect(() => {
      if (activeSection === 'money') {
        loadMoneyData();
      }
    }, [activeSection, txnFrom, txnTo]);

    // Deep-link event listener
    useEffect(() => {
      const handler = (e) => {
        const resolved = resolveNav(e && e.detail);
        if (!resolved) return;
        setActiveSection(resolved.section);
        if (resolved.moneySub) setMoneySubTab(resolved.moneySub);
        if (resolved.taskType) setTaskTypeFilter(resolved.taskType);
        if (resolved.txnFilter) setTxnFilterType(resolved.txnFilter);
        if (resolved.recordId) {
          setHighlightedTaskId(resolved.recordId);
          if (resolved.section === 'notes') setSelectedNoteId(resolved.recordId);
        }
      };
      window.addEventListener('billsoft:navigate-subtab', handler);
      window.addEventListener('billsoft:navigate', handler);
      return () => {
        window.removeEventListener('billsoft:navigate-subtab', handler);
        window.removeEventListener('billsoft:navigate', handler);
      };
    }, []);

    // Global action dispatcher listener
    useEffect(() => {
      const onAction = (e) => {
        const d = (e && e.detail) || {};
        const act = d.action || d.type || '';
        if (act === 'create-task' || act === 'new-task') {
          setActiveSection('tasks');
          setTaskModal({ type: 'task', status: 'TO_DO', priority: 'MEDIUM', title: '', note: '', dueDate: '', customerId: '' });
        } else if (act === 'create-reminder' || act === 'new-reminder') {
          setActiveSection('tasks');
          setTaskModal({ type: 'reminder', status: 'TO_DO', priority: 'MEDIUM', title: '', note: '', dueDate: '', customerId: '' });
        } else if (act === 'create-income' || act === 'new-income' || act === 'create-expense' || act === 'new-expense' || act === 'create-transfer' || act === 'new-transfer') {
          setActiveSection('money');
          setMoneySubTab('transactions');
          const tType = act.includes('income') ? 'INCOME' : (act.includes('transfer') ? 'TRANSFER' : 'EXPENSE');
          setTxnFormError('');
          setTxnShowNotes(false);
          setTxnModal({ type: tType, title: d.title || '', amount: d.amount || '', category: d.category || (tType === 'INCOME' ? 'Salary' : 'General'), transactionDate: BillsoftUtils.todayStr(), accountId: d.accountId || '', transferAccountId: d.transferAccountId || '', notes: d.notes || '' });
        } else if (act === 'create-goal' || act === 'new-goal') {
          setActiveSection('goals');
          setGoalModal({ goalType: 'GOAL', title: '', targetValue: '10', currentValue: '0', unit: 'units', frequency: 'DAILY', daysOfWeek: '' });
        } else if (act === 'habit-checkin' || act === 'checkin-habit') {
          setActiveSection('goals');
        } else if (act === 'create-note' || act === 'new-note') {
          setActiveSection('notes');
          setNoteEditing(true);
          setNoteDraft({ title: '', content: '', tags: '' });
        }
      };
      window.addEventListener('billsoft:planner-action', onAction);
      return () => window.removeEventListener('billsoft:planner-action', onAction);
    }, []);

    // ════════════════════════════════════════════════════════════════
    // SECTION 1: TASKS (Kanban + List + Reminders + Archive)
    // ════════════════════════════════════════════════════════════════
    const normalizedTasks = useMemo(() => {
      return (reminders || []).map(r => {
        const ov = localTaskOverrides[r.id];
        const merged = ov ? { ...r, ...ov } : r;
        return {
          ...merged,
          _status: normalizeTaskStatus(merged.status, merged.completed),
          _priority: (merged.priority || 'MEDIUM').toUpperCase(),
          _type: (merged.type || 'task').toLowerCase(),
        };
      });
    }, [reminders, localTaskOverrides]);

    const filteredTasks = useMemo(() => {
      const q = taskSearch.trim().toLowerCase();
      const prioRank = { URGENT: 0, HIGH: 1, MEDIUM: 2, LOW: 3 };
      return normalizedTasks
        .filter(t => {
          if (Boolean(t.archived) !== showArchivedTasks) return false;
          if (taskTypeFilter !== 'all' && t._type !== taskTypeFilter) return false;
          if (taskPriorityFilter !== 'ALL' && t._priority !== taskPriorityFilter) return false;
          if (q) {
            const hay = `${t.title || ''} ${t.note || ''} ${t.tags || ''}`.toLowerCase();
            if (!hay.includes(q)) return false;
          }
          return true;
        })
        .sort((a, b) => {
          if (taskSort === 'priority') {
            return (prioRank[a._priority] ?? 2) - (prioRank[b._priority] ?? 2);
          }
          if (taskSort === 'dueDate') {
            return (a.dueDate || '9999').localeCompare(b.dueDate || '9999');
          }
          return (a.sortOrder || 0) - (b.sortOrder || 0) || (b.id - a.id);
        });
    }, [normalizedTasks, showArchivedTasks, taskTypeFilter, taskPriorityFilter, taskSearch, taskSort]);

    const handleMoveTask = async (task, newStatus, targetSortOrder = null) => {
      if (!task || !task.id || movingTaskRef.current) return;
      movingTaskRef.current = true;
      const updates = reorderKanbanColumn(normalizedTasks.filter(t => Boolean(t.archived) === showArchivedTasks), task.id, newStatus, targetSortOrder);
      const overridePatch = {};
      updates.forEach(u => {
        overridePatch[u.id] = { status: u.status, sortOrder: u.sortOrder, completed: u.completed };
      });
      setLocalTaskOverrides(prev => ({ ...prev, ...overridePatch }));
      try {
        await Promise.all(updates.map(u => API.reminders.move(u.id, u.status, u.sortOrder)));
        if (onRefreshPlanner) await onRefreshPlanner();
        setLocalTaskOverrides(prev => {
          const copy = { ...prev };
          updates.forEach(u => { delete copy[u.id]; });
          return copy;
        });
        const colLabel = (KANBAN_COLS.find(c => c.id === newStatus) || {}).label || newStatus;
        window.showToast && window.showToast(`Moved "${task.title}" to ${colLabel}`, 'success');
      } catch (err) {
        setLocalTaskOverrides(prev => {
          const copy = { ...prev };
          updates.forEach(u => { delete copy[u.id]; });
          return copy;
        });
        window.showToast && window.showToast((err && err.message) || 'Failed to move task', 'error');
      } finally {
        movingTaskRef.current = false;
      }
    };

    const handleArchiveTask = async (task) => {
      if (!task || !task.id) return;
      try {
        await API.reminders.archive(task.id, !task.archived);
        window.showToast && window.showToast(task.archived ? 'Task restored' : 'Task archived', 'success');
        if (onRefreshPlanner) await onRefreshPlanner();
      } catch (err) {
        window.showToast && window.showToast((err && err.message) || 'Failed to update archive state', 'error');
      }
    };

    const handleSaveTask = async () => {
      if (!taskModal || !taskModal.title.trim()) {
        window.showToast && window.showToast('Title is required', 'error');
        return;
      }
      const payload = {
        title: taskModal.title.trim(),
        note: (taskModal.note || '').trim(),
        type: taskModal.type || 'task',
        status: taskModal.status || 'TO_DO',
        priority: taskModal.priority || 'MEDIUM',
        dueDate: taskModal.dueDate ? taskModal.dueDate + 'T12:00:00' : null,
        customerId: taskModal.customerId ? Number(taskModal.customerId) : null,
        tags: (taskModal.tags || '').trim(),
        archived: Boolean(taskModal.archived),
      };
      try {
        if (taskModal.id) {
          await onUpdateReminder(taskModal.id, payload);
        } else if (payload.type === 'reminder') {
          await onCreateReminder(payload);
        } else {
          await onCreateTask(payload);
        }
        setTaskModal(null);
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Save failed', 'error');
      }
    };

    // ════════════════════════════════════════════════════════════════
    // SECTION 2: MONEY (Overview, Transactions, Accounts, Recurring)
    // ════════════════════════════════════════════════════════════════
    const activeAccounts = useMemo(() => accounts.filter(a => !a.archived), [accounts]);
    const accountNameById = useMemo(() => {
      const m = {};
      accounts.forEach(a => { m[a.id] = a.name; });
      return m;
    }, [accounts]);

    const filteredTransactions = useMemo(() => {
      const q = txnSearch.trim().toLowerCase();
      return transactions.filter(t => {
        if (txnFilterType !== 'ALL' && t.type !== txnFilterType) return false;
        if (txnFilterAccount && String(t.accountId) !== String(txnFilterAccount) && String(t.transferAccountId) !== String(txnFilterAccount)) return false;
        const tDate = t.transactionDate ? String(t.transactionDate).slice(0, 10) : '';
        if (txnFrom && tDate && tDate < txnFrom) return false;
        if (txnTo && tDate && tDate > txnTo) return false;
        if (q) {
          const hay = `${t.title || ''} ${t.category || ''} ${t.notes || ''}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      });
    }, [transactions, txnFilterType, txnFilterAccount, txnFrom, txnTo, txnSearch]);

    const handleSaveAccount = async () => {
      setAccountFormError('');
      if (!accountModal || !(accountModal.name || '').trim()) {
        setAccountFormError('Account name is required.');
        window.showToast && window.showToast('Account name is required', 'error');
        return;
      }
      const openBal = accountModal.openingBalance === '' || accountModal.openingBalance == null ? 0 : Number(accountModal.openingBalance);
      if (!Number.isFinite(openBal)) {
        setAccountFormError('Opening balance must be a valid number.');
        window.showToast && window.showToast('Opening balance must be a valid number', 'error');
        return;
      }
      const payload = {
        name: accountModal.name.trim(),
        accountType: accountModal.accountType || 'BANK',
        openingBalance: openBal,
        description: (accountModal.description || '').trim(),
        archived: Boolean(accountModal.archived),
      };
      try {
        if (accountModal.id) await API.plannerMoney.updateAccount(accountModal.id, payload);
        else await API.plannerMoney.createAccount(payload);
        setAccountModal(null);
        setAccountFormError('');
        await loadMoneyData();
        window.showToast && window.showToast('Account saved', 'success');
      } catch (err) {
        const msg = (err && err.message) || 'Failed to save account';
        setAccountFormError(msg);
        window.showToast && window.showToast(msg, 'error');
      }
    };

    const handleSaveTransaction = async () => {
      setTxnFormError('');
      const cleanTitle = (txnModal && txnModal.title ? String(txnModal.title) : '').trim();
      const parsedAmount = txnModal ? Number(txnModal.amount) : NaN;
      const acctId = txnModal && (txnModal.accountId || activeAccounts[0]?.id || '');
      if (!cleanTitle) {
        setTxnFormError('Title is required.');
        window.showToast && window.showToast('Title is required', 'error');
        return;
      }
      if (!Number.isFinite(parsedAmount) || parsedAmount <= 0) {
        setTxnFormError('Enter a positive amount greater than 0.');
        window.showToast && window.showToast('Enter a positive amount', 'error');
        return;
      }
      if (!acctId) {
        setTxnFormError('Please select or create an account first.');
        window.showToast && window.showToast('Please select or create an account first', 'error');
        return;
      }
      if (txnModal.type === 'TRANSFER') {
        if (!txnModal.transferAccountId || String(txnModal.transferAccountId) === String(acctId)) {
          setTxnFormError('Select a different destination account for transfer.');
          window.showToast && window.showToast('Select a different destination account for transfer', 'error');
          return;
        }
        const srcAcct = accounts.find(a => String(a.id) === String(acctId));
        if (srcAcct) {
          const baseBal = Number(srcAcct.calculatedBalance || 0);
          const editRestore = (txnModal.id && txnModal._origType === 'TRANSFER' && String(txnModal._origAccountId) === String(acctId))
            ? Number(txnModal._origAmount || 0)
            : 0;
          const available = baseBal + editRestore;
          if (parsedAmount > available) {
            const msg = `Insufficient balance in ${srcAcct.name}. Available: ${BillsoftUtils.formatCurrency(available)}, Requested: ${BillsoftUtils.formatCurrency(parsedAmount)}`;
            setTxnFormError(msg);
            window.showToast && window.showToast(msg, 'error');
            return;
          }
        }
      }
      const payload = {
        type: txnModal.type,
        title: cleanTitle,
        amount: parsedAmount,
        category: txnModal.type === 'TRANSFER' ? 'Transfer' : ((txnModal.category || '').trim() || 'General'),
        transactionDate: txnModal.transactionDate || BillsoftUtils.todayStr(),
        accountId: Number(acctId),
        transferAccountId: txnModal.type === 'TRANSFER' ? Number(txnModal.transferAccountId) : null,
        notes: (txnModal.notes || '').trim(),
      };
      try {
        if (txnModal.id) await API.plannerMoney.updateTransaction(txnModal.id, payload);
        else await API.plannerMoney.createTransaction(payload);
        setTxnModal(null);
        setTxnFormError('');
        await loadMoneyData();
        window.showToast && window.showToast('Transaction saved', 'success');
      } catch (err) {
        const msg = (err && err.message) || 'Transaction failed';
        setTxnFormError(msg);
        window.showToast && window.showToast(msg, 'error');
      }
    };

    const handleSaveRecurring = async () => {
      if (!recurringModal || !recurringModal.title.trim() || !recurringModal.amount || Number(recurringModal.amount) <= 0 || !recurringModal.accountId) {
        window.showToast && window.showToast('Title, positive amount, and account are required', 'error');
        return;
      }
      const payload = {
        title: recurringModal.title.trim(),
        type: recurringModal.type || 'EXPENSE',
        amount: Number(recurringModal.amount),
        category: recurringModal.category || 'General',
        accountId: Number(recurringModal.accountId),
        frequency: recurringModal.frequency || 'MONTHLY',
        startDate: recurringModal.startDate || BillsoftUtils.todayStr(),
        endDate: recurringModal.endDate || null,
        paused: Boolean(recurringModal.paused),
        notes: (recurringModal.notes || '').trim(),
      };
      try {
        if (recurringModal.id) await API.plannerMoney.updateRecurring(recurringModal.id, payload);
        else await API.plannerMoney.createRecurring(payload);
        setRecurringModal(null);
        await loadMoneyData();
        window.showToast && window.showToast('Recurring rule saved', 'success');
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Failed to save rule', 'error');
      }
    };

    const handleDownloadMoneyPdf = async () => {
      try {
        const blob = await API.plannerMoney.downloadStatementPdf({
          from: txnFrom || undefined,
          to: txnTo || undefined,
          accountId: txnFilterAccount || undefined,
          type: txnFilterType !== 'ALL' ? txnFilterType : undefined,
        });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'money-statement.pdf';
        a.click();
        URL.revokeObjectURL(url);
      } catch (err) {
        window.showToast && window.showToast('Failed to generate statement PDF', 'error');
      }
    };

    // ════════════════════════════════════════════════════════════════
    // SECTION 3: GOALS (Today's Habits, My Goals, Quit Habits)
    // ════════════════════════════════════════════════════════════════
    const habitsList = useMemo(() => (goals || []).filter(g => Boolean(g.archived) === showArchivedGoals && (g.goalType === 'HABIT' || g.goalType === 'HABIT_STREAK')), [goals, showArchivedGoals]);
    const myGoalsList = useMemo(() => (goals || []).filter(g => Boolean(g.archived) === showArchivedGoals && (g.goalType === 'GOAL' || !g.goalType)), [goals, showArchivedGoals]);
    const quitHabitsList = useMemo(() => (goals || []).filter(g => Boolean(g.archived) === showArchivedGoals && g.goalType === 'QUIT_HABIT'), [goals, showArchivedGoals]);

    const handleSaveGoal = async () => {
      if (!goalModal || !goalModal.title.trim()) {
        window.showToast && window.showToast('Title is required', 'error');
        return;
      }
      const payload = {
        title: goalModal.title.trim(),
        goalType: goalModal.goalType || 'GOAL',
        targetValue: Number(goalModal.targetValue || 0),
        currentValue: Number(goalModal.currentValue || 0),
        unit: (goalModal.unit || 'units').trim(),
        startDate: goalModal.startDate || BillsoftUtils.todayStr(),
        targetDate: goalModal.targetDate || null,
        frequency: goalModal.frequency || 'DAILY',
        daysOfWeek: goalModal.frequency === 'CUSTOM_DAYS' ? (goalModal.daysOfWeek || 'MON,WED,FRI') : null,
        notes: (goalModal.notes || '').trim(),
      };
      try {
        if (goalModal.id) await onUpdateGoal(goalModal.id, payload);
        else await onCreateGoal(payload);
        setGoalModal(null);
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Failed to save', 'error');
      }
    };

    // ════════════════════════════════════════════════════════════════
    // SECTION 4: NOTES (Desktop Split-View + Mobile List->Detail)
    // ════════════════════════════════════════════════════════════════
    const allNoteTags = useMemo(() => {
      const s = new Set();
      (notes || []).forEach(n => (n.tags || '').split(',').map(x => x.trim()).filter(Boolean).forEach(t => s.add(t)));
      return Array.from(s).sort();
    }, [notes]);

    const filteredNotes = useMemo(() => {
      const q = noteSearch.trim().toLowerCase();
      return (notes || [])
        .filter(n => {
          if (noteTagFilter && !(n.tags || '').toLowerCase().includes(noteTagFilter.toLowerCase())) return false;
          if (q) {
            const hay = `${n.title || ''} ${n.content || ''} ${n.tags || ''}`.toLowerCase();
            if (!hay.includes(q)) return false;
          }
          return true;
        })
        .sort((a, b) => {
          if (noteSort === 'title') return (a.title || '').localeCompare(b.title || '');
          return String(b.updatedAt || b.createdAt || '').localeCompare(String(a.updatedAt || a.createdAt || ''));
        });
    }, [notes, noteSearch, noteTagFilter, noteSort]);

    const selectedNote = useMemo(() => {
      if (!selectedNoteId) return isNarrow ? null : (filteredNotes[0] || null);
      return filteredNotes.find(n => String(n.id) === String(selectedNoteId)) || (isNarrow ? null : (filteredNotes[0] || null));
    }, [filteredNotes, selectedNoteId, isNarrow]);

    const handleSaveNote = async () => {
      if (!noteDraft || !noteDraft.title.trim()) {
        window.showToast && window.showToast('Note title is required', 'error');
        return;
      }
      const payload = {
        title: noteDraft.title.trim(),
        content: noteDraft.content || '',
        tags: (noteDraft.tags || '').trim(),
      };
      try {
        if (noteDraft.id) {
          await onUpdateNote(noteDraft.id, payload);
          setSelectedNoteId(noteDraft.id);
        } else {
          const created = await onCreateNote(payload);
          if (created && created.id) setSelectedNoteId(created.id);
        }
        setNoteEditing(false);
        setNoteDraft(null);
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Failed to save note', 'error');
      }
    };

    // ════════════════════════════════════════════════════════════════
    // RENDER
    // ════════════════════════════════════════════════════════════════
    const topTabs = [
      { id: 'tasks', label: 'Tasks', badge: normalizedTasks.filter(t => !t.archived && t._status !== 'DONE').length },
      { id: 'money', label: 'Money', badge: activeAccounts.length },
      { id: 'goals', label: 'Goals', badge: habitsList.length + myGoalsList.length + quitHabitsList.length },
      { id: 'notes', label: 'Notes', badge: (notes || []).length },
    ];

    const sectionMeta = {
      tasks: { title: 'Tasks & Reminders', desc: 'Organize work across Backlog, To Do, In Progress, and Done' },
      money: { title: 'Personal Money', desc: 'Track accounts, income, expenses, transfers, and recurring cashflow' },
      goals: { title: 'Habits & Goals', desc: 'Daily habit check-ins, personal milestones, and quit-habit streaks' },
      notes: { title: 'Notes', desc: 'Searchable markdown notes with tags and preview-first reading' },
    }[activeSection] || { title: 'Planner', desc: '' };

    const NavTabsComp = typeof window !== 'undefined' && window.RupeeCRMModuleNav;
    const SubTabsComp = typeof window !== 'undefined' && window.RupeeCRMSubTabs;

    return React.createElement('div', { className: 'planner-viewport-container' },
      NavTabsComp
        ? React.createElement(NavTabsComp, {
            tabs: topTabs.map(t => ({ id: t.id, label: t.label, badge: t.badge > 0 ? t.badge : null })),
            activeTab: activeSection,
            onChange: setActiveSection,
            ariaLabel: 'Planner sections'
          })
        : React.createElement('div', { className: 'sub-tabs-bar rcrm-module-nav', role: 'tablist' },
            topTabs.map(tab => React.createElement('button', {
              key: tab.id,
              role: 'tab',
              'aria-selected': activeSection === tab.id,
              className: `rcrm-tab-item${activeSection === tab.id ? ' active' : ''}`,
              onClick: () => setActiveSection(tab.id)
            },
              React.createElement('span', { className: 'rcrm-tab-label' }, tab.label),
              tab.badge > 0 && React.createElement('span', { className: 'rcrm-tab-badge' }, tab.badge)
            ))
          ),

      React.createElement('div', { className: 'planner-workspace-pane' },
        React.createElement('div', { className: 'manager-header rcrm-view-header' },
          React.createElement('div', { className: 'rcrm-view-header-title' },
            React.createElement('h2', { className: 'card-title', style: { margin: 0 } }, sectionMeta.title),
            React.createElement('p', { className: 'rcrm-view-header-desc' }, sectionMeta.desc)
          ),
          React.createElement('div', { className: 'rcrm-action-cluster' },
            activeSection === 'tasks' && React.createElement(Fragment, null,
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: () => setTaskModal({ type: 'reminder', status: 'TO_DO', priority: 'MEDIUM', title: '', note: '', dueDate: BillsoftUtils.todayStr() })
              }, '+ Add Reminder'),
              React.createElement('button', {
                className: 'btn btn-primary btn-sm',
                onClick: () => setTaskModal({ type: 'task', status: 'TO_DO', priority: 'MEDIUM', title: '', note: '', dueDate: '' })
              }, '+ Add Task')
            ),
            activeSection === 'money' && React.createElement(Fragment, null,
              React.createElement('button', {
                className: 'btn btn-primary btn-sm',
                onClick: () => { setTxnFormError(''); setTxnShowNotes(false); setTxnModal({ type: 'INCOME', title: '', amount: '', category: 'Salary', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', notes: '' }); }
              }, '+ Income'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                style: { color: 'var(--status-error, #dc2626)', borderColor: 'var(--status-error-border, #fecaca)' },
                onClick: () => { setTxnFormError(''); setTxnShowNotes(false); setTxnModal({ type: 'EXPENSE', title: '', amount: '', category: 'General', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', notes: '' }); }
              }, '- Expense'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: () => { setTxnFormError(''); setTxnShowNotes(false); setTxnModal({ type: 'TRANSFER', title: 'Transfer', amount: '', category: 'Transfer', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', transferAccountId: activeAccounts[1]?.id || '', notes: '' }); }
              }, '⇄ Transfer')
            ),
            activeSection === 'goals' && React.createElement(Fragment, null,
              React.createElement('button', {
                className: 'btn btn-primary btn-sm',
                onClick: () => setGoalModal({ goalType: 'HABIT', title: '', targetValue: '30', currentValue: '0', unit: 'days', frequency: 'DAILY', daysOfWeek: '', notes: '' })
              }, '+ Habit'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: () => setGoalModal({ goalType: 'GOAL', title: '', targetValue: '12', currentValue: '0', unit: 'books', frequency: 'DAILY', daysOfWeek: '', notes: '' })
              }, '+ Goal'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: () => setGoalModal({ goalType: 'QUIT_HABIT', title: '', targetValue: '30', currentValue: '0', unit: 'days', frequency: 'DAILY', startDate: BillsoftUtils.todayStr(), notes: '' })
              }, '+ Quit Habit')
            ),
            activeSection === 'notes' && React.createElement('button', {
              className: 'btn btn-primary btn-sm',
              onClick: () => { setNoteEditing(true); setNoteDraft({ title: '', content: '', tags: '' }); }
            }, '+ New Note')
          )
        ),

      // ── 1. TASKS SECTION ──
      activeSection === 'tasks' && React.createElement(Fragment, null,
        React.createElement('div', { className: 'planner-tasks-toolbar' },
          React.createElement('div', { className: 'planner-tasks-filter-row' },
            React.createElement('div', { className: 'planner-tasks-search' },
              React.createElement('input', {
                className: 'input input-sm w-full',
                style: { paddingRight: taskSearch ? 28 : 10 },
                placeholder: 'Search tasks & reminders...',
                value: taskSearch,
                onChange: e => setTaskSearch(e.target.value)
              }),
              taskSearch && React.createElement('button', {
                type: 'button',
                className: 'btn btn-ghost btn-xs',
                title: 'Clear search',
                onClick: () => setTaskSearch(''),
                style: { position: 'absolute', right: 4, top: '50%', transform: 'translateY(-50%)', padding: '2px 6px' }
              }, '✕')
            ),
            React.createElement('select', { className: 'select select-sm', value: taskTypeFilter, onChange: e => setTaskTypeFilter(e.target.value) },
              React.createElement('option', { value: 'all' }, 'All Types'),
              React.createElement('option', { value: 'task' }, 'Tasks Only'),
              React.createElement('option', { value: 'reminder' }, 'Reminders Only')
            ),
            React.createElement('select', { className: 'select select-sm', value: taskPriorityFilter, onChange: e => setTaskPriorityFilter(e.target.value) },
              React.createElement('option', { value: 'ALL' }, 'All Priorities'),
              PRIORITIES.map(p => React.createElement('option', { key: p, value: p }, p))
            ),
            React.createElement('select', { className: 'select select-sm', value: taskSort, onChange: e => setTaskSort(e.target.value) },
              React.createElement('option', { value: 'order' }, 'Sort: Board Order'),
              React.createElement('option', { value: 'priority' }, 'Sort: Priority'),
              React.createElement('option', { value: 'dueDate' }, 'Sort: Due Date')
            )
          ),
          React.createElement('div', { className: 'planner-tasks-secondary-row' },
            React.createElement('div', { style: { display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'center', fontSize: '0.76rem', color: 'var(--text-secondary)' } },
              KANBAN_COLS.map(c => React.createElement('span', { key: c.id },
                React.createElement('strong', { style: { color: c.color } }, filteredTasks.filter(t => t._status === c.id).length), ` ${c.label}`
              )),
              React.createElement('span', null,
                React.createElement('strong', { style: { color: 'var(--status-error, #dc2626)' } }, filteredTasks.filter(t => t.dueDate && t._status !== 'DONE' && t.dueDate.split('T')[0] < BillsoftUtils.todayStr()).length), ' Overdue'
              )
            ),
            React.createElement('div', { style: { display: 'flex', gap: 8, alignItems: 'center' } },
              React.createElement('button', {
                className: `btn btn-xs ${showArchivedTasks ? 'btn-primary' : 'btn-outline'}`,
                onClick: () => setShowArchivedTasks(v => !v)
              }, showArchivedTasks ? 'Viewing Archived' : 'Show Archived'),
              React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar', role: 'tablist', 'aria-label': 'Task view mode', style: { marginBottom: 0 } },
                React.createElement('button', {
                  role: 'tab',
                  'aria-selected': taskViewMode === 'board',
                  className: `rcrm-subtab-item btn ${taskViewMode === 'board' ? 'active btn-primary' : 'btn-ghost'}`,
                  onClick: () => setTaskViewMode('board')
                }, 'Board'),
                React.createElement('button', {
                  role: 'tab',
                  'aria-selected': taskViewMode === 'list',
                  className: `rcrm-subtab-item btn ${taskViewMode === 'list' ? 'active btn-primary' : 'btn-ghost'}`,
                  onClick: () => setTaskViewMode('list')
                }, 'List')
              )
            )
          )
        ),

        taskViewMode === 'board'
          ? React.createElement('div', { className: 'planner-tasks-kanban' },
              KANBAN_COLS.map((col, colIdx) => {
                const colTasks = filteredTasks.filter(t => t._status === col.id);
                const isColOver = dragOverCol === col.id;
                const dropIdxForCol = dragOverInsertion && dragOverInsertion.colId === col.id ? dragOverInsertion.index : null;
                return React.createElement('div', {
                  key: col.id,
                  className: `planner-kanban-col-box${isColOver ? ' drag-over' : ''}`,
                  onDragOver: e => {
                    e.preventDefault();
                    e.dataTransfer.dropEffect = 'move';
                    if (dragOverCol !== col.id) setDragOverCol(col.id);
                    if (!dragOverInsertion || dragOverInsertion.colId !== col.id) {
                      setDragOverInsertion({ colId: col.id, index: colTasks.length });
                    }
                  },
                  onDragLeave: e => {
                    if (!e.currentTarget.contains(e.relatedTarget)) {
                      setDragOverCol(null);
                      if (dragOverInsertion && dragOverInsertion.colId === col.id) setDragOverInsertion(null);
                    }
                  },
                  onDrop: e => {
                    e.preventDefault();
                    const insertAt = (dragOverInsertion && dragOverInsertion.colId === col.id) ? dragOverInsertion.index : colTasks.length;
                    setDragOverCol(null);
                    setDragOverInsertion(null);
                    const id = draggedTaskId || Number(e.dataTransfer.getData('text/plain'));
                    const task = normalizedTasks.find(x => x.id === id);
                    setDraggedTaskId(null);
                    if (task) handleMoveTask(task, col.id, insertAt);
                  }
                },
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 } },
                    React.createElement('div', { style: { fontWeight: 700, fontSize: '0.84rem', color: col.color } }, `${col.label} (${colTasks.length})`),
                    React.createElement('button', {
                      className: 'btn btn-ghost btn-xs',
                      title: `Add task to ${col.label}`,
                      onClick: () => setTaskModal({ type: 'task', status: col.id, priority: 'MEDIUM', title: '', note: '', dueDate: '', customerId: '' })
                    }, '+')
                  ),
                  colTasks.map((t, cardIdx) => {
                    const pStyle = PRIORITY_COLORS[t._priority] || PRIORITY_COLORS.MEDIUM;
                    const isHl = highlightedTaskId && String(highlightedTaskId) === String(t.id);
                    const isOverdue = Boolean(t.dueDate && t._status !== 'DONE' && t.dueDate.split('T')[0] < BillsoftUtils.todayStr());
                    const isDragging = String(draggedTaskId) === String(t.id);
                    const showLineBefore = isColOver && dropIdxForCol === cardIdx && !isDragging;
                    const showLineAfter = isColOver && dropIdxForCol === cardIdx + 1 && cardIdx === colTasks.length - 1 && !isDragging;
                    return React.createElement(Fragment, { key: t.id },
                      showLineBefore && React.createElement('div', { className: 'planner-kanban-drop-line' }),
                      React.createElement('div', {
                        className: `planner-kanban-card${isDragging ? ' dragging' : ''}`,
                        draggable: true,
                        onDragStart: e => {
                          justDraggedRef.current = false;
                          setDraggedTaskId(t.id);
                          e.dataTransfer.effectAllowed = 'move';
                          e.dataTransfer.setData('text/plain', String(t.id));
                        },
                        onDragEnd: () => {
                          justDraggedRef.current = true;
                          setTimeout(() => { justDraggedRef.current = false; }, 260);
                          setDraggedTaskId(null);
                          setDragOverCol(null);
                          setDragOverInsertion(null);
                        },
                        onDragOver: e => {
                          e.preventDefault();
                          e.stopPropagation();
                          e.dataTransfer.dropEffect = 'move';
                          const rect = e.currentTarget.getBoundingClientRect();
                          const after = e.clientY >= rect.top + rect.height / 2;
                          const idx = after ? cardIdx + 1 : cardIdx;
                          if (dragOverCol !== col.id) setDragOverCol(col.id);
                          if (!dragOverInsertion || dragOverInsertion.colId !== col.id || dragOverInsertion.index !== idx) {
                            setDragOverInsertion({ colId: col.id, index: idx });
                          }
                        },
                        onDrop: e => {
                          e.preventDefault();
                          e.stopPropagation();
                          const rect = e.currentTarget.getBoundingClientRect();
                          const after = e.clientY >= rect.top + rect.height / 2;
                          const insertAt = after ? cardIdx + 1 : cardIdx;
                          setDragOverCol(null);
                          setDragOverInsertion(null);
                          const id = draggedTaskId || Number(e.dataTransfer.getData('text/plain'));
                          const task = normalizedTasks.find(x => x.id === id);
                          setDraggedTaskId(null);
                          if (task && task.id !== t.id) handleMoveTask(task, col.id, insertAt);
                        },
                        onClick: () => {
                          if (justDraggedRef.current) return;
                          setSelectedTaskDetail(t);
                        },
                        style: {
                          border: (isHl || (selectedTaskDetail && selectedTaskDetail.id === t.id)) ? '2px solid var(--primary)' : (isOverdue ? '1px solid rgba(220, 38, 38, 0.35)' : undefined)
                        }
                      },
                        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', gap: 6, alignItems: 'flex-start' } },
                          React.createElement('div', { style: { display: 'flex', gap: 5, alignItems: 'flex-start', minWidth: 0 } },
                            React.createElement('span', { className: 'planner-kanban-grab', title: 'Drag to reorder or move' }, '⋮⋮'),
                            React.createElement('div', { style: { fontWeight: 600, fontSize: '0.84rem', lineHeight: 1.3 } }, t.title)
                          ),
                          React.createElement('span', { className: 'badge', style: { fontSize: '0.66rem', background: pStyle.bg, color: pStyle.fg, flexShrink: 0 } }, t._priority)
                        ),
                        t.note && React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 3 } }, t.note.slice(0, 80)),
                        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 6, fontSize: '0.72rem', color: isOverdue ? 'var(--status-error, #dc2626)' : 'var(--text-muted)', fontWeight: isOverdue ? 600 : 400 } },
                          React.createElement('span', null, `${t._type === 'reminder' ? '🔔' : '📋'} ${t.dueDate ? t.dueDate.split('T')[0] : 'No due date'}${isOverdue ? ' (Overdue)' : ''}`),
                          React.createElement('div', { style: { display: 'flex', gap: 2 }, onClick: e => e.stopPropagation(), onMouseDown: e => e.stopPropagation() },
                            cardIdx > 0 && React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              title: 'Move up in column',
                              onClick: () => handleMoveTask(t, col.id, cardIdx - 1)
                            }, '↑'),
                            cardIdx < colTasks.length - 1 && React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              title: 'Move down in column',
                              onClick: () => handleMoveTask(t, col.id, cardIdx + 1)
                            }, '↓'),
                            colIdx > 0 && React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              title: `Move to ${KANBAN_COLS[colIdx - 1].label}`,
                              onClick: () => handleMoveTask(t, KANBAN_COLS[colIdx - 1].id)
                            }, '←'),
                            colIdx < KANBAN_COLS.length - 1 && React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              title: `Move to ${KANBAN_COLS[colIdx + 1].label}`,
                              onClick: () => handleMoveTask(t, KANBAN_COLS[colIdx + 1].id)
                            }, '→'),
                            React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              onClick: () => setTaskModal({ ...t, type: t._type, status: t._status, priority: t._priority, dueDate: t.dueDate ? t.dueDate.split('T')[0] : '' })
                            }, '✎'),
                            React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              title: t.archived ? 'Unarchive' : 'Archive',
                              onClick: () => handleArchiveTask(t)
                            }, t.archived ? '↩' : '📦'),
                            React.createElement('button', {
                              className: 'btn btn-ghost btn-xs',
                              style: { color: 'var(--status-error, #dc2626)' },
                              onClick: () => onDeleteReminder(t.id)
                            }, '✕')
                          )
                        )
                      ),
                      showLineAfter && React.createElement('div', { className: 'planner-kanban-drop-line' })
                    );
                  }),
                  colTasks.length === 0 && React.createElement('div', {
                    style: {
                      textAlign: 'center',
                      padding: '28px 10px',
                      color: isColOver ? 'var(--primary)' : 'var(--text-muted)',
                      fontSize: '0.78rem',
                      fontWeight: isColOver ? 600 : 400
                    }
                  }, isColOver ? 'Release to drop here' : 'Drop tasks here')
                );
              })
            )
          : React.createElement('div', { className: 'card firm-table-card' },
              React.createElement('div', { className: 'table-container' },
                React.createElement('table', { className: 'planner-op-table', style: { width: '100%' } },
                React.createElement('thead', null, React.createElement('tr', null,
                  React.createElement('th', null, 'Title'),
                  React.createElement('th', null, 'Type'),
                  React.createElement('th', null, 'Stage'),
                  React.createElement('th', null, 'Priority'),
                  React.createElement('th', null, 'Due Date'),
                  React.createElement('th', { style: { textAlign: 'right' } }, 'Actions')
                )),
                React.createElement('tbody', null,
                  filteredTasks.map(t => React.createElement('tr', { key: t.id },
                    React.createElement('td', null, React.createElement('strong', null, t.title)),
                    React.createElement('td', null, t._type),
                    React.createElement('td', null,
                      React.createElement('select', {
                        className: 'select select-sm',
                        value: t._status,
                        onChange: e => handleMoveTask(t, e.target.value)
                      }, KANBAN_COLS.map(c => React.createElement('option', { key: c.id, value: c.id }, c.label)))
                    ),
                    React.createElement('td', null, t._priority),
                    React.createElement('td', null, t.dueDate ? t.dueDate.split('T')[0] : '—'),
                    React.createElement('td', { style: { textAlign: 'right' } },
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setTaskModal({ ...t, type: t._type, status: t._status, priority: t._priority, dueDate: t.dueDate ? t.dueDate.split('T')[0] : '' }) }, 'Edit'),
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => handleArchiveTask(t) }, t.archived ? 'Restore' : 'Archive'),
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => onDeleteReminder(t.id) }, 'Delete')
                    )
                  ))
                )
              )
              )
            ),
        selectedTaskDetail && React.createElement('div', {
          className: 'card',
          style: {
            position: 'fixed', top: 72, right: 16, bottom: 16, width: isNarrow ? 'calc(100vw - 32px)' : 360,
            zIndex: 9900, padding: 18, overflowY: 'auto', boxShadow: '0 20px 50px rgba(0,0,0,0.22)',
            border: '1px solid var(--border)', display: 'flex', flexDirection: 'column', gap: 12
          }
        },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', borderBottom: '1px solid var(--border)', paddingBottom: 10 } },
            React.createElement('strong', null, selectedTaskDetail._type === 'reminder' ? 'Reminder Details' : 'Task Details'),
            React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-xs', onClick: () => setSelectedTaskDetail(null) }, '✕')
          ),
          React.createElement('h3', { style: { margin: 0, fontSize: '1.05rem' } }, selectedTaskDetail.title),
          React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', fontSize: '0.78rem' } },
            React.createElement('span', { className: 'badge' }, selectedTaskDetail._status),
            React.createElement('span', { className: 'badge' }, selectedTaskDetail._priority),
            selectedTaskDetail.dueDate && React.createElement('span', { className: 'badge' }, `Due: ${selectedTaskDetail.dueDate.split('T')[0]}`)
          ),
          selectedTaskDetail.note && React.createElement('div', { style: { fontSize: '0.86rem', color: 'var(--text-secondary)', whiteSpace: 'pre-wrap', lineHeight: 1.5 } }, selectedTaskDetail.note),
          React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 'auto', paddingTop: 12, borderTop: '1px solid var(--border)' } },
            React.createElement('button', {
              className: 'btn btn-primary btn-sm',
              onClick: () => { setTaskModal({ ...selectedTaskDetail, type: selectedTaskDetail._type, status: selectedTaskDetail._status, priority: selectedTaskDetail._priority, dueDate: selectedTaskDetail.dueDate ? selectedTaskDetail.dueDate.split('T')[0] : '' }); setSelectedTaskDetail(null); }
            }, 'Edit'),
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => { handleArchiveTask(selectedTaskDetail); setSelectedTaskDetail(null); } }, selectedTaskDetail.archived ? 'Restore' : 'Archive'),
            React.createElement('button', { className: 'btn btn-outline btn-sm', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => { if (window.confirm('Delete this task?')) { onDeleteReminder(selectedTaskDetail.id); setSelectedTaskDetail(null); } } }, 'Delete')
          )
        )
      ),

      // ── 2. MONEY SECTION ──
      activeSection === 'money' && React.createElement(Fragment, null,
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, marginBottom: 14, flexWrap: 'wrap' } },
          SubTabsComp
            ? React.createElement(SubTabsComp, {
                tabs: [
                  { id: 'overview', label: 'Overview' },
                  { id: 'accounts', label: 'Accounts' },
                  { id: 'transactions', label: 'Transactions' },
                  { id: 'recurring', label: 'Recurring' },
                ],
                activeTab: moneySubTab,
                onChange: setMoneySubTab,
                ariaLabel: 'Money views'
              })
            : React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar' },
                [
                  { id: 'overview', label: 'Overview' },
                  { id: 'accounts', label: 'Accounts' },
                  { id: 'transactions', label: 'Transactions' },
                  { id: 'recurring', label: 'Recurring' },
                ].map(sub => React.createElement('button', {
                  key: sub.id,
                  className: `rcrm-subtab-item btn ${moneySubTab === sub.id ? 'active btn-primary' : 'btn-ghost'}`,
                  onClick: () => setMoneySubTab(sub.id)
                }, sub.label))
              ),
          moneyLoading && React.createElement('span', { style: { fontSize: '0.8rem', color: 'var(--text-muted)' } }, 'Refreshing...')
        ),

        moneySubTab === 'overview' && (() => {
          const overviewTxns = filterOverviewTransactions(transactions, { accountId: overviewAccountId, fromDate: txnFrom, toDate: txnTo });
          const ovIncome = overviewTxns.filter(t => t.type === 'INCOME').reduce((s, t) => s + Number(t.amount || 0), 0);
          const ovExpense = overviewTxns.filter(t => t.type === 'EXPENSE').reduce((s, t) => s + Number(t.amount || 0), 0);
          const ovNet = ovIncome - ovExpense;
          const selectedAcctObj = overviewAccountId ? activeAccounts.find(a => String(a.id) === String(overviewAccountId)) : null;
          const displayBalance = selectedAcctObj ? (selectedAcctObj.calculatedBalance || 0) : (moneySummary?.totalBalance || 0);
          const drillTxns = selectedChartCategory
            ? overviewTxns.filter(t => t.type === selectedChartCategory.type && ((t.category || 'General').trim() || 'General') === selectedChartCategory.category)
            : [];
          return React.createElement(Fragment, null,
            React.createElement('div', { className: 'planner-money-filter-bar' },
              React.createElement('div', { className: 'planner-money-filter-account' },
                React.createElement('select', { className: 'select select-sm', value: overviewAccountId, onChange: e => { setOverviewAccountId(e.target.value); setSelectedChartCategory(null); } },
                  React.createElement('option', { value: '' }, 'All Accounts'),
                  activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, a.name))
                )
              ),
              React.createElement('div', { className: 'planner-money-filter-date' },
                React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'From:'),
                React.createElement('input', { className: 'input input-sm', type: 'date', value: txnFrom, onChange: e => setTxnFrom(e.target.value) })
              ),
              React.createElement('div', { className: 'planner-money-filter-date' },
                React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'To:'),
                React.createElement('input', { className: 'input input-sm', type: 'date', value: txnTo, onChange: e => setTxnTo(e.target.value) })
              ),
              (overviewAccountId || txnFrom || txnTo || selectedChartCategory) && React.createElement('button', {
                className: 'btn btn-ghost btn-sm',
                style: { height: 32, fontSize: '0.78rem', padding: '0 8px' },
                onClick: () => { setOverviewAccountId(''); setTxnFrom(''); setTxnTo(''); setSelectedChartCategory(null); }
              }, '✕ Reset')
            ),
            React.createElement('div', { className: 'planner-money-kpi-bar' },
              React.createElement('div', { className: 'rcrm-kpi-card' },
                React.createElement('div', { className: 'rcrm-kpi-card-label' }, selectedAcctObj ? `${selectedAcctObj.name} Balance` : 'Total Account Balance'),
                React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: 'var(--primary)' } }, BillsoftUtils.formatCurrency(displayBalance)),
                React.createElement('div', { className: 'rcrm-kpi-card-sub' }, selectedAcctObj ? selectedAcctObj.accountType : `${activeAccounts.length} active accounts`)
              ),
              React.createElement('div', { className: 'rcrm-kpi-card' },
                React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Money In'),
                React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: 'var(--status-success, #059669)' } }, BillsoftUtils.formatCurrency(overviewAccountId || txnFrom || txnTo ? ovIncome : (moneySummary?.moneyIn ?? ovIncome))),
                React.createElement('div', { className: 'rcrm-kpi-card-sub' }, 'Income (transfers excluded)')
              ),
              React.createElement('div', { className: 'rcrm-kpi-card' },
                React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Money Out'),
                React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: 'var(--status-error, #dc2626)' } }, BillsoftUtils.formatCurrency(overviewAccountId || txnFrom || txnTo ? ovExpense : (moneySummary?.moneyOut ?? ovExpense))),
                React.createElement('div', { className: 'rcrm-kpi-card-sub' }, 'Expenses (transfers excluded)')
              ),
              React.createElement('div', { className: 'rcrm-kpi-card' },
                React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Net Cashflow'),
                React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: (overviewAccountId || txnFrom || txnTo ? ovNet : (moneySummary?.netCashflow ?? ovNet)) >= 0 ? 'var(--status-success, #059669)' : 'var(--status-error, #dc2626)' } }, BillsoftUtils.formatCurrency(overviewAccountId || txnFrom || txnTo ? ovNet : (moneySummary?.netCashflow ?? ovNet))),
                React.createElement('div', { className: 'rcrm-kpi-card-sub' }, `Inv In: ${BillsoftUtils.formatCurrency(moneySummary?.investmentContributions || 0)} • Out: ${BillsoftUtils.formatCurrency(moneySummary?.investmentWithdrawals || 0)}`)
              )
            ),

            // Category-wise Pie Charts (Income & Expenses side-by-side)
            React.createElement('div', { className: 'planner-money-charts-grid' },
              React.createElement(PlannerCategoryPieChart, {
                title: 'Income by Category',
                transactions: overviewTxns,
                txnType: 'INCOME',
                selectedCategory: selectedChartCategory && selectedChartCategory.type === 'INCOME' ? selectedChartCategory.category : null,
                onSelectCategory: cat => setSelectedChartCategory(cat ? { type: 'INCOME', category: cat } : null)
              }),
              React.createElement(PlannerCategoryPieChart, {
                title: 'Expenses by Category',
                transactions: overviewTxns,
                txnType: 'EXPENSE',
                selectedCategory: selectedChartCategory && selectedChartCategory.type === 'EXPENSE' ? selectedChartCategory.category : null,
                onSelectCategory: cat => setSelectedChartCategory(cat ? { type: 'EXPENSE', category: cat } : null)
              })
            ),

            selectedChartCategory && React.createElement('div', { className: 'card', style: { padding: '10px 14px', marginBottom: 12 } },
              React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 } },
                React.createElement('strong', null, `${selectedChartCategory.type}: ${selectedChartCategory.category} (${drillTxns.length})`),
                React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setSelectedChartCategory(null) }, '✕ Clear')
              ),
              drillTxns.map(t => React.createElement('div', { key: t.id, style: { display: 'flex', justifyContent: 'space-between', padding: '5px 0', borderBottom: '1px solid var(--border-light)', fontSize: '0.82rem' } },
                React.createElement('span', null, `${t.transactionDate} • ${t.title} (${accountNameById[t.accountId] || t.accountId})`),
                React.createElement('strong', null, BillsoftUtils.formatCurrency(t.amount))
              ))
            ),

            // Combined Two-Line Monthly Income vs Expenses Chart (Full Width, responds to account + date filters)
            React.createElement(PlannerMonthlyTrendChart, {
              transactions: overviewTxns,
              monthsCount: chartMonths,
              fromDate: txnFrom,
              toDate: txnTo,
              onChangeMonths: setChartMonths
            }),

            React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(320px, 1fr))', gap: 14 } },
              React.createElement('div', { className: 'card', style: { padding: 16 } },
                React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', marginBottom: 10 } },
                  React.createElement('strong', null, 'Account Balances'),
                  React.createElement('button', { className: 'btn btn-xs btn-outline', onClick: () => setMoneySubTab('accounts') }, 'Manage →')
                ),
                (moneySummary?.accounts || activeAccounts).filter(a => !a.archived).map(a =>
                  React.createElement('div', { key: a.id, style: { display: 'flex', justifyContent: 'space-between', padding: '8px 0', borderBottom: '1px solid var(--border-light)' } },
                    React.createElement('div', null,
                      React.createElement('div', { style: { fontWeight: 600 } }, a.name),
                      React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-muted)' } },
                        a.latestMarketValue != null ? `${a.accountType} • Market: ${BillsoftUtils.formatCurrency(a.latestMarketValue)}` : a.accountType
                      )
                    ),
                    React.createElement('div', { style: { fontWeight: 700 } }, BillsoftUtils.formatCurrency(a.calculatedBalance || 0))
                  )
                )
              ),
              React.createElement('div', { className: 'card', style: { padding: 16 } },
                React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', marginBottom: 10 } },
                  React.createElement('strong', null, 'Recent Transactions'),
                  React.createElement('button', { className: 'btn btn-xs btn-outline', onClick: () => setMoneySubTab('transactions') }, 'All →')
                ),
                overviewTxns.slice(0, 6).length > 0
                  ? overviewTxns.slice(0, 6).map(t => React.createElement('div', { key: t.id, style: { display: 'flex', justifyContent: 'space-between', padding: '7px 0', borderBottom: '1px solid var(--border-light)', fontSize: '0.84rem' } },
                      React.createElement('div', null,
                        React.createElement('div', { style: { fontWeight: 600 } }, t.title),
                        React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-muted)' } }, `${t.transactionDate} • ${t.type}`)
                      ),
                      React.createElement('div', { style: { fontWeight: 700, color: t.type === 'INCOME' ? 'var(--status-success, #059669)' : (t.type === 'EXPENSE' ? 'var(--status-error, #dc2626)' : 'var(--text)') } },
                        `${t.type === 'INCOME' ? '+' : (t.type === 'EXPENSE' ? '-' : '')}${BillsoftUtils.formatCurrency(t.amount)}`
                      )
                    ))
                  : React.createElement('div', { style: { color: 'var(--text-muted)', fontSize: '0.84rem' } }, 'No transactions yet.')
              )
            )
          );
        })(),

        moneySubTab === 'transactions' && React.createElement('div', { className: 'card', style: { padding: 12 } },
          React.createElement('div', { className: 'planner-txn-filter-bar' },
            React.createElement('div', { className: 'planner-txn-filter-row1' },
              React.createElement('input', {
                className: 'input input-sm planner-txn-search',
                placeholder: '🔍 Search description, category, or notes...',
                value: txnSearch,
                onChange: e => setTxnSearch(e.target.value)
              }),
              React.createElement('select', { className: 'select select-sm', value: txnFilterType, onChange: e => setTxnFilterType(e.target.value) },
                React.createElement('option', { value: 'ALL' }, 'All Types'),
                React.createElement('option', { value: 'INCOME' }, 'Income'),
                React.createElement('option', { value: 'EXPENSE' }, 'Expense'),
                React.createElement('option', { value: 'TRANSFER' }, 'Transfer')
              ),
              React.createElement('select', { className: 'select select-sm', value: txnFilterAccount, onChange: e => setTxnFilterAccount(e.target.value) },
                React.createElement('option', { value: '' }, 'All Accounts'),
                accounts.map(a => React.createElement('option', { key: a.id, value: a.id }, a.name))
              )
            ),
            React.createElement('div', { className: 'planner-txn-filter-row2' },
              React.createElement('div', { className: 'planner-txn-date-group' },
                React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', fontWeight: 500 } }, 'From:'),
                React.createElement('input', { className: 'input input-sm', type: 'date', value: txnFrom, onChange: e => setTxnFrom(e.target.value) }),
                React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', fontWeight: 500 } }, 'To:'),
                React.createElement('input', { className: 'input input-sm', type: 'date', value: txnTo, onChange: e => setTxnTo(e.target.value) })
              ),
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
                (txnSearch || txnFilterType !== 'ALL' || txnFilterAccount || txnFrom || txnTo) && React.createElement('button', {
                  className: 'btn btn-ghost btn-sm',
                  style: { height: 32, fontSize: '0.78rem', padding: '0 8px' },
                  onClick: () => { setTxnSearch(''); setTxnFilterType('ALL'); setTxnFilterAccount(''); setTxnFrom(''); setTxnTo(''); }
                }, '✕ Clear Filters'),
                React.createElement('button', {
                  className: 'btn btn-outline btn-sm',
                  style: { height: 32, fontSize: '0.8rem' },
                  onClick: handleDownloadMoneyPdf
                }, 'Print Statement')
              )
            )
          ),
          React.createElement('div', { className: 'table-container' },
          React.createElement('table', { className: 'planner-ledger-table', style: { width: '100%' } },
              React.createElement('thead', null, React.createElement('tr', null,
                React.createElement('th', null, 'Date'),
                React.createElement('th', null, 'Type'),
                React.createElement('th', null, 'Description'),
                React.createElement('th', null, 'Account'),
                React.createElement('th', { style: { textAlign: 'right' } }, 'Amount'),
                React.createElement('th', { style: { textAlign: 'right' } }, 'Actions')
              )),
              React.createElement('tbody', null,
                filteredTransactions.map(t => {
                  const acctStr = t.type === 'TRANSFER'
                    ? `${accountNameById[t.accountId] || t.accountId} → ${accountNameById[t.transferAccountId] || t.transferAccountId}`
                    : (accountNameById[t.accountId] || t.accountId);
                  return React.createElement('tr', { key: t.id },
                    React.createElement('td', null, t.transactionDate),
                    React.createElement('td', null, React.createElement('span', { className: 'badge' }, t.type)),
                    React.createElement('td', null, React.createElement('strong', null, t.title), t.category && React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-muted)' } }, t.category)),
                    React.createElement('td', null, acctStr),
                    React.createElement('td', { style: { textAlign: 'right', fontWeight: 700, color: t.type === 'INCOME' ? '#059669' : (t.type === 'EXPENSE' ? '#dc2626' : 'var(--text)') } },
                      `${t.type === 'INCOME' ? '+' : (t.type === 'EXPENSE' ? '-' : '')}${BillsoftUtils.formatCurrency(t.amount)}`
                    ),
                    React.createElement('td', { style: { textAlign: 'right' } },
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => { setTxnFormError(''); setTxnShowNotes(Boolean(t.notes)); setTxnModal({ ...t, _origType: t.type, _origAccountId: t.accountId, _origAmount: t.amount }); } }, 'Edit'),
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: async () => { if (window.confirm(`Delete "${t.title}"?`)) { await API.plannerMoney.deleteTransaction(t.id); loadMoneyData(); } } }, 'Delete')
                    )
                  );
                })
              )
            )
          )
        ),

        moneySubTab === 'accounts' && React.createElement('div', null,
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', marginBottom: 12, gap: 8, flexWrap: 'wrap' } },
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: () => { setAccountFormError(''); setAccountModal({ name: '', accountType: 'BANK', openingBalance: '0', description: '' }); } }, '+ New Account'),
            React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => setShowArchivedAccounts(v => !v) }, showArchivedAccounts ? 'Hide Archived' : 'Show Archived')
          ),
          accounts.filter(a => showArchivedAccounts || !a.archived).length === 0
            ? React.createElement('div', { className: 'card', style: { padding: 28, textAlign: 'center', color: 'var(--text-muted)' } },
                React.createElement('div', { style: { marginBottom: 10 } }, 'No accounts found. Create a Bank, Cash, or Investment account to start tracking.'),
                React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: () => { setAccountFormError(''); setAccountModal({ name: '', accountType: 'BANK', openingBalance: '0', description: '' }); } }, '+ Create First Account')
              )
            : React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))', gap: 12 } },
                accounts.filter(a => showArchivedAccounts || !a.archived).map(a => {
                  const summaryAcct = (moneySummary?.accounts || []).find(x => x.id === a.id);
                  const isInv = INVESTMENT_TYPES.has(a.accountType);
                  return React.createElement('div', { key: a.id, className: 'card', style: { padding: 14, opacity: a.archived ? 0.68 : 1 } },
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6 } },
                      React.createElement('strong', null, a.name),
                      React.createElement('div', { style: { display: 'flex', gap: 4 } },
                        a.archived && React.createElement('span', { className: 'badge' }, 'ARCHIVED'),
                        React.createElement('span', { className: 'badge' }, a.accountType)
                      )
                    ),
                    React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, margin: '8px 0', color: 'var(--primary)' } }, BillsoftUtils.formatCurrency(a.calculatedBalance || 0)),
                    React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-muted)' } }, `Opening: ${BillsoftUtils.formatCurrency(a.openingBalance || 0)}`),
                    a.description && React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 4 } }, a.description),
                    isInv && React.createElement('div', { style: { fontSize: '0.78rem', marginTop: 4 } },
                      summaryAcct && summaryAcct.latestMarketValue != null
                        ? `Market Valuation: ${BillsoftUtils.formatCurrency(summaryAcct.latestMarketValue)} (${summaryAcct.latestValuationDate})`
                        : 'Market Valuation: Not set'
                    ),
                    React.createElement('div', { style: { display: 'flex', gap: 6, marginTop: 10, flexWrap: 'wrap' } },
                      React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { setTxnFilterAccount(String(a.id)); setMoneySubTab('transactions'); } }, 'History'),
                      !a.archived && React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { setTxnFormError(''); setTxnShowNotes(false); setTxnModal({ type: 'INCOME', title: '', amount: '', category: 'Salary', transactionDate: BillsoftUtils.todayStr(), accountId: a.id, notes: '' }); } }, '+ In'),
                      !a.archived && React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { setTxnFormError(''); setTxnShowNotes(false); setTxnModal({ type: 'EXPENSE', title: '', amount: '', category: 'General', transactionDate: BillsoftUtils.todayStr(), accountId: a.id, notes: '' }); } }, '- Out'),
                      React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { setAccountFormError(''); setAccountModal({ ...a }); } }, 'Edit'),
                      isInv && React.createElement('button', {
                        className: 'btn btn-outline btn-xs',
                        onClick: async () => {
                          const vals = await API.plannerMoney.valuations(a.id).catch(() => []);
                          setValuationHistory(vals || []);
                          setValuationModal({ account: a, marketValue: summaryAcct?.latestMarketValue || '', valuationDate: BillsoftUtils.todayStr(), notes: '' });
                        }
                      }, 'Valuation'),
                      React.createElement('button', {
                        className: 'btn btn-ghost btn-xs',
                        onClick: async () => { await API.plannerMoney.archiveAccount(a.id, !a.archived); loadMoneyData(); }
                      }, a.archived ? 'Restore' : 'Archive')
                    )
                  );
                })
              )
        ),

        moneySubTab === 'recurring' && React.createElement('div', { className: 'card', style: { padding: 16 } },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', marginBottom: 12 } },
            React.createElement('strong', null, 'Recurring Income & Expenses'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: () => setRecurringModal({ title: '', type: 'EXPENSE', amount: '', category: 'General', accountId: activeAccounts[0]?.id || '', frequency: 'MONTHLY', startDate: BillsoftUtils.todayStr(), endDate: '' }) }, '+ New Recurring Rule')
          ),
          React.createElement('div', { className: 'table-container' },
          React.createElement('table', { className: 'planner-ledger-table', style: { width: '100%' } },
            React.createElement('thead', null, React.createElement('tr', null,
              React.createElement('th', null, 'Title'),
              React.createElement('th', null, 'Type'),
              React.createElement('th', null, 'Frequency'),
              React.createElement('th', null, 'Account'),
              React.createElement('th', null, 'Next Run'),
              React.createElement('th', null, 'Last Generated'),
              React.createElement('th', { style: { textAlign: 'right' } }, 'Amount'),
              React.createElement('th', { style: { textAlign: 'right' } }, 'Actions')
            )),
            React.createElement('tbody', null,
              recurringRules.map(r => React.createElement('tr', { key: r.id, style: { opacity: r.paused ? 0.6 : 1 } },
                React.createElement('td', null, React.createElement('strong', null, r.title), r.paused && React.createElement('span', { className: 'badge', style: { marginLeft: 6 } }, 'PAUSED')),
                React.createElement('td', null, r.type),
                React.createElement('td', null, r.frequency),
                React.createElement('td', null, accountNameById[r.accountId] || r.accountId),
                React.createElement('td', null, r.nextRunDate || '—'),
                React.createElement('td', null, r.lastGeneratedDate || 'Never'),
                React.createElement('td', { style: { textAlign: 'right', fontWeight: 700 } }, BillsoftUtils.formatCurrency(r.amount)),
                React.createElement('td', { style: { textAlign: 'right' } },
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { await API.plannerMoney.skipRecurring(r.id); loadMoneyData(); } }, 'Skip'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { await API.plannerMoney.pauseRecurring(r.id, !r.paused); loadMoneyData(); } }, r.paused ? 'Resume' : 'Pause'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setRecurringModal({ ...r }) }, 'Edit'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: async () => { await API.plannerMoney.deleteRecurring(r.id); loadMoneyData(); } }, 'Delete')
                )
              ))
            )
          )
          )
        )
      ),

      // ── 3. GOALS SECTION (Today's Habits, My Goals, Quit Habits) ──
      activeSection === 'goals' && React.createElement(Fragment, null,
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, marginBottom: 14, flexWrap: 'wrap' } },
          SubTabsComp
            ? React.createElement(SubTabsComp, {
                tabs: [
                  { id: 'habits', label: "Today's Habits", badge: habitsList.length },
                  { id: 'goals', label: 'My Goals', badge: myGoalsList.length },
                  { id: 'quit', label: 'Quit Habits', badge: quitHabitsList.length },
                ],
                activeTab: goalsSubTab,
                onChange: setGoalsSubTab,
                ariaLabel: 'Goals views'
              })
            : React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar' },
                [
                  { id: 'habits', label: `Today's Habits (${habitsList.length})` },
                  { id: 'goals', label: `My Goals (${myGoalsList.length})` },
                  { id: 'quit', label: `Quit Habits (${quitHabitsList.length})` },
                ].map(sub => React.createElement('button', {
                  key: sub.id,
                  className: `rcrm-subtab-item btn ${goalsSubTab === sub.id ? 'active btn-primary' : 'btn-ghost'}`,
                  onClick: () => setGoalsSubTab(sub.id)
                }, sub.label))
              ),
          React.createElement('button', {
            className: `btn btn-sm ${showArchivedGoals ? 'btn-primary' : 'btn-outline'}`,
            onClick: () => setShowArchivedGoals(v => !v)
          }, showArchivedGoals ? 'Viewing Archived' : 'Show Archived')
        ),

        // Today's Habits
        goalsSubTab === 'habits' && React.createElement('div', { className: 'card', style: { padding: 16 } },
          habitsList.length === 0 ? React.createElement('div', { style: { color: 'var(--text-muted)' } }, showArchivedGoals ? 'No archived habits.' : 'No habits yet.') :
          React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 12 } },
            habitsList.map(g => {
              const checkedToday = g.lastCheckInDate === BillsoftUtils.todayStr();
              return React.createElement('div', { key: g.id, style: { border: '1px solid var(--border)', borderRadius: 8, padding: 12 } },
                React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                  React.createElement('strong', null, g.title),
                  React.createElement('span', { className: 'badge' }, g.frequency === 'CUSTOM_DAYS' ? (g.daysOfWeek || 'CUSTOM') : (g.frequency || 'DAILY'))
                ),
                React.createElement('div', { style: { margin: '8px 0', fontSize: '0.88rem' } }, `🔥 Streak: ${g.currentStreak || 0}d  •  Best: ${g.longestStreak || 0}d`),
                React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap' } },
                  React.createElement('button', { className: 'btn btn-primary btn-xs', disabled: checkedToday, onClick: () => onCheckInGoal(g.id) }, checkedToday ? '✓ Checked In' : 'Check In'),
                  React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => setBackdateModal({ goal: g, date: BillsoftUtils.todayStr(), notes: '' }) }, 'Backdate'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { try { setGoalTimelineModal(await API.goals.getTimeline(g.id)); } catch (e) { window.showToast && window.showToast('Failed to load history', 'error'); } } }, 'History'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { await API.goals.archive(g.id, !g.archived); onRefreshPlanner && onRefreshPlanner(); } }, g.archived ? 'Restore' : 'Archive'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setGoalModal({ ...g }) }, 'Edit'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => onDeleteGoal(g.id) }, 'Delete')
                )
              );
            })
          )
        ),

        // My Goals
        goalsSubTab === 'goals' && React.createElement('div', { className: 'card', style: { padding: 16 } },
          myGoalsList.length === 0 ? React.createElement('div', { style: { color: 'var(--text-muted)' } }, showArchivedGoals ? 'No archived goals.' : 'No personal goals yet.') :
          React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 12 } },
            myGoalsList.map(g => {
              const pct = g.targetValue > 0 ? Math.min(100, Math.round(((g.currentValue || 0) / g.targetValue) * 100)) : 0;
              return React.createElement('div', { key: g.id, style: { border: '1px solid var(--border)', borderRadius: 8, padding: 12 } },
                React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                  React.createElement('strong', null, g.title),
                  React.createElement('span', { className: 'badge' }, g.status || 'ACTIVE')
                ),
                React.createElement('div', { style: { margin: '6px 0', fontSize: '0.84rem' } }, `${g.currentValue || 0} / ${g.targetValue || 0} ${g.unit || ''} (${pct}%)`),
                React.createElement('div', { style: { height: 6, background: 'var(--bg-hover)', borderRadius: 99, overflow: 'hidden', marginBottom: 8 } },
                  React.createElement('div', { style: { width: `${pct}%`, height: '100%', background: 'var(--primary)' } })
                ),
                React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap' } },
                  React.createElement('button', { className: 'btn btn-primary btn-xs', onClick: () => setProgressModal({ goal: g, delta: 1, notes: '' }) }, '+ Progress'),
                  React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: async () => { await API.goals.pause(g.id, g.status !== 'PAUSED'); onRefreshPlanner && onRefreshPlanner(); } }, g.status === 'PAUSED' ? 'Resume' : 'Pause'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { await API.goals.archive(g.id, !g.archived); onRefreshPlanner && onRefreshPlanner(); } }, g.archived ? 'Restore' : 'Archive'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setGoalModal({ ...g }) }, 'Edit'),
                  React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => onDeleteGoal(g.id) }, 'Delete')
                )
              );
            })
          )
        ),

        // Quit Habits
        goalsSubTab === 'quit' && React.createElement('div', { className: 'card', style: { padding: 16 } },
          quitHabitsList.length === 0 ? React.createElement('div', { style: { color: 'var(--text-muted)' } }, showArchivedGoals ? 'No archived quit habits.' : 'No quit habits yet.') :
          React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 12 } },
            quitHabitsList.map(g => React.createElement('div', { key: g.id, style: { border: '1px solid var(--border)', borderRadius: 8, padding: 12 } },
              React.createElement('strong', null, g.title),
              React.createElement('div', { style: { margin: '8px 0', fontSize: '0.9rem', color: 'var(--status-success, #059669)', fontWeight: 600 } }, `🌿 ${g.currentStreak || 0} days since reset`),
              React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap' } },
                React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => onResetGoal(g.id) }, 'Reset Today'),
                React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => setBackdateModal({ goal: g, date: BillsoftUtils.todayStr(), notes: '', mode: 'relapse' }) }, 'Log Relapse'),
                React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { try { setGoalTimelineModal(await API.goals.getTimeline(g.id)); } catch (e) { window.showToast && window.showToast('Failed to load history', 'error'); } } }, 'History'),
                React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: async () => { await API.goals.archive(g.id, !g.archived); onRefreshPlanner && onRefreshPlanner(); } }, g.archived ? 'Restore' : 'Archive'),
                React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setGoalModal({ ...g }) }, 'Edit'),
                React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => onDeleteGoal(g.id) }, 'Delete')
              )
            ))
          )
        )
      ),

      // ── 4. NOTES SECTION (Desktop 2-Panel Split / Mobile List-to-Detail) ──
      activeSection === 'notes' && (() => {
        const showList = !isNarrow || (!selectedNote && !noteEditing);
        const showDetail = !isNarrow || Boolean(selectedNote || noteEditing);
        return React.createElement('div', {
          style: { display: 'grid', gridTemplateColumns: isNarrow ? '1fr' : 'minmax(260px, 340px) 1fr', gap: 14, alignItems: 'start' }
        },
          showList && React.createElement('div', { className: 'card', style: { padding: 12 } },
          React.createElement('input', {
            className: 'input input-sm w-full',
            placeholder: 'Search notes...',
            value: noteSearch,
            onChange: e => setNoteSearch(e.target.value),
            style: { marginBottom: 8 }
          }),
          React.createElement('div', { style: { display: 'flex', gap: 6, marginBottom: 10 } },
            React.createElement('select', { className: 'select select-sm', style: { flex: 1 }, value: noteTagFilter, onChange: e => setNoteTagFilter(e.target.value) },
              React.createElement('option', { value: '' }, 'All Tags'),
              allNoteTags.map(t => React.createElement('option', { key: t, value: t }, t))
            ),
            React.createElement('select', { className: 'select select-sm', value: noteSort, onChange: e => setNoteSort(e.target.value) },
              React.createElement('option', { value: 'updated' }, 'Recent'),
              React.createElement('option', { value: 'title' }, 'A–Z')
            )
          ),
          filteredNotes.map(n => {
            const active = selectedNote && selectedNote.id === n.id && !noteEditing;
            return React.createElement('div', {
              key: n.id,
              onClick: () => { setSelectedNoteId(n.id); setNoteEditing(false); setNoteDraft(null); },
              style: {
                padding: '10px 12px',
                borderRadius: 8,
                cursor: 'pointer',
                marginBottom: 6,
                background: active ? 'var(--bg-hover)' : 'transparent',
                border: active ? '1px solid var(--primary)' : '1px solid var(--border-light)'
              }
            },
              React.createElement('div', { style: { fontWeight: 600, fontSize: '0.9rem' } }, n.title),
              React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 2, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } }, (n.content || '').slice(0, 80)),
              n.tags && React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--primary)', marginTop: 4 } }, n.tags)
            );
          }),
          filteredNotes.length === 0 && React.createElement('div', { style: { padding: 20, textAlign: 'center', color: 'var(--text-muted)' } }, 'No notes found.')
        ),

        showDetail && React.createElement('div', { className: 'card', style: { padding: 18, minHeight: 360 } },
          isNarrow && React.createElement('button', {
            className: 'btn btn-ghost btn-xs',
            style: { marginBottom: 10 },
            onClick: () => { setSelectedNoteId(null); setNoteEditing(false); setNoteDraft(null); }
          }, '← Back to Notes'),
          noteEditing && noteDraft
            ? React.createElement(Fragment, null,
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: 'Note title...',
                  value: noteDraft.title,
                  onChange: e => setNoteDraft({ ...noteDraft, title: e.target.value }),
                  style: { marginBottom: 10, fontWeight: 700 }
                }),
                React.createElement('input', {
                  className: 'input input-sm w-full',
                  placeholder: 'Tags (comma-separated)',
                  value: noteDraft.tags || '',
                  onChange: e => setNoteDraft({ ...noteDraft, tags: e.target.value }),
                  style: { marginBottom: 10 }
                }),
                React.createElement('textarea', {
                  className: 'input w-full',
                  rows: 12,
                  placeholder: 'Supports # headings, **bold**, - lists, - [ ] checklists, `code`...',
                  value: noteDraft.content || '',
                  onChange: e => setNoteDraft({ ...noteDraft, content: e.target.value }),
                  style: { marginBottom: 12, fontFamily: 'monospace' }
                }),
                React.createElement('div', { style: { display: 'flex', gap: 8 } },
                  React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveNote }, 'Save Note'),
                  React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => { setNoteEditing(false); setNoteDraft(null); } }, 'Cancel')
                )
              )
            : selectedNote
              ? React.createElement(Fragment, null,
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', borderBottom: '1px solid var(--border)', paddingBottom: 10, marginBottom: 14 } },
                    React.createElement('div', null,
                      React.createElement('h2', { style: { margin: 0, fontSize: '1.2rem' } }, selectedNote.title),
                      selectedNote.tags && React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--primary)', marginTop: 4 } }, selectedNote.tags)
                    ),
                    React.createElement('div', { style: { display: 'flex', gap: 6 } },
                      React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { navigator.clipboard.writeText(selectedNote.content || ''); window.showToast && window.showToast('Copied', 'success'); } }, 'Copy'),
                      React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => { setNoteEditing(true); setNoteDraft({ ...selectedNote }); } }, 'Edit'),
                      React.createElement('button', { className: 'btn btn-outline btn-xs', style: { color: 'var(--status-error, #dc2626)' }, onClick: () => onDeleteNote(selectedNote.id) }, 'Delete')
                    )
                  ),
                  React.createElement('div', null, renderFormattedNote(selectedNote.content))
                )
              : React.createElement('div', { style: { textAlign: 'center', padding: 40, color: 'var(--text-muted)' } }, 'Select a note or click "+ New Note".')
        )
        );
      })(),

      // ── MODALS ──
      taskModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setTaskModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 480 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, taskModal.id ? 'Edit Item' : (taskModal.type === 'reminder' ? 'New Reminder' : 'New Task')),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setTaskModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', placeholder: 'Title *', value: taskModal.title, onChange: e => setTaskModal({ ...taskModal, title: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('textarea', { className: 'input w-full', rows: 3, placeholder: 'Description / Notes', value: taskModal.note || '', onChange: e => setTaskModal({ ...taskModal, note: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8, marginBottom: 10 } },
              React.createElement('select', { className: 'select w-full', value: taskModal.status, onChange: e => setTaskModal({ ...taskModal, status: e.target.value }) },
                KANBAN_COLS.map(c => React.createElement('option', { key: c.id, value: c.id }, c.label))
              ),
              React.createElement('select', { className: 'select w-full', value: taskModal.priority, onChange: e => setTaskModal({ ...taskModal, priority: e.target.value }) },
                PRIORITIES.map(p => React.createElement('option', { key: p, value: p }, p))
              )
            ),
            React.createElement('input', { className: 'input w-full', type: 'date', value: taskModal.dueDate || '', onChange: e => setTaskModal({ ...taskModal, dueDate: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('select', { className: 'select w-full', value: taskModal.customerId || '', onChange: e => setTaskModal({ ...taskModal, customerId: e.target.value }), style: { marginBottom: 8 } },
              React.createElement('option', { value: '' }, 'No Customer Linked (Optional)'),
              effectiveCustomers.map(c => React.createElement('option', { key: c.id, value: c.id }, c.name || c.customerName || `Customer #${c.id}`))
            ),
            (taskModal.createdAt || taskModal.updatedAt) && React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-muted)' } },
              (taskModal.createdAt ? `Created: ${String(taskModal.createdAt).replace('T', ' ').slice(0, 16)}` : '') +
              (taskModal.updatedAt ? `  •  Updated: ${String(taskModal.updatedAt).replace('T', ' ').slice(0, 16)}` : '')
            )
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setTaskModal(null) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveTask }, 'Save')
          )
        )
      ),

      accountModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setAccountModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 460 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, accountModal.id ? 'Edit Account' : 'New Account'),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setAccountModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            accountFormError && React.createElement('div', { style: { marginBottom: 10, padding: '8px 10px', borderRadius: 8, background: '#fef2f2', color: '#b91c1c', fontSize: '0.82rem', fontWeight: 600 } }, accountFormError),
            React.createElement('input', { className: 'input w-full', placeholder: 'Account Name *', value: accountModal.name, onChange: e => { setAccountFormError(''); setAccountModal({ ...accountModal, name: e.target.value }); }, style: { marginBottom: 10 } }),
            React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8, marginBottom: 10 } },
              React.createElement('select', { className: 'select w-full', value: accountModal.accountType, onChange: e => setAccountModal({ ...accountModal, accountType: e.target.value }) },
                ACCOUNT_TYPES.map(t => React.createElement('option', { key: t.id, value: t.id }, t.label))
              ),
              React.createElement('input', { className: 'input w-full', type: 'number', step: '0.01', placeholder: 'Opening Balance', value: accountModal.openingBalance, onChange: e => { setAccountFormError(''); setAccountModal({ ...accountModal, openingBalance: e.target.value }); } })
            ),
            React.createElement('input', { className: 'input w-full', placeholder: 'Description (optional)', value: accountModal.description || '', onChange: e => setAccountModal({ ...accountModal, description: e.target.value }) })
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setAccountModal(null) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveAccount }, 'Save')
          )
        )
      ),

      valuationModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setValuationModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 460 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, `Market Valuation — ${valuationModal.account.name}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setValuationModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', type: 'number', step: '0.01', placeholder: 'Current Market Value (₹)', value: valuationModal.marketValue, onChange: e => setValuationModal({ ...valuationModal, marketValue: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', type: 'date', value: valuationModal.valuationDate, onChange: e => setValuationModal({ ...valuationModal, valuationDate: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Notes', value: valuationModal.notes, onChange: e => setValuationModal({ ...valuationModal, notes: e.target.value }), style: { marginBottom: 10 } }),
            valuationHistory.length > 0 && React.createElement('div', { style: { maxHeight: 120, overflowY: 'auto', fontSize: '0.78rem' } },
              valuationHistory.map(v => React.createElement('div', { key: v.id }, `${v.valuationDate}: ${BillsoftUtils.formatCurrency(v.marketValue)}`))
            )
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setValuationModal(null) }, 'Cancel'),
            React.createElement('button', {
              className: 'btn btn-primary btn-sm',
              onClick: async () => {
                await API.plannerMoney.recordValuation(valuationModal.account.id, {
                  marketValue: Number(valuationModal.marketValue),
                  valuationDate: valuationModal.valuationDate,
                  notes: valuationModal.notes,
                });
                setValuationModal(null);
                loadMoneyData();
              }
            }, 'Save Valuation')
          )
        )
      ),

      txnModal && (() => {
        const isTransfer = txnModal.type === 'TRANSFER';
        const isIncome = txnModal.type === 'INCOME';
        const effectiveAcctId = txnModal.accountId || activeAccounts[0]?.id || '';
        const sourceAcct = accounts.find(a => String(a.id) === String(effectiveAcctId)) || null;
        const editRestore = (txnModal.id && txnModal._origType === 'TRANSFER' && String(txnModal._origAccountId) === String(effectiveAcctId))
          ? Number(txnModal._origAmount || 0)
          : 0;
        const sourceAvailable = sourceAcct ? (Number(sourceAcct.calculatedBalance || 0) + editRestore) : 0;
        const enteredAmt = Number(txnModal.amount);
        const transferInsufficient = isTransfer && sourceAcct && Number.isFinite(enteredAmt) && enteredAmt > sourceAvailable;
        const transferSameAccount = isTransfer && txnModal.transferAccountId && String(txnModal.transferAccountId) === String(effectiveAcctId);

        const activeCatsForType = (moneyCategories || []).filter(c => c.type === txnModal.type && !c.archived);
        const catNames = activeCatsForType.map(c => c.name);
        if (txnModal.category && !isTransfer && !catNames.some(n => n.toLowerCase() === String(txnModal.category).toLowerCase())) {
          catNames.push(txnModal.category);
        }

        const handleCreateInlineCategory = async () => {
          const name = (inlineCategoryDraft || '').trim();
          if (!name) { setCategoryFormError('Category name is required'); return; }
          try {
            const created = await API.plannerMoney.createCategory({ type: txnModal.type, name });
            setMoneyCategories(prev => [...prev, created]);
            setTxnModal({ ...txnModal, category: created.name });
            setInlineCategoryDraft(null);
            setCategoryFormError('');
            window.showToast && window.showToast(`Category "${created.name}" created`, 'success');
          } catch (err) {
            setCategoryFormError((err && err.message) || 'Failed to create category');
          }
        };

        return React.createElement('div', { className: 'modal-overlay', onClick: () => setTxnModal(null) },
          React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 520 } },
            React.createElement('div', { className: 'modal-header' },
              React.createElement('h3', { className: 'modal-title' }, `${txnModal.id ? 'Edit' : 'New'} ${isIncome ? 'Income' : (isTransfer ? 'Transfer' : 'Expense')}`),
              React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setTxnModal(null) }, '✕')
            ),
            React.createElement('div', { className: 'modal-body' },
              React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar', style: { marginBottom: 12, display: 'grid', gridTemplateColumns: '1fr 1fr 1fr' } },
                ['INCOME', 'EXPENSE', 'TRANSFER'].map(tt => React.createElement('button', {
                  key: tt,
                  type: 'button',
                  className: `rcrm-subtab-item btn ${txnModal.type === tt ? 'active btn-primary' : 'btn-ghost'}`,
                  onClick: () => {
                    setTxnFormError('');
                    setInlineCategoryDraft(null);
                    const defCat = tt === 'INCOME' ? 'Salary' : (tt === 'TRANSFER' ? 'Transfer' : 'General');
                    setTxnModal({ ...txnModal, type: tt, category: defCat, title: tt === 'TRANSFER' && !txnModal.title ? 'Transfer' : txnModal.title });
                  }
                }, tt))
              ),
              txnFormError && React.createElement('div', { style: { marginBottom: 10, padding: '8px 10px', borderRadius: 8, background: '#fef2f2', color: '#b91c1c', fontSize: '0.82rem', fontWeight: 600 } }, txnFormError),
              activeAccounts.length === 0 && React.createElement('div', { style: { marginBottom: 10, padding: '8px 10px', borderRadius: 8, background: '#fffbeb', color: '#92400e', fontSize: '0.82rem', display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 } },
                React.createElement('span', null, 'No active account found.'),
                React.createElement('button', { type: 'button', className: 'btn btn-primary btn-xs', onClick: () => { setTxnModal(null); setAccountFormError(''); setAccountModal({ name: 'Cash', accountType: 'CASH', openingBalance: '0', description: '' }); } }, '+ Create Account')
              ),
              React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10, marginBottom: 10 } },
                React.createElement('div', { className: 'planner-form-field' },
                  React.createElement('label', { className: 'planner-form-label' }, 'Amount (₹) *'),
                  React.createElement('input', {
                    className: 'input w-full',
                    type: 'number',
                    step: '0.01',
                    min: '0.01',
                    placeholder: '0.00',
                    value: txnModal.amount,
                    onChange: e => { setTxnFormError(''); setTxnModal({ ...txnModal, amount: e.target.value }); }
                  })
                ),
                React.createElement('div', { className: 'planner-form-field' },
                  React.createElement('label', { className: 'planner-form-label' }, 'Date *'),
                  React.createElement('input', {
                    className: 'input w-full',
                    type: 'date',
                    value: txnModal.transactionDate || '',
                    onChange: e => setTxnModal({ ...txnModal, transactionDate: e.target.value })
                  })
                )
              ),
              React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10, marginBottom: 10 } },
                React.createElement('div', { className: 'planner-form-field' },
                  React.createElement('label', { className: 'planner-form-label' },
                    isIncome ? 'Received Into *' : (isTransfer ? 'Transfer From *' : 'Paid From *')
                  ),
                  React.createElement('select', {
                    className: 'select w-full',
                    value: effectiveAcctId,
                    onChange: e => { setTxnFormError(''); setTxnModal({ ...txnModal, accountId: e.target.value }); }
                  },
                    React.createElement('option', { value: '' }, 'Select Account'),
                    activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, `${a.name} (${BillsoftUtils.formatCurrency(a.calculatedBalance || 0)})`))
                  ),
                  isTransfer && sourceAcct && React.createElement('div', {
                    style: { fontSize: '0.73rem', fontWeight: 600, color: transferInsufficient ? '#dc2626' : 'var(--text-secondary)' }
                  }, `Available: ${BillsoftUtils.formatCurrency(sourceAvailable)}`)
                ),
                isTransfer
                  ? React.createElement('div', { className: 'planner-form-field' },
                      React.createElement('label', { className: 'planner-form-label' }, 'Transfer To *'),
                      React.createElement('select', {
                        className: 'select w-full',
                        value: txnModal.transferAccountId || '',
                        onChange: e => { setTxnFormError(''); setTxnModal({ ...txnModal, transferAccountId: e.target.value }); }
                      },
                        React.createElement('option', { value: '' }, 'Select Destination'),
                        activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, `${a.name} (${BillsoftUtils.formatCurrency(a.calculatedBalance || 0)})`))
                      ),
                      transferSameAccount && React.createElement('div', { style: { fontSize: '0.73rem', fontWeight: 600, color: '#dc2626' } }, 'Choose a different destination account')
                    )
                  : React.createElement('div', { className: 'planner-form-field' },
                      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
                        React.createElement('label', { className: 'planner-form-label' }, isIncome ? 'Income Category *' : 'Expense Category *'),
                        React.createElement('div', { style: { display: 'flex', gap: 6 } },
                          React.createElement('button', {
                            type: 'button',
                            className: 'btn btn-ghost btn-xs',
                            style: { padding: '0 4px', height: 18, fontSize: '0.72rem' },
                            onClick: () => { setCategoryFormError(''); setInlineCategoryDraft(inlineCategoryDraft == null ? '' : null); }
                          }, inlineCategoryDraft == null ? '+ New' : 'Cancel'),
                          React.createElement('button', {
                            type: 'button',
                            className: 'btn btn-ghost btn-xs',
                            style: { padding: '0 4px', height: 18, fontSize: '0.72rem' },
                            onClick: () => { setCategoryFormError(''); setCategoryModal({ type: txnModal.type, newName: '', editingId: null, editingName: '' }); }
                          }, 'Manage')
                        )
                      ),
                      React.createElement('select', {
                        className: 'select w-full',
                        value: txnModal.category || catNames[0] || (isIncome ? 'Salary' : 'General'),
                        onChange: e => setTxnModal({ ...txnModal, category: e.target.value })
                      },
                        catNames.map(c => React.createElement('option', { key: c, value: c }, c))
                      ),
                      inlineCategoryDraft !== null && React.createElement('div', { style: { display: 'flex', gap: 6, marginTop: 4 } },
                        React.createElement('input', {
                          className: 'input input-sm w-full',
                          placeholder: `New ${txnModal.type.toLowerCase()} category`,
                          value: inlineCategoryDraft,
                          onChange: e => { setCategoryFormError(''); setInlineCategoryDraft(e.target.value); }
                        }),
                        React.createElement('button', { type: 'button', className: 'btn btn-primary btn-xs', onClick: handleCreateInlineCategory }, 'Add')
                      ),
                      categoryFormError && inlineCategoryDraft !== null && React.createElement('div', { style: { fontSize: '0.72rem', color: '#dc2626' } }, categoryFormError)
                    )
              ),
              transferInsufficient && React.createElement('div', { style: { marginBottom: 8, padding: '6px 10px', borderRadius: 6, background: '#fef2f2', color: '#b91c1c', fontSize: '0.78rem', fontWeight: 600 } },
                `Transfer amount (${BillsoftUtils.formatCurrency(enteredAmt)}) exceeds available balance (${BillsoftUtils.formatCurrency(sourceAvailable)}).`
              ),
              React.createElement('div', { className: 'planner-form-field', style: { marginBottom: 8 } },
                React.createElement('label', { className: 'planner-form-label' }, 'Description / Title *'),
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: isIncome ? 'e.g. Monthly Salary' : (isTransfer ? 'e.g. Bank to Cash' : 'e.g. Office Supplies'),
                  value: txnModal.title || '',
                  onChange: e => { setTxnFormError(''); setTxnModal({ ...txnModal, title: e.target.value }); }
                })
              ),
              !txnShowNotes && !txnModal.notes
                ? React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-xs', onClick: () => setTxnShowNotes(true) }, '+ Add Optional Notes')
                : React.createElement('div', { className: 'planner-form-field' },
                    React.createElement('label', { className: 'planner-form-label' }, 'Notes (Optional)'),
                    React.createElement('input', { className: 'input w-full', placeholder: 'Additional details...', value: txnModal.notes || '', onChange: e => setTxnModal({ ...txnModal, notes: e.target.value }) })
                  )
            ),
            React.createElement('div', { className: 'modal-footer' },
              React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setTxnModal(null) }, 'Cancel'),
              React.createElement('button', {
                className: 'btn btn-primary btn-sm',
                disabled: transferInsufficient || transferSameAccount,
                onClick: handleSaveTransaction
              }, 'Save')
            )
          )
        );
      })(),

      categoryModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setCategoryModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 480 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, 'Manage Money Categories'),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setCategoryModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar', style: { marginBottom: 10, display: 'grid', gridTemplateColumns: '1fr 1fr' } },
              ['INCOME', 'EXPENSE'].map(ct => React.createElement('button', {
                key: ct,
                type: 'button',
                className: `rcrm-subtab-item btn ${categoryModal.type === ct ? 'active btn-primary' : 'btn-ghost'}`,
                onClick: () => { setCategoryFormError(''); setCategoryModal({ ...categoryModal, type: ct, editingId: null, editingName: '' }); }
              }, `${ct === 'INCOME' ? 'Income' : 'Expense'} Categories`))
            ),
            categoryFormError && React.createElement('div', { style: { marginBottom: 8, padding: '6px 10px', borderRadius: 6, background: '#fef2f2', color: '#b91c1c', fontSize: '0.78rem', fontWeight: 600 } }, categoryFormError),
            React.createElement('div', { style: { display: 'flex', gap: 6, marginBottom: 10 } },
              React.createElement('input', {
                className: 'input input-sm w-full',
                placeholder: `Add new ${categoryModal.type.toLowerCase()} category...`,
                value: categoryModal.newName || '',
                onChange: e => { setCategoryFormError(''); setCategoryModal({ ...categoryModal, newName: e.target.value }); }
              }),
              React.createElement('button', {
                type: 'button',
                className: 'btn btn-primary btn-sm',
                onClick: async () => {
                  try {
                    const created = await API.plannerMoney.createCategory({ type: categoryModal.type, name: categoryModal.newName });
                    setMoneyCategories(prev => [...prev, created]);
                    setCategoryModal({ ...categoryModal, newName: '' });
                    setCategoryFormError('');
                  } catch (err) {
                    setCategoryFormError((err && err.message) || 'Failed to create category');
                  }
                }
              }, '+ Add')
            ),
            React.createElement('div', { style: { maxHeight: 260, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 } },
              (moneyCategories || []).filter(c => c.type === categoryModal.type).map(cat => React.createElement('div', {
                key: cat.id,
                style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, padding: '6px 8px', border: '1px solid var(--border-light)', borderRadius: 6 }
              },
                categoryModal.editingId === cat.id
                  ? React.createElement('div', { style: { display: 'flex', gap: 6, flex: 1 } },
                      React.createElement('input', {
                        className: 'input input-sm w-full',
                        value: categoryModal.editingName || '',
                        onChange: e => setCategoryModal({ ...categoryModal, editingName: e.target.value })
                      }),
                      React.createElement('button', {
                        type: 'button',
                        className: 'btn btn-primary btn-xs',
                        onClick: async () => {
                          try {
                            const updated = await API.plannerMoney.renameCategory(cat.id, categoryModal.editingName);
                            setMoneyCategories(prev => prev.map(x => x.id === cat.id ? updated : x));
                            setCategoryModal({ ...categoryModal, editingId: null, editingName: '' });
                            await loadMoneyData();
                          } catch (err) {
                            setCategoryFormError((err && err.message) || 'Rename failed');
                          }
                        }
                      }, 'Save'),
                      React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-xs', onClick: () => setCategoryModal({ ...categoryModal, editingId: null, editingName: '' }) }, 'Cancel')
                    )
                  : React.createElement(Fragment, null,
                      React.createElement('span', { style: { fontSize: '0.84rem', fontWeight: 500, opacity: cat.archived ? 0.55 : 1 } },
                        cat.name,
                        cat.archived && React.createElement('span', { className: 'badge', style: { marginLeft: 6, fontSize: '0.68rem' } }, 'Archived')
                      ),
                      React.createElement('div', { style: { display: 'flex', gap: 4 } },
                        React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-xs', onClick: () => setCategoryModal({ ...categoryModal, editingId: cat.id, editingName: cat.name }) }, 'Rename'),
                        React.createElement('button', {
                          type: 'button',
                          className: 'btn btn-ghost btn-xs',
                          onClick: async () => {
                            const updated = await API.plannerMoney.archiveCategory(cat.id, !cat.archived);
                            setMoneyCategories(prev => prev.map(x => x.id === cat.id ? updated : x));
                          }
                        }, cat.archived ? 'Restore' : 'Archive')
                      )
                    )
              ))
            )
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setCategoryModal(null) }, 'Close')
          )
        )
      ),

      recurringModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setRecurringModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 460 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, recurringModal.id ? 'Edit Recurring Rule' : 'New Recurring Rule'),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setRecurringModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', placeholder: 'Title *', value: recurringModal.title, onChange: e => setRecurringModal({ ...recurringModal, title: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8, marginBottom: 10 } },
              React.createElement('select', { className: 'select w-full', value: recurringModal.type, onChange: e => setRecurringModal({ ...recurringModal, type: e.target.value }) },
                React.createElement('option', { value: 'EXPENSE' }, 'EXPENSE'),
                React.createElement('option', { value: 'INCOME' }, 'INCOME')
              ),
              React.createElement('select', { className: 'select w-full', value: recurringModal.frequency, onChange: e => setRecurringModal({ ...recurringModal, frequency: e.target.value }) },
                ['DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'].map(f => React.createElement('option', { key: f, value: f }, f))
              )
            ),
            React.createElement('input', { className: 'input w-full', type: 'number', step: '0.01', placeholder: 'Amount (₹) *', value: recurringModal.amount, onChange: e => setRecurringModal({ ...recurringModal, amount: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('select', { className: 'select w-full', value: recurringModal.accountId, onChange: e => setRecurringModal({ ...recurringModal, accountId: e.target.value }), style: { marginBottom: 10 } },
              React.createElement('option', { value: '' }, 'Account *'),
              activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, a.name))
            ),
            React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 } },
              React.createElement('input', { className: 'input w-full', type: 'date', value: recurringModal.startDate || '', onChange: e => setRecurringModal({ ...recurringModal, startDate: e.target.value }) }),
              React.createElement('input', { className: 'input w-full', type: 'date', value: recurringModal.endDate || '', onChange: e => setRecurringModal({ ...recurringModal, endDate: e.target.value }) })
            )
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setRecurringModal(null) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveRecurring }, 'Save')
          )
        )
      ),

      goalModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setGoalModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 460 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, goalModal.id ? 'Edit Goal / Habit' : `New ${goalModal.goalType}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setGoalModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', placeholder: 'Title *', value: goalModal.title, onChange: e => setGoalModal({ ...goalModal, title: e.target.value }), style: { marginBottom: 10 } }),
            goalModal.goalType === 'GOAL' && React.createElement('div', { style: { display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8, marginBottom: 10 } },
              React.createElement('input', { className: 'input w-full', type: 'number', placeholder: 'Target', value: goalModal.targetValue, onChange: e => setGoalModal({ ...goalModal, targetValue: e.target.value }) }),
              React.createElement('input', { className: 'input w-full', placeholder: 'Unit (books, hrs)', value: goalModal.unit || '', onChange: e => setGoalModal({ ...goalModal, unit: e.target.value }) })
            ),
            goalModal.goalType === 'HABIT' && React.createElement(Fragment, null,
              React.createElement('select', { className: 'select w-full', value: goalModal.frequency || 'DAILY', onChange: e => setGoalModal({ ...goalModal, frequency: e.target.value }), style: { marginBottom: 10 } },
                React.createElement('option', { value: 'DAILY' }, 'Daily'),
                React.createElement('option', { value: 'WEEKDAYS' }, 'Weekdays (Mon–Fri)'),
                React.createElement('option', { value: 'CUSTOM_DAYS' }, 'Custom Days')
              ),
              goalModal.frequency === 'CUSTOM_DAYS' && React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 10 } },
                WEEKDAYS.map(d => {
                  const selected = (goalModal.daysOfWeek || '').split(',').includes(d);
                  return React.createElement('button', {
                    key: d,
                    type: 'button',
                    className: `btn btn-xs ${selected ? 'btn-primary' : 'btn-outline'}`,
                    onClick: () => {
                      const cur = new Set((goalModal.daysOfWeek || '').split(',').filter(Boolean));
                      if (cur.has(d)) cur.delete(d); else cur.add(d);
                      setGoalModal({ ...goalModal, daysOfWeek: Array.from(cur).join(',') });
                    }
                  }, d);
                })
              )
            ),
            React.createElement('input', { className: 'input w-full', type: 'date', value: goalModal.targetDate || '', onChange: e => setGoalModal({ ...goalModal, targetDate: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Notes (optional)', value: goalModal.notes || '', onChange: e => setGoalModal({ ...goalModal, notes: e.target.value }) })
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setGoalModal(null) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveGoal }, 'Save')
          )
        )
      ),

      backdateModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setBackdateModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 400 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, `${backdateModal.mode === 'relapse' ? 'Log Relapse' : 'Backdate Check-in'} — ${backdateModal.goal.title}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setBackdateModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', type: 'date', max: BillsoftUtils.todayStr(), value: backdateModal.date, onChange: e => setBackdateModal({ ...backdateModal, date: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Notes (optional)', value: backdateModal.notes, onChange: e => setBackdateModal({ ...backdateModal, notes: e.target.value }) })
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setBackdateModal(null) }, 'Cancel'),
            React.createElement('button', {
              className: 'btn btn-primary btn-sm',
              onClick: async () => {
                if (backdateModal.mode === 'relapse') {
                  await API.goals.reset(backdateModal.goal.id, { date: backdateModal.date, notes: backdateModal.notes });
                } else {
                  await API.goals.checkIn(backdateModal.goal.id, { date: backdateModal.date, notes: backdateModal.notes });
                }
                setBackdateModal(null);
                onRefreshPlanner && onRefreshPlanner();
              }
            }, backdateModal.mode === 'relapse' ? 'Save Relapse' : 'Save Check-in')
          )
        )
      ),

      progressModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setProgressModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 400 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, `Update Progress — ${progressModal.goal.title}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setProgressModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', type: 'number', step: 'any', value: progressModal.delta, onChange: e => setProgressModal({ ...progressModal, delta: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Notes', value: progressModal.notes, onChange: e => setProgressModal({ ...progressModal, notes: e.target.value }) })
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setProgressModal(null) }, 'Cancel'),
            React.createElement('button', {
              className: 'btn btn-primary btn-sm',
              onClick: async () => {
                await onIncrementGoal(progressModal.goal.id, { delta: Number(progressModal.delta), notes: progressModal.notes });
                setProgressModal(null);
              }
            }, 'Save')
          )
        )
      ),

      goalTimelineModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setGoalTimelineModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 480 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, `History — ${goalTimelineModal.title}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setGoalTimelineModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('div', { style: { maxHeight: 260, overflowY: 'auto' } },
              (goalTimelineModal.logs || []).map(l => React.createElement('div', { key: l.id, style: { padding: '6px 0', borderBottom: '1px solid var(--border-light)', fontSize: '0.84rem' } },
                `${l.logDate} • ${l.actionType} • ${l.notes || ''}`
              ))
            )
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setGoalTimelineModal(null) }, 'Close')
          )
        )
      )
      )
    );
  }

  window.PlannerPage = PlannerPage;
  window.PlannerWorkspaceHelpers = {
    filterOverviewTransactions,
    aggregateCategoryBreakdown,
    aggregateMonthlyIncomeExpense,
    normalizeTaskStatus,
    reorderKanbanColumn
  };
})();
