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
    'Forgot System App Password',
    'Forgot Feature Lock PIN',
    'Forgot Both Credentials',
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

  function formatBytes(bytes) {
    const n = Number(bytes || 0);
    if (n < 1024) return n + ' B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
    return (n / (1024 * 1024)).toFixed(2) + ' MB';
  }

  function buildShareMessage({ category, machineId, licenseId, filename }) {
    const issueLabel = cleanValue(category) || 'General Support';
    const mid = cleanValue(machineId) || 'UNKNOWN-MID';
    const lic = cleanValue(licenseId) || 'UNLICENSED';
    const file = cleanValue(filename) || (mid + '.txt');
    return [
      'Hello RupeeCRM Support Team,',
      '',
      'I need assistance with my RupeeCRM application.',
      '',
      `Issue: ${issueLabel}`,
      `Machine ID: ${mid}`,
      `Licence ID: ${lic}`,
      '',
      `Please find my support and recovery file (${file}) attached.`,
      '',
      'Thank you.'
    ].join('\n');
  }

  function openExternalLink(url) {
    if (!url) return false;
    try {
      if (window.electronAPI && typeof window.electronAPI.openExternal === 'function') {
        window.electronAPI.openExternal(url);
        return true;
      }
    } catch (_) {}

    try {
      if (url.startsWith('mailto:')) {
        window.location.href = url;
        return true;
      }
      const opened = window.open(url, '_blank', 'noopener,noreferrer');
      if (opened) return true;
      window.location.href = url;
      return true;
    } catch (_) {
      return false;
    }
  }

  function SupportCentrePanel({ defaultCategory = 'Other', initialContext = null, compact = false, onClose = null }) {
    const ReactRef = window.React;
    if (!ReactRef) return null;
    const { useState, useEffect } = ReactRef;

    const [contextData, setContextData] = useState(() => ({
      ...(initialContext && typeof initialContext === 'object' ? initialContext : {})
    }));
    const [category, setCategory] = useState(
      ISSUE_CATEGORIES.includes(defaultCategory) ? defaultCategory : 'Other'
    );
    const [description, setDescription] = useState('');
    const [showConsent, setShowConsent] = useState(false);
    const [consentChecked, setConsentChecked] = useState(false);
    const [generating, setGenerating] = useState(false);
    const [errorMsg, setErrorMsg] = useState('');
    const [generatedPkg, setGeneratedPkg] = useState(null); // { filename, sizeBytes, blob, machineId, licenseId }
    const [handoffNotice, setHandoffNotice] = useState('');

    useEffect(() => {
      let active = true;
      fetch('/api/support/context', { cache: 'no-store' })
        .then(res => (res.ok ? res.json() : null))
        .then(data => {
          if (!active || !data || typeof data !== 'object') return;
          setContextData(prev => ({ ...prev, ...data }));
        })
        .catch(() => {});
      return () => { active = false; };
    }, []);

    useEffect(() => {
      return () => {
        if (generatedPkg && generatedPkg.objectUrl) {
          try { URL.revokeObjectURL(generatedPkg.objectUrl); } catch (_) {}
        }
      };
    }, [generatedPkg]);

    const handleContinueToConsent = () => {
      setErrorMsg('');
      setConsentChecked(false);
      setShowConsent(true);
    };

    const handleCancelConsent = () => {
      setShowConsent(false);
      setConsentChecked(false);
    };

    const handleGenerateAfterConsent = async () => {
      if (!consentChecked || generating) return;
      setGenerating(true);
      setErrorMsg('');
      setHandoffNotice('');
      try {
        const res = await fetch('/api/support/package', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            consent: true,
            issueCategory: category,
            issueDescription: description
          })
        });
        if (!res.ok) {
          let errText = 'Could not generate support package.';
          try {
            const j = await res.json();
            if (j && j.error) errText = j.error;
          } catch (_) {}
          throw new Error(errText);
        }
        const blob = await res.blob();
        const filename = res.headers.get('X-Support-Filename')
          || cleanValue(contextData.filename)
          || ((cleanValue(contextData.machineId) || 'support-package') + '.txt');
        const machineId = res.headers.get('X-Support-Machine-Id') || cleanValue(contextData.machineId);
        const licenseId = res.headers.get('X-Support-License-Id') || cleanValue(contextData.licenseId);
        const objectUrl = URL.createObjectURL(blob);

        setGeneratedPkg({ filename, sizeBytes: blob.size, blob, objectUrl, machineId, licenseId });
        setShowConsent(false);
      } catch (err) {
        setErrorMsg((err && err.message) || 'Could not generate support package.');
        setShowConsent(false);
      } finally {
        setGenerating(false);
      }
    };

    const handleDownloadFile = () => {
      if (!generatedPkg) return;
      const a = document.createElement('a');
      a.href = generatedPkg.objectUrl;
      a.download = generatedPkg.filename;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      setHandoffNotice(`Downloaded ${generatedPkg.filename}. Please attach this file when contacting support.`);
    };

    const handleShareChannel = (channel) => {
      if (!generatedPkg) return;
      const msg = buildShareMessage({
        category,
        machineId: generatedPkg.machineId,
        licenseId: generatedPkg.licenseId,
        filename: generatedPkg.filename
      });
      if (channel === 'whatsapp') {
        const ok = openExternalLink(`${OFFICIAL_CONTACT.whatsappUrl}?text=${encodeURIComponent(msg.slice(0, 3500))}`);
        setHandoffNotice(ok
          ? `WhatsApp opened. Remember to attach ${generatedPkg.filename} before sending.`
          : `Could not open WhatsApp automatically. Please download ${generatedPkg.filename} and send it to WhatsApp +${OFFICIAL_CONTACT.whatsappDigits}.`);
      } else {
        const subject = `RupeeCRM Support Request - ${category} (${generatedPkg.machineId || ''})`;
        const ok = openExternalLink(`mailto:${OFFICIAL_CONTACT.email}?subject=${encodeURIComponent(subject)}&body=${encodeURIComponent(msg)}`);
        setHandoffNotice(ok
          ? `Email client opened. Remember to attach ${generatedPkg.filename} before sending.`
          : `Could not open an email client automatically. Please download ${generatedPkg.filename} and email it to ${OFFICIAL_CONTACT.email}.`);
      }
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
      style: { display: 'flex', flexDirection: 'column', gap: compact ? 12 : 14, textAlign: 'left' }
    },
      !generatedPkg
        ? ReactRef.createElement(ReactRef.Fragment, null,
            ReactRef.createElement('div', null,
              ReactRef.createElement('h3', { style: { margin: 0, fontSize: '1.1rem', fontWeight: 700, color: 'var(--text, #111827)' } }, 'RupeeCRM Support'),
              ReactRef.createElement('p', { style: { margin: '4px 0 0', fontSize: '0.84rem', color: 'var(--text-secondary, #6b7280)' } },
                'Select your issue and briefly describe the problem to prepare an encrypted support package.')
            ),
            errorMsg && ReactRef.createElement('div', {
              'data-testid': 'support-error-banner',
              style: { background: 'var(--danger-light, #fef2f2)', color: 'var(--danger, #b91c1c)', padding: '10px 12px', borderRadius: 8, fontSize: '0.84rem' }
            }, errorMsg),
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
              ReactRef.createElement('label', { style: { display: 'block', fontSize: '0.78rem', fontWeight: 600, color: 'var(--text-secondary, #4b5563)', marginBottom: 4 } }, 'Issue Description'),
              ReactRef.createElement('textarea', {
                rows: compact ? 2 : 3,
                value: description,
                onChange: e => setDescription(e.target.value),
                placeholder: 'Briefly describe what happened...',
                'data-testid': 'support-description-input',
                style: { ...inputStyle, resize: 'vertical', fontFamily: 'inherit' }
              })
            ),
            ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8 } },
              typeof onClose === 'function' && ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-ghost btn-sm',
                onClick: onClose
              }, 'Close'),
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-primary',
                'data-testid': 'support-continue-btn',
                onClick: handleContinueToConsent
              }, 'Continue')
            )
          )
        : ReactRef.createElement('div', {
            'data-testid': 'support-package-ready',
            style: { display: 'flex', flexDirection: 'column', gap: 12 }
          },
            ReactRef.createElement('div', {
              style: { padding: '12px 14px', borderRadius: 8, border: '1px solid #86efac', background: '#f0fdf4', color: '#166534' }
            },
              ReactRef.createElement('div', { style: { fontWeight: 700, fontSize: '0.92rem' } }, 'Support File Ready'),
              ReactRef.createElement('div', { style: { fontSize: '0.83rem', marginTop: 4 } },
                'File: ', ReactRef.createElement('strong', { 'data-testid': 'support-package-filename' }, generatedPkg.filename),
                ' • Size: ', ReactRef.createElement('strong', { 'data-testid': 'support-package-size' }, formatBytes(generatedPkg.sizeBytes))
              )
            ),
            ReactRef.createElement('div', {
              style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 8 }
            },
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-primary',
                'data-testid': 'support-download-btn',
                onClick: handleDownloadFile
              }, 'Download File'),
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-outline',
                'data-testid': 'support-whatsapp-btn',
                onClick: () => handleShareChannel('whatsapp'),
                style: { borderColor: '#16a34a', color: '#15803d', fontWeight: 600 }
              }, 'Send via WhatsApp'),
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-outline',
                'data-testid': 'support-email-btn',
                onClick: () => handleShareChannel('email'),
                style: { fontWeight: 600 }
              }, 'Send via Email')
            ),
            handoffNotice && ReactRef.createElement('div', {
              style: { fontSize: '0.8rem', color: 'var(--text-secondary, #4b5563)', background: '#f8fafc', padding: '8px 10px', borderRadius: 6, border: '1px solid var(--border, #e5e7eb)' }
            }, handoffNotice),
            ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 4 } },
              ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-ghost btn-sm',
                onClick: () => { setGeneratedPkg(null); setHandoffNotice(''); }
              }, 'Back'),
              typeof onClose === 'function' && ReactRef.createElement('button', {
                type: 'button',
                className: 'btn btn-ghost btn-sm',
                onClick: onClose
              }, 'Done')
            )
          ),

      showConsent && ReactRef.createElement('div', {
        'data-testid': 'support-consent-modal',
        style: {
          position: 'fixed', inset: 0, background: 'rgba(15,23,42,0.65)', backdropFilter: 'blur(3px)',
          display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 20500, padding: 16
        }
      },
        ReactRef.createElement('div', {
          className: 'card',
          style: { width: 'min(460px, 95vw)', padding: 20, borderRadius: 12, background: 'var(--bg-card, #fff)', color: 'var(--text, #111827)', display: 'flex', flexDirection: 'column', gap: 14 }
        },
          ReactRef.createElement('h4', { style: { margin: 0, fontSize: '1.05rem', fontWeight: 700 } }, 'Share Information with Support'),
          ReactRef.createElement('p', { style: { margin: 0, fontSize: '0.86rem', lineHeight: 1.5, color: 'var(--text-secondary, #4b5563)' } },
            'RupeeCRM will create an encrypted file containing your business data to help with support and recovery. You choose whether to share it.'),
          ReactRef.createElement('label', {
            style: { display: 'flex', alignItems: 'flex-start', gap: 8, fontSize: '0.85rem', fontWeight: 600, cursor: 'pointer' }
          },
            ReactRef.createElement('input', {
              type: 'checkbox',
              checked: consentChecked,
              onChange: e => setConsentChecked(e.target.checked),
              'data-testid': 'support-consent-checkbox',
              style: { marginTop: 2 }
            }),
            ReactRef.createElement('span', null, 'I agree to share my data with RupeeCRM Support.')
          ),
          ReactRef.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8 } },
            ReactRef.createElement('button', {
              type: 'button',
              className: 'btn btn-ghost btn-sm',
              'data-testid': 'support-consent-cancel-btn',
              disabled: generating,
              onClick: handleCancelConsent
            }, 'Cancel'),
            ReactRef.createElement('button', {
              type: 'button',
              className: 'btn btn-primary btn-sm',
              'data-testid': 'support-consent-continue-btn',
              disabled: !consentChecked || generating,
              onClick: handleGenerateAfterConsent
            }, generating ? 'Generating...' : 'Continue')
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
          maxWidth: 520,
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
          ReactRef.createElement('div', { style: { fontWeight: 700, fontSize: '1rem' } }, 'RupeeCRM Support'),
          ReactRef.createElement('button', {
            type: 'button',
            onClick: onClose,
            'aria-label': 'Close Support',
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
  window.buildRupeeSupportMessage = buildShareMessage;
  window.SupportCentrePanel = SupportCentrePanel;
  window.SupportCentreModal = SupportCentreModal;
  window.openRupeeSupportCentre = function (options) {
    window.dispatchEvent(new CustomEvent('rupeecrm:open-support-centre', { detail: options || {} }));
  };
})();
