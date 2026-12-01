/**
 * RupeeCRM - Standalone Demo Mode & Product Information Workspace
 *
 * Customer-facing product information, verified feature catalogue, official website,
 * approved pricing, FAQs, help, step-by-step guides, and isolated Demo Mode entry.
 * Independent of Developer Access; never displays or hints at any access PIN.
 */
(function () {
  'use strict';

  const { useState } = React;

  const OFFICIAL_WEBSITE_URL = 'https://ranjeetyelave.github.io/rupeecrm-downloads/';

  const FEATURE_MODULES = [
    {
      title: 'Sales & GST Invoicing',
      items: ['Tax invoices with CGST, SGST, IGST & place-of-supply calculations', 'Drafts, finalized invoices, round-off, invoice & line-item discounts', 'A4, A5, and 80mm thermal PDF generation and WhatsApp/print dispatch']
    },
    {
      title: 'Quotations & Estimates',
      items: ['Create estimates/quotations without affecting stock', 'One-click conversion of quotations to finalized tax invoices']
    },
    {
      title: 'Customers & Suppliers',
      items: ['Customer directory with GSTIN, contact details, and statements', 'Supplier / vendor directory with financial summaries and payables']
    },
    {
      title: 'Products & Inventory',
      items: ['Product catalogue with HSN/SAC, SKU, cost/selling price, and low-stock thresholds', 'Automatic stock deduction on finalized invoices and stock restoration on returns', 'Manual stock adjustments, stock movement ledger, CSV/Excel import, and archiving']
    },
    {
      title: 'Purchasing & Goods Receipts',
      items: ['Purchase orders (Draft, Issued, Partially Received, Received, Cancelled)', 'PO duplication, partial or full goods receipt recording, and automatic stock updates']
    },
    {
      title: 'Payments, Collections & Finance',
      items: ['Customer invoice payments (Cash, UPI, Bank Transfer, Card, Cheque)', 'Supplier payments and purchase-order settlements', 'Receivables & payables aging, payment promises, and debtor follow-up timeline']
    },
    {
      title: 'Expenses, CRM & Employees',
      items: ['Business & personal expense tracking with category summaries', 'CRM collection activities, reminders, tasks, goals, and notes', 'Employee directory, attendance, leave, salary, and advance tracking']
    },
    {
      title: 'Multi-Firm, Reports, Backups & Telegram',
      items: ['Unlimited firms with strict firm-level data isolation', 'Dashboard KPIs, UoW Run Rate, revenue forecasts, and PDF/CSV/Excel exports', 'Encrypted local backups, cross-firm restore, and optional Telegram Business Assistant']
    }
  ];

  const PRICING_PLANS = [
    {
      name: 'Bronze',
      duration: '1 Year Licence',
      price: '₹4,999',
      emi3: '3 × ₹1,666.33 No-Cost EMI',
      note: 'One-time payment · Inclusive of GST'
    },
    {
      name: 'Silver',
      duration: '3 Year Licence',
      price: '₹9,999',
      emi3: '3 × ₹3,333 No-Cost EMI',
      note: 'One-time payment · Inclusive of GST · First-year technical assistance included'
    },
    {
      name: 'Gold',
      duration: 'Lifetime Licence',
      price: '₹14,999',
      emi3: '3 × ₹4,999.67 No-Cost EMI',
      note: 'Pay once, use forever · Inclusive of GST',
      featured: true
    }
  ];

  const HOW_TO_GUIDES = [
    {
      title: 'Create & Finalize an Invoice',
      steps: 'Open Invoices → New Invoice, select customer and products (or use Quick Invoice from the Dashboard), review GST/discounts, and save as Finalized to generate the invoice number and update stock.'
    },
    {
      title: 'Add Customers & Suppliers',
      steps: 'Go to Customers (or Vendors/Parties in Purchases) → Add New, enter name, phone, address, and optional GSTIN, then save.'
    },
    {
      title: 'Create Products & Adjust Stock',
      steps: 'Open Inventory → Add Product (or Import CSV/Excel). To adjust quantities manually, select a product and use Adjust Stock (Add, Subtract, or Set) with an audit note.'
    },
    {
      title: 'Record Purchase Orders & Receipts',
      steps: 'Go to Purchase Orders → Create PO, choose a supplier and items, issue the PO, and click Record Receipt when goods arrive to update inventory.'
    },
    {
      title: 'Record Payments & Manage Multi-Firm',
      steps: 'Open an unpaid invoice or supplier PO and click Record Payment. To switch or add companies, use the firm switcher in the header or Settings → Business & Firm.'
    },
    {
      title: 'Generate Reports & Backups',
      steps: 'Open Reports / Statements for PDF, CSV, or Excel exports. Use Settings → Data & System → Backup & Vault to export or restore complete backups.'
    },
    {
      title: 'Use Demo Mode & Reset Demo Data',
      steps: 'Click Enter Demo Mode below and enter your Demo Mode PIN. Demo Mode runs on an isolated evaluation database; click Reset Demo Data anytime or Exit Demo Mode to return to your live data.'
    }
  ];

  const FAQS = [
    {
      q: 'Does Demo Mode affect my real business database?',
      a: 'No. Demo Mode switches to an isolated evaluation database with sample firms and records. Your live database remains completely untouched.'
    },
    {
      q: 'Does RupeeCRM work offline?',
      a: 'Yes. All billing, inventory, purchasing, accounting, and backup workflows run locally on your machine with H2 persistence.'
    },
    {
      q: 'Are all modules and multiple firms included in every licence?',
      a: 'Yes. Bronze, Silver, and Gold licences include every application module and unlimited firms with no per-firm fees.'
    },
    {
      q: 'What happens when I restart the application?',
      a: 'RupeeCRM always starts in normal live mode rather than silently entering Demo Mode.'
    }
  ];

  function DemoModeWorkspace({ isDemoActive }) {
    const [activeSection, setActiveSection] = useState('overview');

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 18 } },
      // Top Action Card: Enter / Reset / Exit Demo Mode
      React.createElement('div', {
        className: 'card',
        style: {
          padding: '22px 26px',
          borderRadius: 14,
          border: isDemoActive ? '2px solid #d97706' : '1px solid rgba(217, 119, 6, 0.35)',
          background: isDemoActive ? 'rgba(217, 119, 6, 0.04)' : 'inherit'
        }
      },
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 } },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 12 } },
            React.createElement('div', { style: { fontSize: '1.5rem', padding: 10, borderRadius: 12, background: 'rgba(217,119,6,0.12)', color: '#d97706' } }, '🎭'),
            React.createElement('div', null,
              React.createElement('h3', { style: { margin: 0, fontSize: '1.15rem', fontWeight: 700, display: 'flex', alignItems: 'center', gap: 8 } },
                'Demo Mode & Product Guide',
                isDemoActive && React.createElement('span', { className: 'rcrm-demo-pill' }, 'ACTIVE')
              ),
              React.createElement('p', { style: { margin: '2px 0 0', fontSize: '0.84rem', color: 'var(--text-secondary)' } },
                'Explore RupeeCRM with isolated sample companies, review implemented features, pricing, and step-by-step guides.'
              )
            )
          ),
          React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap' } },
            React.createElement('a', {
              href: OFFICIAL_WEBSITE_URL,
              target: '_blank',
              rel: 'noopener noreferrer',
              className: 'btn btn-outline btn-sm',
              style: { textDecoration: 'none', fontWeight: 600 }
            }, 'Official RupeeCRM Website'),
            isDemoActive
              ? React.createElement(React.Fragment, null,
                  React.createElement('button', {
                    type: 'button',
                    className: 'btn btn-outline btn-sm',
                    onClick: () => {
                      if (typeof window !== 'undefined' && typeof window.handleResetDemoDatabase === 'function') {
                        window.handleResetDemoDatabase();
                      }
                    }
                  }, 'Reset Demo Data'),
                  React.createElement('button', {
                    type: 'button',
                    className: 'btn btn-danger btn-sm',
                    onClick: () => {
                      if (typeof window !== 'undefined' && typeof window.__rupeecrmOpenDemoExitModal === 'function') {
                        window.__rupeecrmOpenDemoExitModal();
                      }
                    }
                  }, 'Exit Demo Mode')
                )
              : React.createElement('button', {
                  type: 'button',
                  className: 'btn btn-primary btn-sm',
                  style: { background: '#d97706', borderColor: '#d97706', fontWeight: 700 },
                  onClick: () => {
                    if (typeof window !== 'undefined' && typeof window.__rupeecrmOpenDemoEntryModal === 'function') {
                      window.__rupeecrmOpenDemoEntryModal();
                    }
                  }
                }, 'Enter Demo Mode')
          )
        )
      ),

      // Section Switcher
      React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap' } },
        [
          { id: 'overview', label: 'Features & Website' },
          { id: 'pricing', label: 'Pricing & Licences' },
          { id: 'guides', label: 'How-To Guides' },
          { id: 'faq', label: 'FAQs & Help' }
        ].map(s => React.createElement('button', {
          key: s.id,
          type: 'button',
          className: `btn btn-xs ${activeSection === s.id ? 'btn-primary' : 'btn-outline'}`,
          onClick: () => setActiveSection(s.id)
        }, s.label))
      ),

      // 1. Features & Website
      activeSection === 'overview' && React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 14 } },
        FEATURE_MODULES.map((mod, idx) => React.createElement('div', {
          key: idx,
          className: 'card',
          style: { padding: '16px 18px', borderRadius: 12, border: '1px solid var(--border)' }
        },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.94rem', marginBottom: 8 } }, mod.title),
          React.createElement('ul', { style: { margin: 0, paddingLeft: 18, fontSize: '0.8rem', color: 'var(--text-secondary)', lineHeight: 1.55 } },
            mod.items.map((it, j) => React.createElement('li', { key: j }, it))
          )
        ))
      ),

      // 2. Pricing & Licences
      activeSection === 'pricing' && React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: 14 } },
        PRICING_PLANS.map((plan, idx) => React.createElement('div', {
          key: idx,
          className: 'card',
          style: {
            padding: '18px 20px',
            borderRadius: 12,
            border: plan.featured ? '2px solid var(--primary, #059669)' : '1px solid var(--border)'
          }
        },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
            React.createElement('strong', { style: { fontSize: '1.05rem' } }, plan.name),
            React.createElement('span', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)', fontWeight: 600 } }, plan.duration)
          ),
          React.createElement('div', { style: { fontSize: '1.45rem', fontWeight: 800, margin: '8px 0 4px', color: 'var(--primary, #059669)' } }, plan.price),
          React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginBottom: 6 } }, plan.note),
          React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)' } }, 'Also available: ' + plan.emi3 + ' or 6-month No-Cost EMI'),
          React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 8 } }, 'Includes all modules, unlimited firms, offline-first operation, and backups.')
        ))
      ),

      // 3. Step-by-Step How-To Guides
      activeSection === 'guides' && React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 10 } },
        HOW_TO_GUIDES.map((g, idx) => React.createElement('div', {
          key: idx,
          className: 'card',
          style: { padding: '14px 18px', borderRadius: 12, border: '1px solid var(--border)' }
        },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.9rem', marginBottom: 4 } }, `${idx + 1}. ${g.title}`),
          React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', lineHeight: 1.5 } }, g.steps)
        ))
      ),

      // 4. FAQs & Help
      activeSection === 'faq' && React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 12 } },
        FAQS.map((f, idx) => React.createElement('div', {
          key: idx,
          className: 'card',
          style: { padding: '14px 18px', borderRadius: 12, border: '1px solid var(--border)' }
        },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.9rem', marginBottom: 4 } }, f.q),
          React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', lineHeight: 1.5 } }, f.a)
        )),
        React.createElement('div', {
          className: 'card',
          style: { padding: '14px 18px', borderRadius: 12, border: '1px solid var(--border)', fontSize: '0.82rem', color: 'var(--text-secondary)' }
        },
          React.createElement('strong', { style: { color: 'var(--text)' } }, 'Help & Documentation: '),
          'Visit ',
          React.createElement('a', { href: OFFICIAL_WEBSITE_URL, target: '_blank', rel: 'noopener noreferrer' }, OFFICIAL_WEBSITE_URL),
          ' for product downloads, release details, and support.'
        )
      )
    );
  }

  window.DemoModeWorkspace = DemoModeWorkspace;
})();
