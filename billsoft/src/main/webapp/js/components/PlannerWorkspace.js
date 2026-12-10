(function () {
  const { useState, useEffect, useMemo, Fragment } = React;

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

  function normalizeTaskStatus(s, completed) {
    if (completed) return 'DONE';
    const up = (s || 'TO_DO').toUpperCase();
    if (up === 'TODO') return 'TO_DO';
    return KANBAN_COLS.some(c => c.id === up) ? up : 'TO_DO';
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
    const [moneySummary, setMoneySummary] = useState(null);
    const [moneyLoading, setMoneyLoading] = useState(false);
    const [showArchivedAccounts, setShowArchivedAccounts] = useState(false);
    const [txnFilterType, setTxnFilterType] = useState(initial && initial.txnFilter ? initial.txnFilter : 'ALL');
    const [txnFilterAccount, setTxnFilterAccount] = useState('');
    const [txnFrom, setTxnFrom] = useState('');
    const [txnTo, setTxnTo] = useState('');
    const [txnSearch, setTxnSearch] = useState('');
    const [accountModal, setAccountModal] = useState(null);
    const [valuationModal, setValuationModal] = useState(null);
    const [valuationHistory, setValuationHistory] = useState([]);
    const [txnModal, setTxnModal] = useState(null);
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
        const [accts, txns, recs, sum] = await Promise.all([
          API.plannerMoney.accounts(true).catch(() => []),
          API.plannerMoney.transactions({ from: txnFrom || undefined, to: txnTo || undefined }).catch(() => []),
          API.plannerMoney.recurring().catch(() => []),
          API.plannerMoney.summary({ from: txnFrom || undefined, to: txnTo || undefined }).catch(() => null),
        ]);
        setAccounts(Array.isArray(accts) ? accts : []);
        setTransactions(Array.isArray(txns) ? txns : []);
        setRecurringRules(Array.isArray(recs) ? recs : []);
        setMoneySummary(sum);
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
          setTxnModal({ type: tType, title: '', amount: '', category: tType === 'INCOME' ? 'Salary' : 'General', transactionDate: BillsoftUtils.todayStr(), accountId: '', transferAccountId: '', notes: '' });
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
      const nextSort = targetSortOrder != null ? targetSortOrder : (filteredTasks.filter(x => x._status === newStatus).length);
      setLocalTaskOverrides(prev => ({
        ...prev,
        [task.id]: { status: newStatus, sortOrder: nextSort, completed: newStatus === 'DONE' }
      }));
      try {
        await API.reminders.move(task.id, newStatus, nextSort);
        if (onRefreshPlanner) await onRefreshPlanner();
        setLocalTaskOverrides(prev => {
          const copy = { ...prev };
          delete copy[task.id];
          return copy;
        });
      } catch (err) {
        setLocalTaskOverrides(prev => {
          const copy = { ...prev };
          delete copy[task.id];
          return copy;
        });
        window.showToast && window.showToast((err && err.message) || 'Failed to move task', 'error');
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
        if (q) {
          const hay = `${t.title || ''} ${t.category || ''} ${t.notes || ''}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      });
    }, [transactions, txnFilterType, txnFilterAccount, txnSearch]);

    const handleSaveAccount = async () => {
      if (!accountModal || !accountModal.name.trim()) {
        window.showToast && window.showToast('Account name is required', 'error');
        return;
      }
      const payload = {
        name: accountModal.name.trim(),
        accountType: accountModal.accountType || 'BANK',
        openingBalance: Number(accountModal.openingBalance || 0),
        description: (accountModal.description || '').trim(),
        archived: Boolean(accountModal.archived),
      };
      try {
        if (accountModal.id) await API.plannerMoney.updateAccount(accountModal.id, payload);
        else await API.plannerMoney.createAccount(payload);
        setAccountModal(null);
        await loadMoneyData();
        window.showToast && window.showToast('Account saved', 'success');
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Failed to save account', 'error');
      }
    };

    const handleSaveTransaction = async () => {
      if (!txnModal || !txnModal.title.trim() || !txnModal.amount || Number(txnModal.amount) <= 0 || !txnModal.accountId) {
        window.showToast && window.showToast('Title, positive amount, and account are required', 'error');
        return;
      }
      if (txnModal.type === 'TRANSFER' && (!txnModal.transferAccountId || String(txnModal.transferAccountId) === String(txnModal.accountId))) {
        window.showToast && window.showToast('Select a different destination account for transfer', 'error');
        return;
      }
      const payload = {
        type: txnModal.type,
        title: txnModal.title.trim(),
        amount: Number(txnModal.amount),
        category: txnModal.type === 'TRANSFER' ? 'Transfer' : (txnModal.category || 'General'),
        transactionDate: txnModal.transactionDate || BillsoftUtils.todayStr(),
        accountId: Number(txnModal.accountId),
        transferAccountId: txnModal.type === 'TRANSFER' ? Number(txnModal.transferAccountId) : null,
        notes: (txnModal.notes || '').trim(),
      };
      try {
        if (txnModal.id) await API.plannerMoney.updateTransaction(txnModal.id, payload);
        else await API.plannerMoney.createTransaction(payload);
        setTxnModal(null);
        await loadMoneyData();
        window.showToast && window.showToast('Transaction saved', 'success');
      } catch (err) {
        window.showToast && window.showToast(err.message || 'Transaction failed', 'error');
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
                onClick: () => setTxnModal({ type: 'INCOME', title: '', amount: '', category: 'Salary', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', notes: '' })
              }, '+ Income'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                style: { color: 'var(--status-error, #dc2626)', borderColor: 'var(--status-error-border, #fecaca)' },
                onClick: () => setTxnModal({ type: 'EXPENSE', title: '', amount: '', category: 'General', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', notes: '' })
              }, '- Expense'),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: () => setTxnModal({ type: 'TRANSFER', title: 'Transfer', amount: '', category: 'Transfer', transactionDate: BillsoftUtils.todayStr(), accountId: activeAccounts[0]?.id || '', transferAccountId: activeAccounts[1]?.id || '', notes: '' })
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
        React.createElement('div', { className: 'card rcrm-pi-filter-card', style: { marginBottom: 14, display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' } },
          React.createElement('div', { style: { position: 'relative', flex: '1 1 200px', maxWidth: 280 } },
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
          ),
          React.createElement('div', { style: { marginLeft: 'auto', display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' } },
            React.createElement('button', {
              className: `btn btn-sm ${showArchivedTasks ? 'btn-primary' : 'btn-outline'}`,
              onClick: () => setShowArchivedTasks(v => !v)
            }, showArchivedTasks ? 'Viewing Archived' : 'Show Archived'),
            React.createElement('div', { className: 'rcrm-subtabs-track sub-tabs-bar', role: 'tablist', 'aria-label': 'Task view mode' },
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
        ),

        taskViewMode === 'board'
          ? React.createElement('div', {
              style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 12, alignItems: 'start' }
            },
              KANBAN_COLS.map((col, colIdx) => {
                const colTasks = filteredTasks.filter(t => t._status === col.id);
                return React.createElement('div', {
                  key: col.id,
                  onDragOver: e => { e.preventDefault(); setDragOverCol(col.id); },
                  onDragLeave: e => { if (!e.currentTarget.contains(e.relatedTarget)) setDragOverCol(null); },
                  onDrop: e => {
                    e.preventDefault();
                    setDragOverCol(null);
                    const id = draggedTaskId || Number(e.dataTransfer.getData('text/plain'));
                    const task = normalizedTasks.find(x => x.id === id);
                    setDraggedTaskId(null);
                    if (task) handleMoveTask(task, col.id, colTasks.length);
                  },
                  style: {
                    background: dragOverCol === col.id ? 'var(--bg-hover)' : 'var(--bg-secondary)',
                    border: dragOverCol === col.id ? `2px dashed ${col.color}` : '1px solid var(--border)',
                    borderRadius: 10,
                    padding: 12,
                    minHeight: 280
                  }
                },
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 } },
                    React.createElement('div', { style: { fontWeight: 700, fontSize: '0.88rem', color: col.color } }, `${col.label} (${colTasks.length})`),
                    React.createElement('button', {
                      className: 'btn btn-ghost btn-xs',
                      title: `Add task to ${col.label}`,
                      onClick: () => setTaskModal({ type: 'task', status: col.id, priority: 'MEDIUM', title: '', note: '', dueDate: '', customerId: '' })
                    }, '+')
                  ),
                  colTasks.map((t, cardIdx) => {
                    const pStyle = PRIORITY_COLORS[t._priority] || PRIORITY_COLORS.MEDIUM;
                    const isHl = highlightedTaskId && String(highlightedTaskId) === String(t.id);
                    return React.createElement('div', {
                      key: t.id,
                      draggable: true,
                      onDragStart: e => { setDraggedTaskId(t.id); e.dataTransfer.setData('text/plain', String(t.id)); },
                      onDragOver: e => { e.preventDefault(); e.stopPropagation(); },
                      onDrop: e => {
                        e.preventDefault();
                        e.stopPropagation();
                        setDragOverCol(null);
                        const id = draggedTaskId || Number(e.dataTransfer.getData('text/plain'));
                        const task = normalizedTasks.find(x => x.id === id);
                        setDraggedTaskId(null);
                        if (task && task.id !== t.id) handleMoveTask(task, col.id, cardIdx);
                      },
                      style: {
                        background: 'var(--bg-card)',
                        border: isHl ? '2px solid var(--primary)' : '1px solid var(--border)',
                        borderRadius: 8,
                        padding: 10,
                        marginBottom: 8,
                        cursor: 'grab'
                      }
                    },
                      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', gap: 6, alignItems: 'flex-start' } },
                        React.createElement('div', { style: { fontWeight: 600, fontSize: '0.88rem' } }, t.title),
                        React.createElement('span', { className: 'badge', style: { fontSize: '0.68rem', background: pStyle.bg, color: pStyle.fg } }, t._priority)
                      ),
                      t.note && React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 4 } }, t.note.slice(0, 90)),
                      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 8, fontSize: '0.74rem', color: 'var(--text-muted)' } },
                        React.createElement('span', null, `${t._type === 'reminder' ? '🔔' : '📋'} ${t.dueDate ? t.dueDate.split('T')[0] : 'No due date'}`),
                        React.createElement('div', { style: { display: 'flex', gap: 3 } },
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
                    );
                  }),
                  colTasks.length === 0 && React.createElement('div', { style: { textAlign: 'center', padding: 20, color: 'var(--text-muted)', fontSize: '0.78rem' } }, 'Drop tasks here')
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

        moneySubTab === 'overview' && React.createElement(Fragment, null,
          React.createElement('div', { className: 'rcrm-kpi-bar', style: { marginBottom: 16 } },
            React.createElement('div', { className: 'rcrm-kpi-card' },
              React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Total Account Balance'),
              React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: 'var(--primary)' } }, BillsoftUtils.formatCurrency(moneySummary?.totalBalance || 0)),
              React.createElement('div', { className: 'rcrm-kpi-card-sub' }, `${activeAccounts.length} active accounts`)
            ),
            React.createElement('div', { className: 'rcrm-kpi-card' },
              React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Money In'),
              React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: '#059669' } }, BillsoftUtils.formatCurrency(moneySummary?.moneyIn || 0)),
              React.createElement('div', { className: 'rcrm-kpi-card-sub' }, 'Income (transfers excluded)')
            ),
            React.createElement('div', { className: 'rcrm-kpi-card' },
              React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Money Out'),
              React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: '#dc2626' } }, BillsoftUtils.formatCurrency(moneySummary?.moneyOut || 0)),
              React.createElement('div', { className: 'rcrm-kpi-card-sub' }, 'Expenses (transfers excluded)')
            ),
            React.createElement('div', { className: 'rcrm-kpi-card' },
              React.createElement('div', { className: 'rcrm-kpi-card-label' }, 'Net Cashflow'),
              React.createElement('div', { className: 'rcrm-kpi-card-value', style: { color: (moneySummary?.netCashflow || 0) >= 0 ? '#059669' : '#dc2626' } }, BillsoftUtils.formatCurrency(moneySummary?.netCashflow || 0)),
              React.createElement('div', { className: 'rcrm-kpi-card-sub' }, `Inv In: ${BillsoftUtils.formatCurrency(moneySummary?.investmentContributions || 0)} • Out: ${BillsoftUtils.formatCurrency(moneySummary?.investmentWithdrawals || 0)}`)
            )
          ),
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
                React.createElement('strong', null, 'Upcoming Recurring (Next 30d)'),
                React.createElement('button', { className: 'btn btn-xs btn-outline', onClick: () => setMoneySubTab('recurring') }, 'Rules →')
              ),
              (moneySummary?.upcomingRecurring || []).length > 0
                ? moneySummary.upcomingRecurring.map(r => React.createElement('div', { key: r.id, style: { display: 'flex', justifyContent: 'space-between', padding: '8px 0', borderBottom: '1px solid var(--border-light)' } },
                    React.createElement('div', null, React.createElement('div', { style: { fontWeight: 600 } }, r.title), React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-muted)' } }, `${r.frequency} • Next: ${r.nextRunDate}`)),
                    React.createElement('div', { style: { fontWeight: 700, color: r.type === 'INCOME' ? '#059669' : '#dc2626' } }, `${r.type === 'INCOME' ? '+' : '-'}${BillsoftUtils.formatCurrency(r.amount)}`)
                  ))
                : React.createElement('div', { style: { color: 'var(--text-muted)', fontSize: '0.84rem' } }, 'No upcoming recurring entries.')
            )
          )
        ),

        moneySubTab === 'transactions' && React.createElement('div', { className: 'card', style: { padding: 16 } },
          React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', marginBottom: 12, alignItems: 'center' } },
            React.createElement('input', { className: 'input input-sm', style: { flex: '1 1 180px' }, placeholder: 'Search transactions...', value: txnSearch, onChange: e => setTxnSearch(e.target.value) }),
            React.createElement('select', { className: 'select select-sm', value: txnFilterType, onChange: e => setTxnFilterType(e.target.value) },
              React.createElement('option', { value: 'ALL' }, 'All Types'),
              React.createElement('option', { value: 'INCOME' }, 'Income'),
              React.createElement('option', { value: 'EXPENSE' }, 'Expense'),
              React.createElement('option', { value: 'TRANSFER' }, 'Transfer')
            ),
            React.createElement('select', { className: 'select select-sm', value: txnFilterAccount, onChange: e => setTxnFilterAccount(e.target.value) },
              React.createElement('option', { value: '' }, 'All Accounts'),
              accounts.map(a => React.createElement('option', { key: a.id, value: a.id }, a.name))
            ),
            React.createElement('input', { className: 'input input-sm', type: 'date', value: txnFrom, onChange: e => setTxnFrom(e.target.value) }),
            React.createElement('input', { className: 'input input-sm', type: 'date', value: txnTo, onChange: e => setTxnTo(e.target.value) }),
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: handleDownloadMoneyPdf }, 'Print Statement')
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
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setTxnModal({ ...t }) }, 'Edit'),
                      React.createElement('button', { className: 'btn btn-ghost btn-xs', style: { color: '#dc2626' }, onClick: async () => { await API.plannerMoney.deleteTransaction(t.id); loadMoneyData(); } }, 'Delete')
                    )
                  );
                })
              )
            )
          )
        ),

        moneySubTab === 'accounts' && React.createElement('div', null,
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', marginBottom: 12 } },
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: () => setAccountModal({ name: '', accountType: 'BANK', openingBalance: '0', description: '' }) }, '+ New Account'),
            React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => setShowArchivedAccounts(v => !v) }, showArchivedAccounts ? 'Hide Archived' : 'Show Archived')
          ),
          React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))', gap: 12 } },
            accounts.filter(a => showArchivedAccounts || !a.archived).map(a => {
              const summaryAcct = (moneySummary?.accounts || []).find(x => x.id === a.id);
              const isInv = INVESTMENT_TYPES.has(a.accountType);
              return React.createElement('div', { key: a.id, className: 'card', style: { padding: 14 } },
                React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
                  React.createElement('strong', null, a.name),
                  React.createElement('span', { className: 'badge' }, a.accountType)
                ),
                React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, margin: '8px 0', color: 'var(--primary)' } }, BillsoftUtils.formatCurrency(a.calculatedBalance || 0)),
                React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-muted)' } }, `Opening: ${BillsoftUtils.formatCurrency(a.openingBalance || 0)}`),
                isInv && React.createElement('div', { style: { fontSize: '0.78rem', marginTop: 4 } },
                  summaryAcct && summaryAcct.latestMarketValue != null
                    ? `Market Valuation: ${BillsoftUtils.formatCurrency(summaryAcct.latestMarketValue)} (${summaryAcct.latestValuationDate})`
                    : 'Market Valuation: Not set'
                ),
                React.createElement('div', { style: { display: 'flex', gap: 6, marginTop: 10, flexWrap: 'wrap' } },
                  React.createElement('button', { className: 'btn btn-outline btn-xs', onClick: () => setAccountModal({ ...a }) }, 'Edit'),
                  isInv && React.createElement('button', {
                    className: 'btn btn-outline btn-xs',
                    onClick: async () => {
                      const vals = await API.plannerMoney.valuations(a.id).catch(() => []);
                      setValuationHistory(vals || []);
                      setValuationModal({ account: a, marketValue: summaryAcct?.latestMarketValue || '', valuationDate: BillsoftUtils.todayStr(), notes: '' });
                    }
                  }, 'Update Valuation'),
                  React.createElement('button', {
                    className: 'btn btn-ghost btn-xs',
                    onClick: async () => { await API.plannerMoney.archiveAccount(a.id, !a.archived); loadMoneyData(); }
                  }, a.archived ? 'Unarchive' : 'Archive')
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
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 440 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, accountModal.id ? 'Edit Account' : 'New Account'),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setAccountModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', placeholder: 'Account Name *', value: accountModal.name, onChange: e => setAccountModal({ ...accountModal, name: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('select', { className: 'select w-full', value: accountModal.accountType, onChange: e => setAccountModal({ ...accountModal, accountType: e.target.value }), style: { marginBottom: 10 } },
              ACCOUNT_TYPES.map(t => React.createElement('option', { key: t.id, value: t.id }, t.label))
            ),
            React.createElement('input', { className: 'input w-full', type: 'number', step: '0.01', placeholder: 'Opening Balance', value: accountModal.openingBalance, onChange: e => setAccountModal({ ...accountModal, openingBalance: e.target.value }), style: { marginBottom: 10 } }),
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

      txnModal && React.createElement('div', { className: 'modal-overlay', onClick: () => setTxnModal(null) },
        React.createElement('div', { className: 'modal', onClick: e => e.stopPropagation(), style: { maxWidth: 460 } },
          React.createElement('div', { className: 'modal-header' },
            React.createElement('h3', { className: 'modal-title' }, `${txnModal.id ? 'Edit' : 'New'} ${txnModal.type}`),
            React.createElement('button', { type: 'button', className: 'modal-close', onClick: () => setTxnModal(null) }, '✕')
          ),
          React.createElement('div', { className: 'modal-body' },
            React.createElement('input', { className: 'input w-full', type: 'number', step: '0.01', placeholder: 'Amount (₹) *', value: txnModal.amount, onChange: e => setTxnModal({ ...txnModal, amount: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Description *', value: txnModal.title, onChange: e => setTxnModal({ ...txnModal, title: e.target.value }), style: { marginBottom: 10 } }),
            txnModal.type !== 'TRANSFER' && React.createElement('input', { className: 'input w-full', placeholder: 'Category', value: txnModal.category || '', onChange: e => setTxnModal({ ...txnModal, category: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('select', { className: 'select w-full', value: txnModal.accountId, onChange: e => setTxnModal({ ...txnModal, accountId: e.target.value }), style: { marginBottom: 10 } },
              React.createElement('option', { value: '' }, txnModal.type === 'INCOME' ? 'Receiving Account *' : (txnModal.type === 'TRANSFER' ? 'From Account *' : 'Spending Account *')),
              activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, `${a.name} (${BillsoftUtils.formatCurrency(a.calculatedBalance || 0)})`))
            ),
            txnModal.type === 'TRANSFER' && React.createElement('select', { className: 'select w-full', value: txnModal.transferAccountId || '', onChange: e => setTxnModal({ ...txnModal, transferAccountId: e.target.value }), style: { marginBottom: 10 } },
              React.createElement('option', { value: '' }, 'To Account *'),
              activeAccounts.map(a => React.createElement('option', { key: a.id, value: a.id }, `${a.name} (${BillsoftUtils.formatCurrency(a.calculatedBalance || 0)})`))
            ),
            React.createElement('input', { className: 'input w-full', type: 'date', value: txnModal.transactionDate || '', onChange: e => setTxnModal({ ...txnModal, transactionDate: e.target.value }), style: { marginBottom: 10 } }),
            React.createElement('input', { className: 'input w-full', placeholder: 'Notes (optional)', value: txnModal.notes || '', onChange: e => setTxnModal({ ...txnModal, notes: e.target.value }) })
          ),
          React.createElement('div', { className: 'modal-footer' },
            React.createElement('button', { className: 'btn btn-outline btn-sm', onClick: () => setTxnModal(null) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-sm', onClick: handleSaveTransaction }, 'Save')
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
})();
