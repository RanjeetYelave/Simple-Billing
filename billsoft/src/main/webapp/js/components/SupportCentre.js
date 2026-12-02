(function () {
  'use strict';

  const OFFICIAL_CONTACT = {
    email: 'rupeecrm@gmail.com',
    whatsappDigits: '918806390220',
    whatsappUrl: 'https://wa.me/918806390220',
    website: 'https://ranjeetyelave.github.io/rupeecrm-downloads/',
    credits: 'Team RupeeCRM in collaboration with Spar Software Solutions & Samrat M/H'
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

  function buildSupportMessage({ category, description, channel, context }) {
    const ctx = context || {};
    const lines = [
      'Hello RupeeCRM Support Team,',
      '',
      `Issue Category: ${cleanValue(category) || 'Other'}`,
      `Channel: ${channel === 'whatsapp' ? 'WhatsApp' : 'Email'}`
    ];

    const desc = cleanValue(description);
    if (desc) {
      lines.push(`Description: ${desc}`);
    }

    const customerLines = [];
    if (cleanValue(ctx.customerName)) customerLines.push(`Customer Name: ${cleanValue(ctx.customerName)}`);
    if (cleanValue(ctx.customerNumber)) customerLines.push(`Customer Number: ${cleanValue(ctx.customerNumber)}`);
    if (cleanValue(ctx.registeredEmail)) customerLines.push(`Registered Email: ${cleanValue(ctx.registeredEmail)}`);

    const licenseLines = [];
    if (cleanValue(ctx.licenseId)) licenseLines.push(`Licence ID: ${cleanValue(ctx.licenseId)}`);
    if (cleanValue(ctx.licenseStatus)) licenseLines.push(`Licence Status: ${cleanValue(ctx.licenseStatus)}`);
    if (cleanValue(ctx.licensePlan)) licenseLines.push(`Plan: ${cleanValue(ctx.licensePlan)}`);
    if (cleanValue(ctx.licenseExpiresAt)) licenseLines.push(`Valid Until: ${cleanValue(ctx.licenseExpiresAt)}`);

    const firmLines = [];
    if (Array.isArray(ctx.firms) && ctx.firms.length > 0) {
      ctx.firms.forEach((f, idx) => {
        if (!f || typeof f !== 'object') return;
        const parts = [];
        if (cleanValue(f.firmName)) parts.push(cleanValue(f.firmName));
        if (cleanValue(f.id)) parts.push(`ID:${cleanValue(f.id)}`);
        if (cleanValue(f.gstin)) parts.push(`GSTIN:${cleanValue(f.gstin)}`);
        if (cleanValue(f.phone)) parts.push(`Ph:${cleanValue(f.phone)}`);
        if (cleanValue(f.email)) parts.push(cleanValue(f.email));
        if (parts.length > 0) {
          firmLines.push(`Firm ${idx + 1}: ${parts.join(' | ')}`);
        }
      });
    }

    const installLines = [];
    if (cleanValue(ctx.machineId)) installLines.push(`MID: ${cleanValue(ctx.machineId)}`);
    const verStr = cleanValue(ctx.version);
    const buildStr = cleanValue(ctx.buildId);
    if (verStr && buildStr && !verStr.includes(buildStr)) {
      installLines.push(`Application Version: ${verStr} (${buildStr})`);
    } else if (verStr) {
      installLines.push(`Application Version: ${verStr}`);
    }
    if (cleanValue(ctx.os)) installLines.push(`Operating System: ${cleanValue(ctx.os)}`);
    if (cleanValue(ctx.osArch)) installLines.push(`Architecture: ${cleanValue(ctx.osArch)}`);

    const allMeta = [...customerLines, ...licenseLines, ...firmLines, ...installLines];
    if (allMeta.length > 0) {
      lines.push('', '--- Support Context ---', ...allMeta);
    }

    lines.push('', 'Sent via RupeeCRM Support');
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

    const [contextData, setContextData] = useState(() => ({
      os: detectClientOs(),
      ...(initialContext && typeof initialContext === 'object' ? initialContext : {})
    }));
    const [selectedChannel, setSelectedChannel] = useState(null); // null | 'email' | 'whatsapp'
    const [step, setStep] = useState('choose'); // 'choose' | 'compose' | 'review'
    const [category, setCategory] = useState(
      ISSUE_CATEGORIES.includes(defaultCategory) ? defaultCategory : 'Other'
    );
    const [description, setDescription] = useState('');
    const [draftMessage, setDraftMessage] = useState('');
    const [copied, setCopied] = useState(false);

    useEffect(() => {
      let active = true;
      fetch('/api/system/support-context', { cache: 'no-store' })
        .then(res => (res.ok ? res.json() : null))
        .then(data => {
          if (!active || !data || typeof data !== 'object') return;
          setContextData(prev => ({
            ...prev,
            ...data,
            os: cleanValue(data.os) || prev.os
          }));
        })
        .catch(() => {});
      return () => { active = false; };
    }, []);

    const startChannel = (ch) => {
      setSelectedChannel(ch);
      setStep('compose');
    };

    const handleContinue = (e) => {
      if (e && e.preventDefault) e.preventDefault();
      const generated = buildSupportMessage({
        category,
        description,
        channel: selectedChannel,
        context: contextData
      });
      setDraftMessage(generated);
      setStep('review');
    };

    const handleSend = () => {
      if (selectedChannel === 'whatsapp') {
        const encoded = encodeURIComponent(draftMessage.slice(0, 3500));
        openExternalLink(`${OFFICIAL_CONTACT.whatsappUrl}?text=${encoded}`);
      } else {
        const subject = `RupeeCRM Support Request - ${category}`;
        openExternalLink(`mailto:${OFFICIAL_CONTACT.email}?subject=${encodeURIComponent(subject)}&body=${encodeURIComponent(draftMessage)}`);
      }
    };

    const handleCopy = () => {
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(draftMessage);
          setCopied(true);
          setTimeout(() => setCopied(false), 2000);
        }
      } catch (_) {}
    };

    const inputStyle = {
      width: '100%',
      boxSizing: 'border-box',
      padding: '10px 12px',
      borderRadius: 8,
      border: '1px solid var(--border, #d1d5db)',
      background: 'var(--bg-card, #ffffff)',
      color: 'var(--text, #111827)',
      fontSize: '0.88rem'
    };

    return ReactRef.createElement('div', {
      'data-testid': 'rupee-support-centre',
      style: { display: 'flex', flexDirection: 'column', gap: compact ? 12 : 16, textAlign: 'left' }
    },
      step === 'choose' && ReactRef.createElement('div', {
        style: { display: 'flex', flexDirection: 'column', gap: 14 }
      },
        ReactRef.createElement('div', null,
          ReactRef.createElement('h3', { style: { margin: 0, fontSize: '1.15rem', fontWeight: 700, color: 'var(--text, #111827)' } }, 'RupeeCRM Support'),
          ReactRef.createElement('p', { style: { margin: '4px 0 0', fontSize: '0.88rem', color: 'var(--text-secondary, #6b7280)' } }, "We're here to help you.")
        ),
        ReactRef.createElement('div', {
          style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12 }
        },
          ReactRef.createElement('button', {
            type: 'button',
            className: 'btn btn-primary',
            'data-testid': 'support-email-choice-btn',
            onClick: () => startChannel('email'),
            style: { padding: '12px 16px', fontWeight: 700, display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 8 }
          }, '✉️ Email Support'),
          ReactRef.createElement('button', {
            type: 'button',
            className: 'btn btn-primary',
            'data-testid': 'support-whatsapp-choice-btn',
            onClick: () => startChannel('whatsapp'),
            style: { padding: '12px 16px', fontWeight: 700, background: '#15803d', borderColor: '#15803d', display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 8 }
          }, '💬 WhatsApp Support')
        )
      ),

      step === 'compose' && ReactRef.createElement('form', {
        onSubmit: handleContinue,
        style: { display: 'flex', flexDirection: 'column', gap: 12 }
      },
        ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
          ReactRef.createElement('div', { style: { fontWeight: 700, fontSize: '0.98rem' } },
            selectedChannel === 'whatsapp' ? 'WhatsApp Support Request' : 'Email Support Request'
          ),
          ReactRef.createElement('button', {
            type: 'button',
            className: 'btn btn-ghost btn-sm',
            onClick: () => setStep('choose')
          }, '← Back')
        ),
        ReactRef.createElement('div', null,
          ReactRef.createElement('label', { style: { display: 'block', fontSize: '0.78rem', fontWeight: 600, color: 'var(--text-secondary, #4b5563)', marginBottom: 4 } }, 'Issue Category'),
          ReactRef.createElement('select', {
            value: category,
            onChange: e => setCategory(e.target.value),
            style: inputStyle,
            'data-testid': 'support-category-select'
          },
            ISSUE_CATEGORIES.map(cat => ReactRef.createElement('option', { key: cat, value: cat }, cat))
          )
        ),
        ReactRef.createElement('div', null,
          ReactRef.createElement('label', { style: { display: 'block', fontSize: '0.78rem', fontWeight: 600, color: 'var(--text-secondary, #4b5563)', marginBottom: 4 } }, 'Description (Optional)'),
          ReactRef.createElement('textarea', {
            rows: 3,
            value: description,
            onChange: e => setDescription(e.target.value),
            placeholder: 'Briefly describe how we can help...',
            'data-testid': 'support-description-input',
            style: { ...inputStyle, resize: 'vertical', fontFamily: 'inherit' }
          })
        ),
        ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8 } },
          onClose && ReactRef.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: onClose }, 'Cancel'),
          ReactRef.createElement('button', {
            type: 'submit',
            className: 'btn btn-primary btn-sm',
            'data-testid': 'support-continue-btn',
            style: { fontWeight: 700, padding: '9px 18px' }
          }, `Continue with ${selectedChannel === 'whatsapp' ? 'WhatsApp' : 'Email'} →`)
        )
      ),

      step === 'review' && ReactRef.createElement('div', {
        style: { display: 'flex', flexDirection: 'column', gap: 12 }
      },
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
        }, 'Review or edit your support message below. Your default email client or WhatsApp will open with this content pre-filled — please press Send to submit.'),
        ReactRef.createElement('textarea', {
          rows: 8,
          value: draftMessage,
          onChange: e => setDraftMessage(e.target.value),
          'data-testid': 'support-message-preview',
          style: { ...inputStyle, fontFamily: 'ui-monospace, Menlo, monospace', fontSize: '0.8rem', lineHeight: 1.45, resize: 'vertical' }
        }),
        ReactRef.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', justifyContent: 'space-between', alignItems: 'center' } },
          ReactRef.createElement('button', {
            type: 'button',
            className: 'btn btn-outline btn-sm',
            onClick: () => setStep('compose')
          }, '← Back'),
          ReactRef.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap' } },
            ReactRef.createElement('button', {
              type: 'button',
              className: 'btn btn-outline btn-sm',
              onClick: handleCopy
            }, copied ? 'Copied' : 'Copy Message'),
            ReactRef.createElement('button', {
              type: 'button',
              className: 'btn btn-primary btn-sm',
              'data-testid': 'support-open-channel-btn',
              onClick: handleSend,
              style: selectedChannel === 'whatsapp'
                ? { background: '#15803d', borderColor: '#15803d', fontWeight: 700 }
                : { fontWeight: 700 }
            }, selectedChannel === 'whatsapp' ? 'Open WhatsApp →' : 'Open Email App →')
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
          maxWidth: 540,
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
          ReactRef.createElement('div', { style: { fontWeight: 700, fontSize: '1rem' } }, 'RupeeCRM Support Centre'),
          ReactRef.createElement('button', {
            type: 'button',
            onClick: onClose,
            'aria-label': 'Close Support Centre',
            style: {
              border: '1px solid var(--border, #e5e7eb)',
              background: 'transparent',
              color: 'var(--text-secondary, #6b7280)',
              borderRadius: 8,
              width: 30,
              height: 30,
              cursor: 'pointer',
              fontSize: '0.95rem',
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
