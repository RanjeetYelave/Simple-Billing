(function () {
  'use strict';

  const OFFICIAL_CONTACT = {
    email: 'rupeecrm@gmail.com',
    whatsappDisplay: '+91 88063 90220',
    whatsappDigits: '918806390220',
    whatsappUrl: 'https://wa.me/918806390220',
    website: 'https://ranjeetyelave.github.io/rupeecrm-downloads/',
    credits: 'Team RupeeCRM in collaboration with Spar Software Solutions – 2026'
  };

  const ISSUE_CATEGORIES = [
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

  function cleanValue(val) {
    if (val === null || val === undefined) return '';
    const str = String(val).trim();
    if (!str || str.toLowerCase() === 'null' || str.toLowerCase() === 'undefined') return '';
    return str;
  }

  function detectClientOs() {
    if (typeof navigator === 'undefined') return '';
    const ua = navigator.userAgent || '';
    if (ua.includes('Mac OS X') || ua.includes('Macintosh')) return 'macOS';
    if (ua.includes('Windows')) return 'Windows';
    if (ua.includes('Linux')) return 'Linux';
    return cleanValue(navigator.platform);
  }

  function buildSupportMessage({ category, name, registeredEmail, customerNumber, licenseId, machineId, version, buildId, os, description }) {
    const lines = [
      'Hello RupeeCRM Support Team,',
      '',
      `Issue Category: ${cleanValue(category) || 'Other'}`
    ];

    const desc = cleanValue(description);
    if (desc) {
      lines.push(`Description: ${desc}`);
    }

    const metaLines = [];
    if (cleanValue(name)) metaLines.push(`Name: ${cleanValue(name)}`);
    if (cleanValue(customerNumber)) metaLines.push(`Customer Number: ${cleanValue(customerNumber)}`);
    if (cleanValue(registeredEmail)) metaLines.push(`Registered Email: ${cleanValue(registeredEmail)}`);
    if (cleanValue(licenseId)) metaLines.push(`Licence ID: ${cleanValue(licenseId)}`);
    if (cleanValue(machineId)) metaLines.push(`MID: ${cleanValue(machineId)}`);

    const verStr = cleanValue(version);
    const buildStr = cleanValue(buildId);
    if (verStr && buildStr && !verStr.includes(buildStr)) {
      metaLines.push(`RupeeCRM Version: ${verStr} (${buildStr})`);
    } else if (verStr) {
      metaLines.push(`RupeeCRM Version: ${verStr}`);
    }

    if (cleanValue(os)) metaLines.push(`Operating System: ${cleanValue(os)}`);

    if (metaLines.length > 0) {
      lines.push('', '--- System & Account Details ---', ...metaLines);
    }

    lines.push('', 'Sent via RupeeCRM Support Centre');
    return lines.join('\n');
  }

  function openExternalLink(url) {
    if (!url) return;
    try {
      if (window.electronAPI && typeof window.electronAPI.openExternal === 'function') {
        window.electronAPI.openExternal(url);
        return;
      }
    } catch (_) {}

    if (url.startsWith('mailto:')) {
      window.location.href = url;
      return;
    }
    const opened = window.open(url, '_blank', 'noopener,noreferrer');
    if (!opened) {
      window.location.href = url;
    }
  }

  function SupportCentrePanel({ defaultCategory = 'Other', initialContext = null, compact = false, onClose = null }) {
    const ReactRef = window.React;
    if (!ReactRef) return null;
    const { useState, useEffect } = ReactRef;

    const [category, setCategory] = useState(
      ISSUE_CATEGORIES.includes(defaultCategory) ? defaultCategory : 'Other'
    );
    const [name, setName] = useState(cleanValue(initialContext && initialContext.customerName));
    const [registeredEmail, setRegisteredEmail] = useState(cleanValue(initialContext && initialContext.registeredEmail));
    const [customerNumber, setCustomerNumber] = useState(cleanValue(initialContext && initialContext.customerNumber));
    const [licenseId, setLicenseId] = useState(cleanValue(initialContext && initialContext.licenseId));
    const [description, setDescription] = useState(cleanValue(initialContext && initialContext.description));

    const [machineId, setMachineId] = useState(cleanValue(initialContext && initialContext.machineId));
    const [version, setVersion] = useState(cleanValue(initialContext && initialContext.version));
    const [buildId, setBuildId] = useState(cleanValue(initialContext && initialContext.buildId));
    const [os, setOs] = useState(cleanValue(initialContext && initialContext.os) || detectClientOs());

    const [step, setStep] = useState('form'); // 'form' | 'reachout'
    const [draftMessage, setDraftMessage] = useState('');
    const [copied, setCopied] = useState('');

    useEffect(() => {
      let active = true;
      fetch('/api/system/support-context', { cache: 'no-store' })
        .then(res => (res.ok ? res.json() : null))
        .then(data => {
          if (!active || !data || typeof data !== 'object') return;
          if (cleanValue(data.customerName)) setName(prev => prev || cleanValue(data.customerName));
          if (cleanValue(data.registeredEmail)) setRegisteredEmail(prev => prev || cleanValue(data.registeredEmail));
          if (cleanValue(data.customerNumber)) setCustomerNumber(prev => prev || cleanValue(data.customerNumber));
          if (cleanValue(data.licenseId)) setLicenseId(prev => prev || cleanValue(data.licenseId));
          if (cleanValue(data.machineId)) setMachineId(prev => prev || cleanValue(data.machineId));
          if (cleanValue(data.version)) setVersion(prev => prev || cleanValue(data.version));
          if (cleanValue(data.buildId)) setBuildId(prev => prev || cleanValue(data.buildId));
          if (cleanValue(data.os)) setOs(cleanValue(data.os));
        })
        .catch(() => {
          // Offline / backend unavailable fallback: keep client OS & any provided context cleanly
        });
      return () => { active = false; };
    }, []);

    const handlePrepareReachOut = (e) => {
      if (e && e.preventDefault) e.preventDefault();
      const generated = buildSupportMessage({
        category,
        name,
        registeredEmail,
        customerNumber,
        licenseId,
        machineId,
        version,
        buildId,
        os,
        description
      });
      setDraftMessage(generated);
      setStep('reachout');
    };

    const handleCopy = (text, label) => {
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(text);
        }
        setCopied(label);
        setTimeout(() => setCopied(''), 2200);
      } catch (_) {}
    };

    const handleOpenEmail = () => {
      const subject = `[RupeeCRM Support] ${category}${licenseId ? ' (' + licenseId + ')' : ''}`;
      const mailto = `mailto:${OFFICIAL_CONTACT.email}?subject=${encodeURIComponent(subject)}&body=${encodeURIComponent(draftMessage)}`;
      openExternalLink(mailto);
    };

    const handleOpenWhatsApp = () => {
      const waUrl = `${OFFICIAL_CONTACT.whatsappUrl}?text=${encodeURIComponent(draftMessage)}`;
      openExternalLink(waUrl);
    };

    const metaChips = [
      machineId ? { label: 'MID', value: machineId } : null,
      version ? { label: 'Version', value: buildId && !version.includes(buildId) ? `${version} (${buildId})` : version } : null,
      os ? { label: 'OS', value: os } : null
    ].filter(Boolean);

    const inputStyle = {
      width: '100%',
      boxSizing: 'border-box',
      padding: '9px 11px',
      borderRadius: 8,
      border: '1px solid var(--border, #d1d5db)',
      background: 'var(--bg-card, #ffffff)',
      color: 'var(--text, #111827)',
      fontSize: '0.86rem'
    };

    const labelStyle = {
      display: 'block',
      fontSize: '0.76rem',
      fontWeight: 600,
      color: 'var(--text-secondary, #4b5563)',
      marginBottom: 4
    };

    return ReactRef.createElement('div', {
      'data-testid': 'rupee-support-centre',
      style: {
        display: 'flex',
        flexDirection: 'column',
        gap: compact ? 12 : 16,
        textAlign: 'left'
      }
    },
      // Official Contact Strip
      ReactRef.createElement('div', {
        style: {
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(190px, 1fr))',
          gap: 10,
          padding: '12px 14px',
          borderRadius: 12,
          background: 'var(--bg-secondary, #f8fafc)',
          border: '1px solid var(--border, #e5e7eb)'
        }
      },
        ReactRef.createElement('div', null,
          ReactRef.createElement('div', { style: { fontSize: '0.7rem', fontWeight: 700, textTransform: 'uppercase', color: 'var(--text-secondary, #6b7280)' } }, 'Official Email'),
          ReactRef.createElement('a', {
            href: `mailto:${OFFICIAL_CONTACT.email}`,
            style: { color: 'var(--primary, #059669)', fontWeight: 700, fontSize: '0.86rem', textDecoration: 'none' }
          }, OFFICIAL_CONTACT.email)
        ),
        ReactRef.createElement('div', null,
          ReactRef.createElement('div', { style: { fontSize: '0.7rem', fontWeight: 700, textTransform: 'uppercase', color: 'var(--text-secondary, #6b7280)' } }, 'WhatsApp Support'),
          ReactRef.createElement('a', {
            href: OFFICIAL_CONTACT.whatsappUrl,
            target: '_blank',
            rel: 'noopener noreferrer',
            style: { color: '#15803d', fontWeight: 700, fontSize: '0.86rem', textDecoration: 'none' }
          }, OFFICIAL_CONTACT.whatsappDisplay)
        ),
        ReactRef.createElement('div', null,
          ReactRef.createElement('div', { style: { fontSize: '0.7rem', fontWeight: 700, textTransform: 'uppercase', color: 'var(--text-secondary, #6b7280)' } }, 'Official Website'),
          ReactRef.createElement('a', {
            href: OFFICIAL_CONTACT.website,
            target: '_blank',
            rel: 'noopener noreferrer',
            style: { color: 'var(--primary, #059669)', fontWeight: 600, fontSize: '0.82rem', textDecoration: 'none', wordBreak: 'break-all' }
          }, 'rupeecrm-downloads')
        )
      ),

      step === 'form'
        ? ReactRef.createElement('form', { onSubmit: handlePrepareReachOut, style: { display: 'flex', flexDirection: 'column', gap: 12 } },
            ReactRef.createElement('div', null,
              ReactRef.createElement('label', { style: labelStyle }, 'Issue Category'),
              ReactRef.createElement('select', {
                value: category,
                onChange: e => setCategory(e.target.value),
                style: inputStyle,
                'data-testid': 'support-category-select'
              },
                ISSUE_CATEGORIES.map(cat => ReactRef.createElement('option', { key: cat, value: cat }, cat))
              )
            ),

            ReactRef.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 10 } },
              ReactRef.createElement('div', null,
                ReactRef.createElement('label', { style: labelStyle }, 'Name (Optional)'),
                ReactRef.createElement('input', {
                  type: 'text',
                  value: name,
                  onChange: e => setName(e.target.value),
                  placeholder: 'Your name or business name',
                  style: inputStyle
                })
              ),
              ReactRef.createElement('div', null,
                ReactRef.createElement('label', { style: labelStyle }, 'Customer Number (Optional)'),
                ReactRef.createElement('input', {
                  type: 'text',
                  value: customerNumber,
                  onChange: e => setCustomerNumber(e.target.value),
                  placeholder: 'Registered phone / customer no.',
                  style: inputStyle
                })
              ),
              ReactRef.createElement('div', null,
                ReactRef.createElement('label', { style: labelStyle }, 'Registered Email (Optional)'),
                ReactRef.createElement('input', {
                  type: 'email',
                  value: registeredEmail,
                  onChange: e => setRegisteredEmail(e.target.value),
                  placeholder: 'name@company.com',
                  style: inputStyle
                })
              ),
              ReactRef.createElement('div', null,
                ReactRef.createElement('label', { style: labelStyle }, 'Licence ID (Optional)'),
                ReactRef.createElement('input', {
                  type: 'text',
                  value: licenseId,
                  onChange: e => setLicenseId(e.target.value),
                  placeholder: 'If available',
                  style: inputStyle
                })
              )
            ),

            ReactRef.createElement('div', null,
              ReactRef.createElement('label', { style: labelStyle }, 'Brief Description (Optional)'),
              ReactRef.createElement('textarea', {
                rows: compact ? 2 : 3,
                value: description,
                onChange: e => setDescription(e.target.value),
                placeholder: 'Briefly describe what happened or what you need help with...',
                style: { ...inputStyle, resize: 'vertical', fontFamily: 'inherit' }
              })
            ),

            metaChips.length > 0 && ReactRef.createElement('div', {
              style: {
                display: 'flex',
                flexWrap: 'wrap',
                gap: 8,
                padding: '8px 10px',
                borderRadius: 8,
                background: 'var(--bg-secondary, #f8fafc)',
                border: '1px dashed var(--border, #d1d5db)',
                fontSize: '0.75rem',
                color: 'var(--text-secondary, #4b5563)'
              }
            },
              ReactRef.createElement('span', { style: { fontWeight: 700 } }, 'Auto-included diagnostics:'),
              metaChips.map(chip => ReactRef.createElement('span', {
                key: chip.label,
                style: { fontFamily: 'ui-monospace, Menlo, monospace', background: 'var(--bg-card, #fff)', padding: '2px 7px', borderRadius: 6, border: '1px solid var(--border, #e5e7eb)' }
              }, `${chip.label}: ${chip.value}`))
            ),

            ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap', marginTop: 2 } },
              ReactRef.createElement('span', { style: { fontSize: '0.74rem', color: 'var(--text-secondary, #6b7280)' } },
                'No sensitive passwords, PINs, or licence keys are included.'
              ),
              ReactRef.createElement('div', { style: { display: 'flex', gap: 8 } },
                onClose && ReactRef.createElement('button', {
                  type: 'button',
                  className: 'btn btn-outline btn-sm',
                  onClick: onClose
                }, 'Close'),
                ReactRef.createElement('button', {
                  type: 'submit',
                  className: 'btn btn-primary btn-sm',
                  'data-testid': 'support-reach-out-btn',
                  style: { fontWeight: 700, padding: '9px 18px' }
                }, 'Reach Out →')
              )
            )
          )
        : ReactRef.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 12 } },
            ReactRef.createElement('div', {
              style: {
                padding: '10px 12px',
                borderRadius: 8,
                background: 'rgba(5, 150, 105, 0.08)',
                border: '1px solid rgba(5, 150, 105, 0.25)',
                fontSize: '0.82rem',
                color: 'var(--text, #111827)',
                lineHeight: 1.45
              }
            }, 'Review or edit your message below, then choose Email or WhatsApp. Your app will open with the message pre-filled — please press Send in your Email or WhatsApp window to submit.'),

            ReactRef.createElement('textarea', {
              rows: 9,
              value: draftMessage,
              onChange: e => setDraftMessage(e.target.value),
              'data-testid': 'support-message-preview',
              style: { ...inputStyle, fontFamily: 'ui-monospace, Menlo, monospace', fontSize: '0.8rem', lineHeight: 1.45, resize: 'vertical' }
            }),

            ReactRef.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between' } },
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-outline btn-sm',
                onClick: () => setStep('form')
              }, '← Edit Details'),
              ReactRef.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap' } },
                ReactRef.createElement('button', {
                  type: 'button',
                  className: 'btn btn-outline btn-sm',
                  onClick: () => handleCopy(draftMessage, 'Message copied!')
                }, copied || 'Copy Message'),
                ReactRef.createElement('button', {
                  type: 'button',
                  className: 'btn btn-primary btn-sm',
                  'data-testid': 'support-send-email-btn',
                  onClick: handleOpenEmail,
                  style: { fontWeight: 700 }
                }, 'Send via Email'),
                ReactRef.createElement('button', {
                  type: 'button',
                  className: 'btn btn-primary btn-sm',
                  'data-testid': 'support-send-whatsapp-btn',
                  onClick: handleOpenWhatsApp,
                  style: { background: '#15803d', borderColor: '#15803d', fontWeight: 700 }
                }, 'Send via WhatsApp')
              )
            )
          )
    );
  }

  function SupportCentreModal({ isOpen, onClose, defaultCategory = 'Other', initialContext = null }) {
    const ReactRef = window.React;
    if (!ReactRef || !isOpen) return null;

    return ReactRef.createElement('div', {
      id: 'rupee-support-modal-overlay',
      onClick: onClose,
      style: {
        position: 'fixed',
        inset: 0,
        zIndex: 10050,
        background: 'rgba(15, 23, 42, 0.58)',
        backdropFilter: 'blur(3px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 16
      }
    },
      ReactRef.createElement('div', {
        onClick: e => e.stopPropagation(),
        style: {
          width: '100%',
          maxWidth: 600,
          maxHeight: '90vh',
          overflowY: 'auto',
          background: 'var(--bg-card, #ffffff)',
          color: 'var(--text, #111827)',
          borderRadius: 16,
          border: '1px solid var(--border, #e5e7eb)',
          boxShadow: '0 24px 48px rgba(0,0,0,0.28)',
          padding: '22px 24px'
        }
      },
        ReactRef.createElement('div', { style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 14 } },
          ReactRef.createElement('div', null,
            ReactRef.createElement('h3', { style: { margin: 0, fontSize: '1.15rem', fontWeight: 700 } }, 'RupeeCRM Support Centre'),
            ReactRef.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary, #6b7280)' } }, OFFICIAL_CONTACT.credits)
          ),
          ReactRef.createElement('button', {
            type: 'button',
            onClick: onClose,
            'aria-label': 'Close Support Centre',
            style: {
              border: '1px solid var(--border, #e5e7eb)',
              background: 'transparent',
              color: 'var(--text-secondary, #6b7280)',
              borderRadius: 8,
              width: 32,
              height: 32,
              cursor: 'pointer',
              fontSize: '1rem',
              fontWeight: 700
            }
          }, '✕')
        ),
        ReactRef.createElement(SupportCentrePanel, {
          defaultCategory,
          initialContext,
          onClose
        })
      )
    );
  }

  window.RUPEECRM_OFFICIAL_CONTACT = OFFICIAL_CONTACT;
  window.RUPEECRM_SUPPORT_CATEGORIES = ISSUE_CATEGORIES;
  window.buildRupeeSupportMessage = buildSupportMessage;
  window.SupportCentrePanel = SupportCentrePanel;
  window.SupportCentreModal = SupportCentreModal;
  window.openRupeeSupportCentre = function (options) {
    window.dispatchEvent(new CustomEvent('rupeecrm:open-support-centre', { detail: options || {} }));
  };
})();
