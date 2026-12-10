(function (global) {
  'use strict';

  var ROOT_ID = 'rupeecrm-crash-recovery-root';
  var SUBMODAL_ID = 'rupeecrm-crash-submodal';
  var CRASH_TS_KEY = 'rupeecrm_last_crash_ts';
  var CRASH_COUNT_KEY = 'rupeecrm_crash_loop_count';
  var OFFICIAL_EMAIL = 'rupeecrm@gmail.com';
  var OFFICIAL_WHATSAPP = 'https://wa.me/918806390220';

  var lastDiagnostics = null;
  var activeHandlers = {
    openForgotPassword: null,
    openSupportCentre: null,
    openDeveloperAccess: null
  };

  function sanitizeText(input) {
    if (input == null) return '';
    var text = String(input);
    // Scrub tokens, passwords, PINs, OTPs, licence secrets
    text = text.replace(/(Bearer\s+)[A-Za-z0-9\-._~+/]+=*/gi, '$1[REDACTED]');
    text = text.replace(/((?:password|pin|otp|token|secret|auth|licenseKey|privateKey)\s*[:=]\s*)([^\s,;}"'&]+)/gi, '$1[REDACTED]');
    text = text.replace(/(X-Auth-Token|X-Feature-Lock-Token|Authorization)\s*[:=]\s*[^\s,;}"']+/gi, '$1: [REDACTED]');
    if (text.length > 500) {
      text = text.slice(0, 500) + '...';
    }
    return text;
  }

  function escapeHtml(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function classifyError(err, explicitCategory) {
    if (explicitCategory) return explicitCategory;
    var msg = (err && (err.message || String(err))) || '';
    var name = (err && err.name) || '';
    if (name === 'ReferenceError' || /\bis not defined\b/i.test(msg)) return 'RUNTIME_REFERENCE_ERROR';
    if (name === 'TypeError') return 'RUNTIME_TYPE_ERROR';
    if (/chunk|script|bootstrap|mount/i.test(msg)) return 'BOOTSTRAP_FAILURE';
    if (/network|failed to fetch|timed out|abort/i.test(msg)) return 'CONNECTIVITY_ERROR';
    return 'APPLICATION_RENDER_ERROR';
  }

  function detectAppVersion() {
    try {
      if (global.RUPEECRM_VERSION) return String(global.RUPEECRM_VERSION);
      var meta = document.querySelector('meta[name="rupeecrm-version"]');
      if (meta && meta.getAttribute('content')) return meta.getAttribute('content');
    } catch (e) {}
    return 'Desktop / Local';
  }

  function buildDiagnostics(err, info) {
    var rawMsg = (err && err.message) ? err.message : (err ? String(err) : 'Unexpected application error');
    var rawStack = (err && err.stack) ? String(err.stack) : '';
    var componentStack = (info && info.componentStack) ? String(info.componentStack) : '';
    var component = (info && info.component) || '';
    if (!component && componentStack) {
      var m = componentStack.match(/^\s*at\s+([A-Za-z0-9_$]+)/m);
      if (m) component = m[1];
    }
    return {
      category: classifyError(err, info && info.category),
      message: sanitizeText(rawMsg),
      timestamp: new Date().toISOString(),
      version: detectAppVersion(),
      component: component || 'ApplicationRoot',
      correlationId: (info && info.correlationId) || (err && err.requestId) || 'N/A',
      // Protected stack trace: never rendered in default customer view; only available via Developer Access
      _protectedStack: sanitizeText(rawStack || componentStack || 'No stack trace captured')
    };
  }

  function recordCrashLoopState() {
    var now = Date.now();
    var count = 1;
    try {
      var prevTs = Number(sessionStorage.getItem(CRASH_TS_KEY) || '0');
      var prevCount = Number(sessionStorage.getItem(CRASH_COUNT_KEY) || '0');
      if (prevTs && (now - prevTs) < 12000) {
        count = prevCount + 1;
      }
      sessionStorage.setItem(CRASH_TS_KEY, String(now));
      sessionStorage.setItem(CRASH_COUNT_KEY, String(count));
    } catch (e) {}
    return count;
  }

  function markHealthyMount() {
    try {
      var prevTs = Number(sessionStorage.getItem(CRASH_TS_KEY) || '0');
      if (prevTs && (Date.now() - prevTs) > 15000) {
        sessionStorage.removeItem(CRASH_COUNT_KEY);
      }
    } catch (e) {}
  }

  function closeSubmodal() {
    try {
      var el = document.getElementById(SUBMODAL_ID);
      if (el && el.parentNode) el.parentNode.removeChild(el);
    } catch (e) {}
  }

  function showSubmodal(title, bodyHtml) {
    closeSubmodal();
    var host = document.body || document.documentElement;
    var overlay = document.createElement('div');
    overlay.id = SUBMODAL_ID;
    overlay.setAttribute('role', 'dialog');
    overlay.setAttribute('aria-modal', 'true');
    overlay.style.cssText = [
      'position:fixed', 'inset:0', 'z-index:200020',
      'background:rgba(15,23,42,0.68)', 'backdrop-filter:blur(4px)',
      'display:flex', 'align-items:center', 'justify-content:center',
      'padding:16px', 'font-family:var(--font-sans, -apple-system, BlinkMacSystemFont, "Inter", sans-serif)'
    ].join(';');

    overlay.innerHTML = [
      '<div style="width:100%;max-width:480px;max-height:90vh;overflow-y:auto;background:var(--bg-card,#ffffff);color:var(--text,#0f172a);border:1px solid var(--border,#e2e8f0);border-radius:16px;box-shadow:0 24px 48px rgba(0,0,0,0.3);padding:22px 24px;box-sizing:border-box;">',
      '  <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:14px;border-bottom:1px solid var(--border,#e2e8f0);padding-bottom:10px;">',
      '    <strong style="font-size:1rem;font-weight:700;">' + escapeHtml(title) + '</strong>',
      '    <button type="button" data-rc-close="1" aria-label="Close" style="border:1px solid var(--border,#e2e8f0);background:transparent;color:var(--text-secondary,#64748b);border-radius:8px;width:30px;height:30px;cursor:pointer;font-weight:700;">✕</button>',
      '  </div>',
      '  <div data-rc-subbody="1">' + bodyHtml + '</div>',
      '</div>'
    ].join('');

    overlay.addEventListener('click', function (e) {
      if (e.target === overlay || (e.target && e.target.getAttribute && e.target.getAttribute('data-rc-close') === '1')) {
        closeSubmodal();
      }
    });
    host.appendChild(overlay);
    return overlay;
  }

  function openStandaloneForgotPassword() {
    var modal = showSubmodal('Forgot Password? — Account Recovery', [
      '<p style="margin:0 0 12px;font-size:0.86rem;line-height:1.5;color:var(--text-secondary,#475569);">',
      '  Check remote password recovery status or contact RupeeCRM Support to authorize a password/PIN reset.',
      '</p>',
      '<div id="rc-fp-status" style="padding:10px 12px;border-radius:8px;background:var(--bg-hover,#f8fafc);border:1px solid var(--border,#e2e8f0);font-size:0.82rem;margin-bottom:14px;">Checking recovery status...</div>',
      '<div style="display:flex;flex-direction:column;gap:8px;margin-bottom:14px;">',
      '  <div style="font-size:0.84rem;font-weight:600;">Email: ' + escapeHtml(OFFICIAL_EMAIL) + '</div>',
      '  <div style="font-size:0.84rem;font-weight:600;">WhatsApp: +91 88063 90220</div>',
      '</div>',
      '<div style="display:flex;gap:8px;flex-wrap:wrap;justify-content:flex-end;">',
      '  <button type="button" id="rc-fp-support" style="padding:8px 14px;border-radius:8px;border:1px solid var(--border,#cbd5e1);background:transparent;color:var(--text,#0f172a);font-weight:600;cursor:pointer;">Open Support Centre</button>',
      '  <a href="' + OFFICIAL_WHATSAPP + '" target="_blank" rel="noopener noreferrer" style="padding:8px 14px;border-radius:8px;background:#059669;color:#fff;font-weight:600;text-decoration:none;">WhatsApp Support</a>',
      '</div>'
    ].join(''));

    var btnSup = modal.querySelector('#rc-fp-support');
    if (btnSup) {
      btnSup.addEventListener('click', function () {
        closeSubmodal();
        triggerSupportCentre('Forgot password/PIN');
      });
    }

    var statusEl = modal.querySelector('#rc-fp-status');
    try {
      fetch('/api/auth/status')
        .then(function (r) { return r.ok ? r.json() : Promise.reject(new Error('HTTP ' + r.status)); })
        .then(function (st) {
          if (!statusEl) return;
          if (st && st.appPasswordSetupRequired) {
            statusEl.textContent = 'A password reset authorization is active. Reload RupeeCRM to complete setting your new Application Password.';
          } else {
            statusEl.textContent = 'Local authentication is active. Use Support Centre to generate a recovery support package or contact RupeeCRM Support.';
          }
        })
        .catch(function () {
          if (statusEl) {
            statusEl.textContent = 'Backend is currently unreachable. You can still contact RupeeCRM Support via Email or WhatsApp.';
          }
        });
    } catch (e) {
      if (statusEl) statusEl.textContent = 'Unable to check recovery status offline.';
    }
  }

  function openStandaloneSupportCentre(defaultCategory) {
    var cat = defaultCategory || 'Application error';
    var diagSummary = lastDiagnostics
      ? ('Category: ' + lastDiagnostics.category + ' | Component: ' + lastDiagnostics.component + ' | Message: ' + lastDiagnostics.message)
      : '';
    var modal = showSubmodal('Need Help? — Support Centre', [
      '<div style="display:flex;flex-direction:column;gap:10px;">',
      '  <label style="font-size:0.82rem;font-weight:600;">Issue Category</label>',
      '  <select id="rc-sup-cat" style="padding:8px 10px;border-radius:8px;border:1px solid var(--border,#cbd5e1);background:var(--bg-card,#fff);color:var(--text,#0f172a);">',
      '    <option value="Application error"' + (cat === 'Application error' ? ' selected' : '') + '>Application error</option>',
      '    <option value="Forgot password/PIN"' + (cat === 'Forgot password/PIN' ? ' selected' : '') + '>Forgot password/PIN</option>',
      '    <option value="Backup / Restore">Backup / Restore</option>',
      '    <option value="Other">Other</option>',
      '  </select>',
      '  <label style="font-size:0.82rem;font-weight:600;">Description</label>',
      '  <textarea id="rc-sup-desc" rows="3" placeholder="Briefly describe what happened..." style="padding:8px 10px;border-radius:8px;border:1px solid var(--border,#cbd5e1);background:var(--bg-card,#fff);color:var(--text,#0f172a);font-family:inherit;">' + escapeHtml(diagSummary) + '</textarea>',
      '  <label style="display:flex;align-items:flex-start;gap:8px;font-size:0.8rem;line-height:1.4;cursor:pointer;">',
      '    <input type="checkbox" id="rc-sup-consent" style="margin-top:3px;" />',
      '    <span>I consent to generate an encrypted RupeeCRM support package for troubleshooting. No passwords, PINs, or private licence keys are exposed in plain text.</span>',
      '  </label>',
      '  <div id="rc-sup-msg" style="display:none;padding:8px 10px;border-radius:8px;font-size:0.82rem;"></div>',
      '  <div style="display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap;margin-top:4px;">',
      '    <a href="mailto:' + OFFICIAL_EMAIL + '" style="padding:8px 12px;border-radius:8px;border:1px solid var(--border,#cbd5e1);color:var(--text,#0f172a);text-decoration:none;font-size:0.84rem;font-weight:600;">Email Support</a>',
      '    <button type="button" id="rc-sup-gen" style="padding:8px 14px;border-radius:8px;border:none;background:#059669;color:#fff;font-weight:600;cursor:pointer;">Generate Support Package</button>',
      '  </div>',
      '</div>'
    ].join(''));

    var genBtn = modal.querySelector('#rc-sup-gen');
    var msgEl = modal.querySelector('#rc-sup-msg');
    if (genBtn) {
      genBtn.addEventListener('click', function () {
        var consent = modal.querySelector('#rc-sup-consent');
        var catEl = modal.querySelector('#rc-sup-cat');
        var descEl = modal.querySelector('#rc-sup-desc');
        if (!consent || !consent.checked) {
          msgEl.style.display = 'block';
          msgEl.style.background = '#fef2f2';
          msgEl.style.color = '#b91c1c';
          msgEl.textContent = 'Please provide consent before generating the support package.';
          return;
        }
        genBtn.disabled = true;
        genBtn.textContent = 'Generating...';
        msgEl.style.display = 'none';
        fetch('/api/support/package', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            category: catEl ? catEl.value : 'Application error',
            description: descEl ? descEl.value : '',
            consentGiven: true
          })
        })
          .then(function (resp) {
            if (!resp.ok) {
              return resp.text().then(function (t) {
                throw new Error(t || ('HTTP ' + resp.status));
              });
            }
            var disp = resp.headers.get('Content-Disposition') || '';
            var fnMatch = disp.match(/filename="?([^";]+)"?/i);
            var filename = fnMatch ? fnMatch[1] : 'rupeecrm-support-package.txt';
            return resp.blob().then(function (blob) { return { blob: blob, filename: filename }; });
          })
          .then(function (res) {
            var url = URL.createObjectURL(res.blob);
            var a = document.createElement('a');
            a.href = url;
            a.download = res.filename;
            document.body.appendChild(a);
            a.click();
            document.body.removeChild(a);
            URL.revokeObjectURL(url);
            msgEl.style.display = 'block';
            msgEl.style.background = '#ecfdf5';
            msgEl.style.color = '#065f46';
            msgEl.textContent = 'Support package downloaded: ' + res.filename;
          })
          .catch(function (err) {
            msgEl.style.display = 'block';
            msgEl.style.background = '#fef2f2';
            msgEl.style.color = '#b91c1c';
            msgEl.textContent = 'Could not generate support package: ' + sanitizeText((err && err.message) || 'Backend unavailable');
          })
          .finally(function () {
            genBtn.disabled = false;
            genBtn.textContent = 'Generate Support Package';
          });
      });
    }
  }

  function openStandaloneDeveloperAccess() {
    var modal = showSubmodal('Developer Access — Protected Diagnostics', [
      '<p style="margin:0 0 10px;font-size:0.84rem;color:var(--text-secondary,#475569);line-height:1.45;">',
      '  Enter the Developer PIN to inspect protected crash diagnostics. Opening Developer Access does not unlock the business application or bypass security.',
      '</p>',
      '<form id="rc-dev-form" style="display:flex;flex-direction:column;gap:10px;">',
      '  <input type="password" id="rc-dev-pin" placeholder="Enter Developer PIN" autocomplete="off" style="padding:9px 12px;border-radius:8px;border:1px solid var(--border,#cbd5e1);background:var(--bg-card,#fff);color:var(--text,#0f172a);" />',
      '  <div id="rc-dev-err" style="display:none;padding:8px 10px;border-radius:8px;background:#fef2f2;color:#b91c1c;font-size:0.82rem;font-weight:600;"></div>',
      '  <div id="rc-dev-out" style="display:none;"></div>',
      '  <div style="display:flex;justify-content:flex-end;gap:8px;">',
      '    <button type="button" data-rc-close="1" style="padding:8px 14px;border-radius:8px;border:1px solid var(--border,#cbd5e1);background:transparent;color:var(--text,#0f172a);cursor:pointer;">Close</button>',
      '    <button type="submit" id="rc-dev-submit" style="padding:8px 16px;border-radius:8px;border:none;background:#059669;color:#fff;font-weight:600;cursor:pointer;">Unlock Diagnostics</button>',
      '  </div>',
      '</form>'
    ].join(''));

    var form = modal.querySelector('#rc-dev-form');
    var pinInput = modal.querySelector('#rc-dev-pin');
    var errEl = modal.querySelector('#rc-dev-err');
    var outEl = modal.querySelector('#rc-dev-out');
    var submitBtn = modal.querySelector('#rc-dev-submit');
    if (form) {
      form.addEventListener('submit', function (e) {
        e.preventDefault();
        errEl.style.display = 'none';
        var pin = pinInput ? pinInput.value.trim() : '';
        if (!pin) {
          errEl.style.display = 'block';
          errEl.textContent = 'Developer PIN is required.';
          return;
        }
        submitBtn.disabled = true;
        submitBtn.textContent = 'Verifying...';
        fetch('/api/system/developer-access/unlock', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ pin: pin })
        })
          .then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (data) {
              if (!r.ok || !data.unlocked) {
                throw new Error((data && (data.error || data.message)) || ('Verification failed (HTTP ' + r.status + ')'));
              }
              return data;
            });
          })
          .then(function () {
            outEl.style.display = 'block';
            var stackText = lastDiagnostics ? lastDiagnostics._protectedStack : 'No stack trace captured.';
            outEl.innerHTML = [
              '<div style="font-size:0.78rem;font-weight:700;margin-bottom:4px;color:#059669;">Developer Diagnostics Unlocked</div>',
              '<pre style="margin:0;padding:10px;border-radius:8px;background:#0f172a;color:#e2e8f0;font-size:0.74rem;max-height:180px;overflow:auto;white-space:pre-wrap;word-break:break-word;">' + escapeHtml(stackText) + '</pre>'
            ].join('');
          })
          .catch(function (err) {
            errEl.style.display = 'block';
            errEl.textContent = sanitizeText((err && err.message) || 'Developer verification failed.');
          })
          .finally(function () {
            submitBtn.disabled = false;
            submitBtn.textContent = 'Unlock Diagnostics';
          });
      });
    }
  }

  function triggerForgotPassword() {
    try {
      if (typeof activeHandlers.openForgotPassword === 'function') {
        activeHandlers.openForgotPassword(lastDiagnostics);
        return;
      }
      if (typeof global.openRupeeForgotPassword === 'function') {
        global.openRupeeForgotPassword(lastDiagnostics);
        return;
      }
    } catch (e) {}
    openStandaloneForgotPassword();
  }

  function triggerSupportCentre(categoryOverride) {
    try {
      if (typeof activeHandlers.openSupportCentre === 'function') {
        activeHandlers.openSupportCentre({ defaultCategory: categoryOverride || 'Application error', initialContext: lastDiagnostics });
        return;
      }
      if (typeof global.openRupeeSupportCentre === 'function') {
        global.openRupeeSupportCentre({ defaultCategory: categoryOverride || 'Application error', initialContext: lastDiagnostics });
        return;
      }
    } catch (e) {}
    openStandaloneSupportCentre(categoryOverride || 'Application error');
  }

  function triggerDeveloperAccess() {
    try {
      if (typeof activeHandlers.openDeveloperAccess === 'function') {
        activeHandlers.openDeveloperAccess(lastDiagnostics);
        return;
      }
      if (typeof global.openDeveloperAccessModal === 'function') {
        global.openDeveloperAccessModal();
        return;
      }
    } catch (e) {}
    openStandaloneDeveloperAccess();
  }

  function safeReload() {
    try {
      global.location.reload();
    } catch (e) {
      try { global.location.href = global.location.href; } catch (_) {}
    }
  }

  function renderRecoveryScreen(err, info) {
    lastDiagnostics = buildDiagnostics(err, info);
    var crashCount = recordCrashLoopState();

    var host = document.body || document.documentElement;
    if (!host) return;
    var existing = document.getElementById(ROOT_ID);
    if (existing && existing.parentNode) existing.parentNode.removeChild(existing);

    var container = document.createElement('div');
    container.id = ROOT_ID;
    container.setAttribute('role', 'alertdialog');
    container.setAttribute('aria-labelledby', 'rc-crash-heading');
    container.style.cssText = [
      'position:fixed', 'inset:0', 'z-index:200000',
      'min-height:100vh', 'overflow-y:auto',
      'background:linear-gradient(160deg, #0f172a 0%, #111827 60%, #064e3b 100%)',
      'color:#f8fafc', 'display:flex', 'flex-direction:column',
      'align-items:center', 'justify-content:center', 'padding:20px',
      'font-family:"Plus Jakarta Sans", "Inter", -apple-system, BlinkMacSystemFont, sans-serif',
      'box-sizing:border-box'
    ].join(';');

    var loopWarningHtml = crashCount > 1
      ? '<div style="margin-bottom:16px;padding:10px 14px;border-radius:10px;background:rgba(245,158,11,0.16);border:1px solid rgba(245,158,11,0.45);color:#fde68a;font-size:0.82rem;text-align:left;line-height:1.45;">The application encountered repeated errors after reloading. Your business data remains intact. Please use <strong>Need Help? — Support Centre</strong> or <strong>Developer Access</strong> below.</div>'
      : '';

    container.innerHTML = [
      '<div style="width:100%;max-width:520px;background:rgba(15,23,42,0.88);border:1px solid rgba(148,163,184,0.22);border-radius:18px;box-shadow:0 24px 60px rgba(0,0,0,0.45);overflow:hidden;">',
      '  <div style="display:flex;align-items:center;justify-content:space-between;padding:16px 24px;border-bottom:1px solid rgba(148,163,184,0.16);background:rgba(255,255,255,0.03);">',
      '    <div style="display:flex;align-items:center;gap:10px;">',
      '      <div style="width:32px;height:32px;border-radius:9px;background:#059669;display:flex;align-items:center;justify-content:center;font-weight:800;font-size:1rem;color:#fff;">₹</div>',
      '      <div>',
      '        <div style="font-weight:700;font-size:0.98rem;letter-spacing:-0.01em;">RupeeCRM</div>',
      '        <div style="font-size:0.72rem;color:#94a3b8;">Independent Recovery Mode</div>',
      '      </div>',
      '    </div>',
      '    <span style="padding:4px 10px;border-radius:999px;font-size:0.72rem;font-weight:700;background:rgba(239,68,68,0.18);color:#fca5a5;border:1px solid rgba(239,68,68,0.35);">Recovery Active</span>',
      '  </div>',
      '  <div style="padding:28px 24px;text-align:center;">',
      '    <div style="width:56px;height:56px;margin:0 auto 14px;border-radius:14px;background:rgba(245,158,11,0.14);border:1px solid rgba(245,158,11,0.35);display:flex;align-items:center;justify-content:center;font-size:1.75rem;">⚠️</div>',
      '    <h2 id="rc-crash-heading" style="margin:0 0 8px;font-size:1.38rem;font-weight:700;color:#ffffff;">Something went wrong</h2>',
      '    <p style="margin:0 0 18px;font-size:0.9rem;color:#cbd5e1;line-height:1.55;">An unexpected error interrupted the application view. Your company databases, invoices, and backups are completely safe.</p>',
      loopWarningHtml,
      '    <button type="button" id="rc-btn-reload" style="width:100%;padding:12px 20px;border-radius:10px;border:none;background:#059669;color:#ffffff;font-size:0.96rem;font-weight:700;cursor:pointer;margin-bottom:14px;">🔄 Reload Application</button>',
      '    <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(140px,1fr));gap:8px;margin-bottom:18px;">',
      '      <button type="button" id="rc-btn-forgot" style="padding:10px 12px;border-radius:9px;border:1px solid rgba(148,163,184,0.28);background:rgba(255,255,255,0.05);color:#e2e8f0;font-size:0.82rem;font-weight:600;cursor:pointer;">🔑 Forgot Password?</button>',
      '      <button type="button" id="rc-btn-support" style="padding:10px 12px;border-radius:9px;border:1px solid rgba(148,163,184,0.28);background:rgba(255,255,255,0.05);color:#e2e8f0;font-size:0.82rem;font-weight:600;cursor:pointer;">🛟 Need Help? Support</button>',
      '      <button type="button" id="rc-btn-dev" style="padding:10px 12px;border-radius:9px;border:1px solid rgba(148,163,184,0.28);background:rgba(255,255,255,0.05);color:#e2e8f0;font-size:0.82rem;font-weight:600;cursor:pointer;">🛠️ Developer Access</button>',
      '    </div>',
      '    <details style="text-align:left;background:rgba(0,0,0,0.32);border:1px solid rgba(148,163,184,0.18);border-radius:10px;padding:10px 14px;">',
      '      <summary style="cursor:pointer;font-size:0.8rem;font-weight:600;color:#94a3b8;">Technical Details</summary>',
      '      <div style="margin-top:10px;font-size:0.76rem;color:#cbd5e1;line-height:1.55;word-break:break-word;">',
      '        <div><strong>Category:</strong> ' + escapeHtml(lastDiagnostics.category) + '</div>',
      '        <div><strong>Module:</strong> ' + escapeHtml(lastDiagnostics.component) + '</div>',
      '        <div><strong>Version:</strong> ' + escapeHtml(lastDiagnostics.version) + '</div>',
      '        <div><strong>Time:</strong> ' + escapeHtml(lastDiagnostics.timestamp) + '</div>',
      '        <div><strong>Correlation ID:</strong> ' + escapeHtml(lastDiagnostics.correlationId) + '</div>',
      '        <div style="margin-top:6px;padding:8px;border-radius:6px;background:rgba(0,0,0,0.35);color:#fca5a5;font-family:monospace;">' + escapeHtml(lastDiagnostics.message) + '</div>',
      '      </div>',
      '    </details>',
      '  </div>',
      '</div>'
    ].join('');

    host.appendChild(container);

    var bind = function (id, fn) {
      var el = container.querySelector('#' + id);
      if (el) el.addEventListener('click', fn);
    };
    bind('rc-btn-reload', safeReload);
    bind('rc-btn-forgot', triggerForgotPassword);
    bind('rc-btn-support', function () { triggerSupportCentre('Application error'); });
    bind('rc-btn-dev', triggerDeveloperAccess);
  }

  // Bootstrap fatal-error capture (before React mounts)
  if (typeof global.addEventListener === 'function') {
    global.addEventListener('error', function (event) {
      if (!global.__rupeecrmMounted && event) {
        renderRecoveryScreen(event.error || new Error(event.message || 'Bootstrap script error'), {
          category: 'BOOTSTRAP_FAILURE',
          component: event.filename ? String(event.filename).split('/').pop() : 'Bootstrap'
        });
      }
    });
    global.addEventListener('unhandledrejection', function (event) {
      if (!global.__rupeecrmMounted && event) {
        var reason = event.reason;
        // Do not replace the app for ordinary API/HTTP errors
        if (reason && typeof reason.status === 'number') return;
        renderRecoveryScreen(reason || new Error('Unhandled startup rejection'), {
          category: 'BOOTSTRAP_FAILURE',
          component: 'BootstrapPromise'
        });
      }
    });
    global.addEventListener('rupeecrm:mounted', markHealthyMount);
  }

  global.RupeeCrashRecovery = {
    show: renderRecoveryScreen,
    captureReactError: function (error, errorInfo) {
      lastDiagnostics = buildDiagnostics(error, errorInfo || {});
      return lastDiagnostics;
    },
    getDiagnostics: function () { return lastDiagnostics; },
    sanitizeText: sanitizeText,
    classifyError: classifyError,
    registerHandlers: function (handlers) {
      if (handlers && typeof handlers === 'object') {
        if (handlers.openForgotPassword) activeHandlers.openForgotPassword = handlers.openForgotPassword;
        if (handlers.openSupportCentre) activeHandlers.openSupportCentre = handlers.openSupportCentre;
        if (handlers.openDeveloperAccess) activeHandlers.openDeveloperAccess = handlers.openDeveloperAccess;
      }
    },
    triggerForgotPassword: triggerForgotPassword,
    triggerSupportCentre: triggerSupportCentre,
    triggerDeveloperAccess: triggerDeveloperAccess,
    reload: safeReload
  };
})(typeof window !== 'undefined' ? window : globalThis);
