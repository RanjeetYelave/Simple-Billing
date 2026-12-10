/**
 * RupeeCRM - Statistics & System Status Workspaces
 * - StatisticsWorkspace: Business Statistics (UoW Run Rate, Module Metrics, Trends, Firm Breakdown) & Data & Storage
 * - DiagnosticsWorkspace: System Status (Health, Lifetime Runtime Telemetry, API Suite, Tenant Audit, Recovery Link)
 */
(function () {
  'use strict';

  const { useState, useEffect, useRef, useCallback } = React;

  const fmtNum = (n) => (n == null ? '—' : Number(n).toLocaleString('en-IN'));
  const fmtCur = (n) => {
    if (n == null) return '—';
    const num = Number(n);
    if (isNaN(num)) return '—';
    if (window.BillsoftUtils && typeof window.BillsoftUtils.formatCurrency === 'function') {
      const formatted = String(window.BillsoftUtils.formatCurrency(num));
      return formatted.includes('₹') ? formatted : '₹' + formatted;
    }
    return new Intl.NumberFormat('en-IN', {
      style: 'currency', currency: 'INR',
      minimumFractionDigits: 2, maximumFractionDigits: 2,
    }).format(num);
  };
  const OPERATION_LABELS = {
    INVOICE_FINALIZE: 'Invoice Finalisation',
    QUOTATION_CREATE: 'Quotation / Estimate Creation',
    SALES_RETURN: 'Sales Return',
    PO_ISSUE: 'Purchase Order Issued',
    PO_RECEIPT: 'Goods Receipt (PO)',
    STOCK_ADJUSTMENT: 'Manual Stock Adjustment',
    INVOICE_PAYMENT: 'Invoice Payment',
    PARTY_PAYMENT: 'Supplier Payment',
    EXPENSE_RECORD: 'Expense Recorded',
    CUSTOMER_CREATE: 'Customer Added',
    SUPPLIER_CREATE: 'Supplier Added',
    CRM_ACTIVITY: 'Collection / CRM Activity',
    REMINDER_CREATE: 'Reminder Creation'
  };
  const formatOperationLabel = (op) => {
    if (!op) return 'Other Operation';
    if (OPERATION_LABELS[op]) return OPERATION_LABELS[op];
    return String(op)
      .toLowerCase()
      .split('_')
      .map(w => w ? w[0].toUpperCase() + w.slice(1) : '')
      .join(' ');
  };
  const formatPrevPeriodRange = (periodInfo) => {
    if (!periodInfo || !periodInfo.start || !periodInfo.elapsedDays || periodInfo.key === 'ALL_TIME') return '';
    const startMs = Date.parse(periodInfo.start);
    if (isNaN(startMs)) return '';
    const days = Math.max(1, Number(periodInfo.elapsedDays) || 1);
    const prevStart = new Date(startMs);
    prevStart.setDate(prevStart.getDate() - days);
    const prevEnd = new Date(startMs);
    prevEnd.setDate(prevEnd.getDate() - 1);
    const fmt = (d) => d.toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: prevStart.getFullYear() !== prevEnd.getFullYear() ? 'numeric' : undefined });
    return days === 1 ? fmt(prevStart) : `${fmt(prevStart)} – ${fmt(prevEnd)}`;
  };
  const fmtUptime = (sec) => {
    if (!sec) return '0s';
    const d = Math.floor(sec / 86400);
    const h = Math.floor((sec % 86400) / 3600);
    const m = Math.floor((sec % 3600) / 60);
    const s = sec % 60;
    if (d > 0) return `${d}d ${h}h ${m}m`;
    if (h > 0) return `${h}h ${m}m ${s}s`;
    return `${m}m ${s}s`;
  };

  function InfoTip({ text }) {
    if (!text) return null;
    return React.createElement('span', {
      title: text,
      'aria-label': text,
      tabIndex: 0,
      style: {
        display: 'inline-flex',
        alignItems: 'center',
        justifyContent: 'center',
        width: 14,
        height: 14,
        borderRadius: '50%',
        fontSize: '0.62rem',
        fontWeight: 700,
        lineHeight: 1,
        color: 'var(--text-secondary, #64748b)',
        border: '1px solid var(--border, #cbd5e1)',
        background: 'var(--bg-primary, #ffffff)',
        cursor: 'help',
        flexShrink: 0,
        marginLeft: 5
      }
    }, 'i');
  }

  function StatCard({ title, value, sub, color, tooltip }) {
    return React.createElement('div', {
      style: {
        padding: '12px 14px',
        background: 'var(--bg-secondary, #f8fafc)',
        borderRadius: 10,
        border: '1px solid var(--border, #e2e8f0)'
      }
    },
      React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-secondary, #64748b)', fontWeight: 600, display: 'flex', alignItems: 'center' } },
        React.createElement('span', null, title),
        tooltip && React.createElement(InfoTip, { text: tooltip })
      ),
      React.createElement('div', { style: { fontSize: '1.15rem', fontWeight: 700, marginTop: 4, color: color || 'var(--text-primary, #0f172a)' } }, value),
      sub && React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary, #64748b)', marginTop: 2 } }, sub)
    );
  }

  function ModuleSection({ title, icon, items }) {
    return React.createElement('div', { className: 'card', style: { padding: '16px 20px', borderRadius: 12, border: '1px solid var(--border, #e2e8f0)' } },
      React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, marginBottom: 12, fontWeight: 700, fontSize: '0.95rem' } },
        React.createElement('span', null, icon),
        React.createElement('span', null, title)
      ),
      React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 } },
        items.map((it, idx) => React.createElement(StatCard, { key: idx, title: it.label, value: it.value, sub: it.sub, color: it.color }))
      )
    );
  }

  // ─── MAIN NAVIGATION: STATISTICS (BUSINESS STATISTICS + DATA & STORAGE) ───
  function StatisticsWorkspace({ initialTab }) {
    const normalizeStatsTab = (t) => {
      const low = String(t || '').toLowerCase();
      if (low === 'storage' || low === 'data-storage' || low === 'data') return 'storage';
      return 'business';
    };

    const getInitialTab = () => {
      if (initialTab) return normalizeStatsTab(initialTab);
      const p = window.__billsoftPendingNav;
      if (p && p.page === 'statistics' && (Date.now() - (p.ts || 0) < 15000) && p.tab) {
        return normalizeStatsTab(p.tab);
      }
      if (window.__billsoftStatsTab) return normalizeStatsTab(window.__billsoftStatsTab);
      return 'business';
    };

    const [activeTab, setActiveTab] = useState(getInitialTab);

    // Period & scope state for Business Statistics
    const [period, setPeriod] = useState('MONTH');
    const [allFirms, setAllFirms] = useState(false);
    const [customFrom, setCustomFrom] = useState('');
    const [customTo, setCustomTo] = useState('');

    const [bizData, setBizData] = useState(null);
    const [bizStale, setBizStale] = useState(false);
    const [bizLoading, setBizLoading] = useState(false);

    const [storageData, setStorageData] = useState(null);
    const [backupInfo, setBackupInfo] = useState(null);
    const [storageStale, setStorageStale] = useState(false);

    const seqRef = useRef(0);
    const inFlightRef = useRef(false);

    useEffect(() => {
      if (initialTab) setActiveTab(normalizeStatsTab(initialTab));
    }, [initialTab]);

    useEffect(() => {
      const handleNav = (e) => {
        if (!e || !e.detail) return;
        if (e.detail.page && e.detail.page !== 'statistics') return;
        if (e.detail.tab) setActiveTab(normalizeStatsTab(e.detail.tab));
      };
      window.addEventListener('billsoft:navigate-subtab', handleNav);
      window.addEventListener('billsoft:navigate', handleNav);
      return () => {
        window.removeEventListener('billsoft:navigate-subtab', handleNav);
        window.removeEventListener('billsoft:navigate', handleNav);
      };
    }, []);

    const fetchBusinessStats = useCallback(async (force = false) => {
      if (inFlightRef.current && !force) return;
      const mySeq = ++seqRef.current;
      inFlightRef.current = true;
      setBizLoading(true);
      try {
        const params = { period, allFirms };
        if (!allFirms && window.API && window.API.firmId) params.firmId = window.API.firmId;
        if (period === 'CUSTOM') {
          if (customFrom) params.from = customFrom;
          if (customTo) params.to = customTo;
        }
        const data = await window.API.statistics.business(params);
        if (mySeq === seqRef.current && data) {
          setBizData(data);
          setBizStale(false);
        }
      } catch (e) {
        if (mySeq === seqRef.current) setBizStale(true);
      } finally {
        if (mySeq === seqRef.current) {
          inFlightRef.current = false;
          setBizLoading(false);
        }
      }
    }, [period, allFirms, customFrom, customTo]);

    const fetchStorage = useCallback(async () => {
      try {
        const [st, bk] = await Promise.all([
          window.API.statistics.storage(),
          window.API._json('/api/backup/auto/status').catch(() => null)
        ]);
        if (st) setStorageData(st);
        if (bk) setBackupInfo(bk);
        setStorageStale(false);
      } catch (e) {
        setStorageStale(true);
      }
    }, []);

    useEffect(() => {
      const runActive = () => {
        if (document.visibilityState === 'hidden') return;
        if (activeTab === 'business') fetchBusinessStats();
        else if (activeTab === 'storage') fetchStorage();
      };
      runActive();
      const timer = setInterval(runActive, 60000);
      const onVis = () => { if (document.visibilityState === 'visible') runActive(); };
      document.addEventListener('visibilitychange', onVis);
      return () => {
        clearInterval(timer);
        document.removeEventListener('visibilitychange', onVis);
      };
    }, [activeTab, fetchBusinessStats, fetchStorage]);

    const uow = bizData && bizData.uow ? bizData.uow : {};
    const prevRangeLabel = formatPrevPeriodRange(bizData && bizData.period);
    const mods = bizData && bizData.modules ? bizData.modules : {};
    const sales = mods.sales || {};
    const purchases = mods.purchases || {};
    const inv = mods.inventory || {};
    const fin = mods.finance || {};
    const parties = mods.customersAndSuppliers || {};
    const crm = mods.crmAndEmployees || {};
    const dailyTrend = uow.dailyTrend || {};
    const dailyEntries = Object.entries(dailyTrend).slice(-14);
    const maxDaily = dailyEntries.reduce((m, [, v]) => Math.max(m, Number(v) || 0), 1);
    const opEntries = Object.entries(uow.byOperationType || {}).sort((a, b) => b[1] - a[1]);
    const maxOp = opEntries.reduce((m, [, v]) => Math.max(m, Number(v) || 0), 1);

    const openBackupSettings = () => {
      if (window.BillsoftSearchEngine && typeof window.BillsoftSearchEngine.dispatchNavigate === 'function') {
        window.BillsoftSearchEngine.dispatchNavigate({ page: 'settings', tab: 'backup' });
      }
    };

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 18 } },
      // Statistics Sub-navigation Bar (Business Statistics | Data & Storage)
      React.createElement('div', {
        style: {
          display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10,
          borderBottom: '1px solid var(--border, #e2e8f0)', paddingBottom: 12
        }
      },
        React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap' } },
          [
            { id: 'business', label: '📊 Business Statistics', domId: 'statistics-tab-business' },
            { id: 'storage', label: '💾 Data & Storage', domId: 'statistics-tab-storage' }
          ].map(t => React.createElement('button', {
            key: t.id,
            id: t.domId,
            type: 'button',
            className: `btn btn-sm ${activeTab === t.id ? 'btn-primary' : 'btn-ghost'}`,
            onClick: () => {
              window.__billsoftStatsTab = t.id;
              setActiveTab(t.id);
            },
            style: { fontWeight: 600 }
          }, t.label))
        ),
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10, fontSize: '0.76rem', color: 'var(--text-secondary)' } },
          (bizStale || storageStale) && React.createElement('span', { style: { color: '#d97706', fontWeight: 600 } }, '⚠️ Showing last valid data (refresh failed)'),
          bizData && bizData.generatedAt && activeTab === 'business' && React.createElement('span', null, 'Updated: ' + new Date(bizData.generatedAt).toLocaleTimeString()),
          React.createElement('button', {
            type: 'button',
            className: 'btn btn-xs btn-outline',
            onClick: () => {
              if (activeTab === 'business') fetchBusinessStats(true);
              else fetchStorage();
            }
          }, bizLoading ? 'Refreshing...' : '🔄 Refresh')
        )
      ),

      // ─── SECTION A: BUSINESS STATISTICS ───
      activeTab === 'business' && React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 16 } },
        // Filters Row
        React.createElement('div', {
          className: 'card',
          style: { padding: '12px 16px', borderRadius: 12, display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10 }
        },
          React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap' } },
            [
              { id: 'TODAY', label: 'Today' },
              { id: 'WEEK', label: 'This Week' },
              { id: 'MONTH', label: 'This Month' },
              { id: 'QUARTER', label: 'This Quarter' },
              { id: 'YEAR', label: 'This Year' },
              { id: 'ALL_TIME', label: 'All Time' },
              { id: 'CUSTOM', label: 'Custom' }
            ].map(p => React.createElement('button', {
              key: p.id,
              type: 'button',
              className: `btn btn-xs ${period === p.id ? 'btn-primary' : 'btn-outline'}`,
              onClick: () => setPeriod(p.id)
            }, p.label))
          ),
          React.createElement('div', { style: { display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' } },
            period === 'CUSTOM' && React.createElement('div', { style: { display: 'flex', gap: 6, alignItems: 'center' } },
              React.createElement('input', { type: 'date', className: 'input', value: customFrom, onChange: e => setCustomFrom(e.target.value), style: { padding: '4px 8px', fontSize: '0.78rem' } }),
              React.createElement('span', null, '→'),
              React.createElement('input', { type: 'date', className: 'input', value: customTo, onChange: e => setCustomTo(e.target.value), style: { padding: '4px 8px', fontSize: '0.78rem' } })
            ),
            React.createElement('button', {
              type: 'button',
              className: `btn btn-xs ${!allFirms ? 'btn-primary' : 'btn-outline'}`,
              onClick: () => setAllFirms(false)
            }, 'Current Firm'),
            React.createElement('button', {
              type: 'button',
              className: `btn btn-xs ${allFirms ? 'btn-primary' : 'btn-outline'}`,
              onClick: () => setAllFirms(true)
            }, 'All Firms')
          )
        ),

        // Overview Row
        React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(175px, 1fr))', gap: 12 } },
          React.createElement(StatCard, {
            title: 'Completed Operations',
            value: fmtNum(uow.total),
            sub: `Live Records: ${fmtNum(uow.tracked || 0)} · Reconstructed Records: ${fmtNum(uow.reconstructed || 0)}`,
            color: 'var(--primary)',
            tooltip: 'Number of successfully completed business operations recorded during the selected period. Draft, cancelled, and failed actions are excluded, and composite workflows are counted once.'
          }),
          React.createElement(StatCard, {
            title: 'Daily Average',
            value: uow.dailyAverage != null ? String(uow.dailyAverage) : '—',
            sub: bizData && bizData.period ? `${bizData.period.elapsedDays} elapsed ${bizData.period.elapsedDays === 1 ? 'day' : 'days'}` : undefined,
            tooltip: 'Average number of completed operations per elapsed day in the selected period.'
          }),
          React.createElement(StatCard, {
            title: 'Previous Period',
            value: fmtNum(uow.previousTotal),
            sub: uow.deltaPercent != null
              ? `${uow.deltaPercent >= 0 ? '+' : ''}${uow.deltaPercent}% vs ${prevRangeLabel || 'prior period'}`
              : (prevRangeLabel ? `No baseline (${prevRangeLabel})` : 'No prior baseline'),
            tooltip: `Number of completed operations in the equivalent preceding period${prevRangeLabel ? ` (${prevRangeLabel})` : ''}.`
          }),
          React.createElement(StatCard, { title: 'Net Revenue', value: fmtCur(sales.netRevenue), sub: `Gross: ${fmtCur(sales.grossBilled)}`, color: '#10b981' }),
          React.createElement(StatCard, { title: 'Collections', value: fmtCur(fin.collections), sub: `${fmtNum(fin.invoicePaymentsCount || 0)} receipts` })
        ),

        bizData && bizData.period && bizData.period.trackingStartedAt && React.createElement('div', {
          style: { fontSize: '0.75rem', color: 'var(--text-secondary)', padding: '6px 10px', background: 'var(--bg-secondary)', borderRadius: 8, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }
        },
          React.createElement('span', null, 'Live tracking is active. Earlier activity is included from historical records.'),
          React.createElement(InfoTip, {
            text: `Live event tracking started on ${new Date(bizData.period.trackingStartedAt).toLocaleString()}. Earlier periods are reconstructed from authoritative source records before that timestamp without double counting composite workflows.`
          })
        ),

        // Charts Row (Completed Operations Trend + Operations by Type)
        React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))', gap: 14 } },
          React.createElement('div', { className: 'card', style: { padding: '16px 20px', borderRadius: 12, border: '1px solid var(--border)' } },
            React.createElement('div', { style: { fontWeight: 700, fontSize: '0.92rem', display: 'flex', alignItems: 'center' } },
              React.createElement('span', null, '📈 Completed Operations — Last 14 Active Days'),
              React.createElement(InfoTip, { text: 'Daily count of completed business operations across the last 14 active days in the selected period.' })
            ),
            React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-secondary)', marginTop: 2, marginBottom: 10 } }, 'Number of completed business operations recorded on each active day.'),
            dailyEntries.length === 0
              ? React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', padding: '20px 0', textAlign: 'center' } }, 'No completed operations in this period')
              : React.createElement('div', { style: { display: 'flex', alignItems: 'flex-end', gap: 6, height: 110, paddingTop: 12 } },
                  dailyEntries.map(([day, cnt]) => React.createElement('div', {
                    key: day,
                    title: `${day}: ${cnt} ${Number(cnt) === 1 ? 'operation' : 'operations'}`,
                    style: { flex: 1, display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 4 }
                  },
                    React.createElement('span', { style: { fontSize: '0.65rem', color: 'var(--text-secondary)' } }, cnt),
                    React.createElement('div', {
                      style: {
                        width: '100%', maxWidth: 26,
                        height: `${Math.max(6, Math.round((Number(cnt) / maxDaily) * 70))}px`,
                        background: 'var(--primary, #059669)', borderRadius: '4px 4px 0 0'
                      }
                    }),
                    React.createElement('span', { style: { fontSize: '0.62rem', color: 'var(--text-secondary)' } }, day.slice(5))
                  ))
                )
          ),
          React.createElement('div', { className: 'card', style: { padding: '16px 20px', borderRadius: 12, border: '1px solid var(--border)' } },
            React.createElement('div', { style: { fontWeight: 700, fontSize: '0.92rem', marginBottom: 12, display: 'flex', alignItems: 'center' } },
              React.createElement('span', null, '🧩 Operations by Type'),
              React.createElement(InfoTip, { text: 'Breakdown of completed business operations by operation category.' })
            ),
            opEntries.length === 0
              ? React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', padding: '20px 0', textAlign: 'center' } }, 'No operations recorded in this period')
              : React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 8 } },
                  opEntries.slice(0, 8).map(([op, cnt]) => React.createElement('div', { key: op },
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', fontSize: '0.76rem', marginBottom: 2 } },
                      React.createElement('span', { style: { fontWeight: 600 } }, formatOperationLabel(op)),
                      React.createElement('span', null, fmtNum(cnt))
                    ),
                    React.createElement('div', { style: { height: 6, background: 'var(--bg-secondary)', borderRadius: 4, overflow: 'hidden' } },
                      React.createElement('div', { style: { width: `${Math.round((cnt / maxOp) * 100)}%`, height: '100%', background: 'var(--primary, #059669)' } })
                    )
                  ))
                )
          )
        ),

        // Module Sections
        React.createElement(ModuleSection, {
          title: 'Sales & Invoicing', icon: '🧾',
          items: [
            { label: 'Finalized Invoices', value: fmtNum(sales.finalizedInvoices), sub: `Paid: ${fmtNum(sales.paidInvoices)} · Unpaid: ${fmtNum(sales.unpaidInvoices)}` },
            { label: 'Quotations / Estimates', value: fmtNum(sales.quotations) },
            { label: 'Drafts / Cancelled', value: `${fmtNum(sales.draftInvoices)} / ${fmtNum(sales.cancelledInvoices)}` },
            { label: 'Sales Returns', value: fmtNum(sales.salesReturns), sub: fmtCur(sales.returnsAmount) },
            { label: 'Tax Collected', value: fmtCur(sales.taxAmount) }
          ]
        }),
        React.createElement(ModuleSection, {
          title: 'Purchases & Procurement', icon: '📦',
          items: [
            { label: 'Issued Purchase Orders', value: fmtNum(purchases.issuedPurchaseOrders) },
            { label: 'Received POs', value: fmtNum(purchases.receivedPurchaseOrders) },
            { label: 'PO Goods Receipts', value: fmtNum(purchases.purchaseReceipts) },
            { label: 'Total PO Value', value: fmtCur(purchases.totalPoAmount) }
          ]
        }),
        React.createElement(ModuleSection, {
          title: 'Inventory & Products', icon: '🏷️',
          items: [
            { label: 'Active Products', value: fmtNum(inv.activeProducts), sub: `Archived: ${fmtNum(inv.archivedProducts)}` },
            { label: 'Low Stock Alerts', value: fmtNum(inv.lowStockProducts), color: (inv.lowStockProducts || 0) > 0 ? '#d97706' : undefined },
            { label: 'Inventory Cost Valuation', value: fmtCur(inv.inventoryValuation) },
            { label: 'Manual Stock Adjustments', value: fmtNum(inv.manualAdjustments), sub: `Total movements: ${fmtNum(inv.totalStockMovements)}` }
          ]
        }),
        React.createElement(ModuleSection, {
          title: 'Payments & Finance', icon: '💰',
          items: [
            { label: 'Customer Collections', value: fmtCur(fin.collections), sub: `${fmtNum(fin.invoicePaymentsCount)} payments` },
            { label: 'Vendor Payments', value: fmtCur(fin.vendorOutflow), sub: `${fmtNum(fin.partyPaymentsCount)} payments` },
            { label: 'Expenses Recorded', value: fmtCur(fin.expensesTotal), sub: `${fmtNum(fin.expensesCount)} entries` },
            { label: 'Outstanding Receivables', value: fmtCur(fin.outstandingReceivables) },
            { label: 'Vendor Payables', value: fmtCur(fin.vendorPayables) }
          ]
        }),
        React.createElement(ModuleSection, {
          title: 'Customers, Suppliers & CRM', icon: '👥',
          items: [
            { label: 'Total Customers', value: fmtNum(parties.totalCustomers), sub: `New: ${fmtNum(parties.newCustomers)} · Active: ${fmtNum(parties.activeCustomers)}` },
            { label: 'Total Suppliers', value: fmtNum(parties.totalSuppliers), sub: `New: ${fmtNum(parties.newSuppliers)}` },
            { label: 'CRM Activities', value: fmtNum(crm.crmActivities) },
            { label: 'Reminders Created', value: fmtNum(crm.reminders) },
            { label: 'Active Employees', value: fmtNum(crm.activeEmployees) }
          ]
        }),

        // Firm Breakdown (Installation-wide)
        allFirms && Array.isArray(bizData && bizData.firmBreakdown) && bizData.firmBreakdown.length > 0 && React.createElement('div', {
          className: 'card', style: { padding: '16px 20px', borderRadius: 12, border: '1px solid var(--border)' }
        },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.95rem', marginBottom: 10 } }, '🏢 Firm-Wise Activity Breakdown'),
          React.createElement('table', { style: { width: '100%', borderCollapse: 'collapse', fontSize: '0.82rem' } },
            React.createElement('thead', null,
              React.createElement('tr', { style: { borderBottom: '1px solid var(--border)', textAlign: 'left', color: 'var(--text-secondary)' } },
                React.createElement('th', { style: { padding: '6px 8px' } }, 'Firm'),
                React.createElement('th', { style: { padding: '6px 8px', textAlign: 'right' } }, 'Completed Operations'),
                React.createElement('th', { style: { padding: '6px 8px', textAlign: 'right' } }, 'Revenue')
              )
            ),
            React.createElement('tbody', null,
              bizData.firmBreakdown.map(f => React.createElement('tr', { key: f.firmId, style: { borderBottom: '1px solid var(--border)' } },
                React.createElement('td', { style: { padding: '6px 8px', fontWeight: 600 } }, f.firmName),
                React.createElement('td', { style: { padding: '6px 8px', textAlign: 'right' } }, fmtNum(f.uowCount)),
                React.createElement('td', { style: { padding: '6px 8px', textAlign: 'right' } }, fmtCur(f.revenue))
              ))
            )
          )
        )
      ),

      // ─── SECTION B: DATA & STORAGE ───
      activeTab === 'storage' && React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 16 } },
        React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12 } },
          React.createElement(StatCard, { title: 'Database File Size', value: storageData ? `${storageData.databaseSizeMb} MB` : '—', sub: 'H2 database.mv.db' }),
          React.createElement(StatCard, { title: 'Free Disk Space', value: storageData ? `${storageData.diskFreeGb} GB` : '—' }),
          React.createElement(StatCard, { title: 'Backup Archives', value: storageData ? `${storageData.backupFileCount} files` : '—', sub: storageData ? `${storageData.backupTotalSizeMb} MB total` : undefined }),
          React.createElement(StatCard, { title: 'Last Auto-Backup', value: backupInfo && backupInfo.lastModifiedFormatted ? backupInfo.lastModifiedFormatted : 'Available in Vault' })
        ),
        storageData && storageData.recordCounts && React.createElement('div', { className: 'card', style: { padding: '16px 20px', borderRadius: 12 } },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.95rem', marginBottom: 10 } }, '🗄️ Authoritative Database Record Counts'),
          React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 } },
            Object.entries(storageData.recordCounts).map(([k, v]) => React.createElement(StatCard, { key: k, title: k, value: fmtNum(v) }))
          )
        ),
        storageData && React.createElement('div', { className: 'card', style: { padding: '14px 18px', borderRadius: 12, fontSize: '0.78rem', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10 } },
          React.createElement('div', null,
            React.createElement('div', null, React.createElement('strong', null, 'Data Directory: '), storageData.dataDir || '—'),
            React.createElement('div', { style: { marginTop: 4 } }, React.createElement('strong', null, 'Backups Directory: '), storageData.backupsDir || '—')
          ),
          React.createElement('button', { type: 'button', className: 'btn btn-primary btn-sm', onClick: openBackupSettings }, '🔐 Open Backup & Restore')
        )
      )
    );
  }

  // ─── DEVELOPER ACCESS: SYSTEM STATUS ONLY (SECTION 1 OF DEVELOPER ACCESS) ───
  function DiagnosticsWorkspace({ onRunApiSuite, onRunTenantAudit, diagLoading, auditLoading, diagResult, auditResult }) {
    const [healthMetrics, setHealthMetrics] = useState(null);
    const [healthDiag, setHealthDiag] = useState(null);
    const [pingMs, setPingMs] = useState(null);
    const [healthStale, setHealthStale] = useState(false);

    const fetchHealth = useCallback(async () => {
      const t0 = performance.now();
      try {
        const fid = window.API ? window.API.firmId : null;
        const [hb, diag] = await Promise.all([
          window.API.system && window.API.system.heartbeat ? window.API.system.heartbeat(fid) : window.API._json('/api/system/heartbeat'),
          window.API._json('/api/health/diagnostics')
        ]);
        setPingMs(Math.max(1, Math.round(performance.now() - t0)));
        if (hb) setHealthMetrics(hb);
        if (diag) setHealthDiag(diag);
        setHealthStale(false);
      } catch (e) {
        setHealthStale(true);
      }
    }, []);

    useEffect(() => {
      const runHealth = () => {
        if (document.visibilityState === 'hidden') return;
        fetchHealth();
      };
      runHealth();
      const timer = setInterval(runHealth, 60000);
      const onVis = () => { if (document.visibilityState === 'visible') runHealth(); };
      document.addEventListener('visibilitychange', onVis);
      return () => {
        clearInterval(timer);
        document.removeEventListener('visibilitychange', onVis);
      };
    }, [fetchHealth]);

    return React.createElement('div', { className: 'card', style: { padding: '22px 26px', borderRadius: 14, display: 'flex', flexDirection: 'column', gap: 16 } },
      React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10 } },
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10 } },
          React.createElement('div', { style: { width: 38, height: 38, borderRadius: 10, background: 'rgba(37,99,235,0.12)', color: '#2563eb', display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: '1.25rem' } }, '🩺'),
          React.createElement('div', null,
            React.createElement('h3', { style: { margin: 0, fontSize: '1.15rem', fontWeight: 700 } }, 'System Status'),
            React.createElement('p', { style: { margin: 0, fontSize: '0.82rem', color: 'var(--text-secondary)' } }, 'System health, lifetime runtime metrics, JVM telemetry, API verification, and recovery.')
          )
        ),
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10, fontSize: '0.76rem', color: 'var(--text-secondary)' } },
          healthStale && React.createElement('span', { style: { color: '#d97706', fontWeight: 600 } }, '⚠️ Showing last valid data (refresh failed)'),
          React.createElement('button', { type: 'button', className: 'btn btn-xs btn-outline', onClick: fetchHealth }, '🔄 Refresh')
        )
      ),
      React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12 } },
        React.createElement(StatCard, { title: 'System Status', value: pingMs !== null ? `Healthy (${pingMs}ms)` : 'Checking...', color: '#10b981' }),
        React.createElement(StatCard, { title: 'RAM Usage', value: healthMetrics ? `${healthMetrics.ramUsedMb || 0} / ${healthMetrics.ramMaxMb || 0} MB` : '—', sub: healthMetrics ? `${healthMetrics.ramUsedPercent || 0}% heap used` : undefined }),
        React.createElement(StatCard, { title: '📈 Lifetime Requests Handled', value: fmtNum(healthMetrics && healthMetrics.lifetimeRequestsCount) }),
        React.createElement(StatCard, { title: '⏳ Cumulative Lifetime Uptime', value: fmtUptime(healthMetrics && healthMetrics.lifetimeUptimeSeconds) }),
        React.createElement(StatCard, { title: '🚀 Total Server Launches', value: healthMetrics ? `${healthMetrics.serverStartsCount || 1} starts` : '—' }),
        React.createElement(StatCard, {
          title: '🗓️ Initial System Start Date',
          value: healthMetrics && healthMetrics.firstStartedAt ? new Date(healthMetrics.firstStartedAt).toLocaleDateString() : '—',
          sub: healthMetrics ? `OS: ${healthMetrics.osName || ''} · Java ${healthMetrics.javaVersion || ''}` : undefined
        })
      ),
      healthMetrics && React.createElement('div', { className: 'card', style: { padding: '14px 18px', borderRadius: 12, fontSize: '0.82rem', display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 } },
        React.createElement('span', null, `Active Threads: ${healthMetrics.activeThreads || 1} / CPU Cores: ${healthMetrics.availableProcessors || 1}`),
        React.createElement('span', null, `Database: ${healthDiag && healthDiag.database ? healthDiag.database.engine : 'H2 Database Engine'}`),
        React.createElement('span', null, `Telegram: ${healthDiag && healthDiag.telegram ? healthDiag.telegram.status : 'NOT_CONFIGURED'}`)
      ),
      React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 14 } },
        React.createElement('div', { className: 'card', style: { padding: '18px 22px', borderRadius: 12 } },
          React.createElement('div', { style: { fontWeight: 700, marginBottom: 6 } }, '⚡ API Test Suite Runner'),
          React.createElement('p', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', margin: '0 0 12px 0' } }, 'Executes end-to-end REST endpoint verification across controllers.'),
          React.createElement('button', { type: 'button', className: 'btn btn-primary btn-sm', onClick: onRunApiSuite, disabled: diagLoading, style: { width: '100%' } }, diagLoading ? 'Running Test Suite...' : '▶ Run API Test Suite')
        ),
        React.createElement('div', { className: 'card', style: { padding: '18px 22px', borderRadius: 12 } },
          React.createElement('div', { style: { fontWeight: 700, marginBottom: 6 } }, '🛡️ Tenant Data Integrity Audit'),
          React.createElement('p', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', margin: '0 0 12px 0' } }, 'Verifies firm-level tenant isolation and relational integrity.'),
          React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: onRunTenantAudit, disabled: auditLoading, style: { width: '100%' } }, auditLoading ? 'Auditing Database...' : '🔍 Run Integrity Audit')
        )
      ),
      diagResult && React.createElement('pre', { style: { background: 'var(--bg-secondary)', padding: 12, borderRadius: 8, fontSize: '0.78rem', overflowX: 'auto', maxHeight: 220, margin: 0 } }, JSON.stringify(diagResult, null, 2)),
      auditResult && React.createElement('pre', { style: { background: 'var(--bg-secondary)', padding: 12, borderRadius: 8, fontSize: '0.78rem', overflowX: 'auto', maxHeight: 220, margin: 0 } }, JSON.stringify(auditResult, null, 2)),
      React.createElement('div', { style: { display: 'flex', gap: 10, flexWrap: 'wrap' } },
        React.createElement('a', { href: '/recovery.html', target: '_blank', className: 'btn btn-outline btn-sm', style: { textDecoration: 'none' } }, '⚙️ Open System Recovery Environment')
      )
    );
  }

  window.StatisticsWorkspace = StatisticsWorkspace;
  window.DiagnosticsWorkspace = DiagnosticsWorkspace;
})();
