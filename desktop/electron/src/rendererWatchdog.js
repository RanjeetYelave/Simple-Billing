/**
 * Renderer failure detection and bounded mount watchdog for RupeeCRM Electron main process.
 * Detects JS syntax/runtime errors that leave #root empty, renderer crashes, and fatal load failures,
 * surfacing a recoverable diagnostic page instead of a silent blank white window.
 */

function sanitizeDiagnosticText(text) {
  if (!text) return '';
  return String(text)
    .replace(/(token|password|pwd|secret|pin|key|authorization)\s*[:=]\s*[^\s,;}{&]+/gi, '$1=***REDACTED***')
    .replace(/\b\d{7,12}:[A-Za-z0-9_•*-]{8,}\b/g, '***REDACTED_TOKEN***')
    .slice(0, 320);
}

function escapeHtml(str) {
  return String(str || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function buildRecoveryHtml({ appUrl, appVersion, failure }) {
  const kind = escapeHtml((failure && failure.kind) || 'RENDERER_FAILURE');
  const detail = escapeHtml(sanitizeDiagnosticText((failure && failure.summary) || 'The application UI did not finish mounting.'));
  const errors = Array.isArray(failure && failure.errors) ? failure.errors : [];
  const errorBlock = errors.length > 0
    ? errors.map(e => `<li>${escapeHtml(sanitizeDiagnosticText(e))}</li>`).join('')
    : '<li>No additional renderer console error was captured.</li>';

  const safeReloadUrl = `${appUrl}?v=${encodeURIComponent(appVersion || '1.0.0')}&retry=1`;

  return `<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8" />
  <title>RupeeCRM - Startup Recovery</title>
  <style>
    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0f172a; color: #f8fafc; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; padding: 24px; box-sizing: border-box; }
    .card { background: #1e293b; border: 1px solid rgba(248, 113, 113, 0.35); border-radius: 16px; padding: 28px 32px; max-width: 560px; width: 100%; box-shadow: 0 20px 40px rgba(0,0,0,0.45); }
    h2 { margin: 0 0 8px; font-size: 1.3rem; color: #fca5a5; }
    p { margin: 0 0 14px; color: #cbd5e1; font-size: 0.92rem; line-height: 1.5; }
    .meta { font-size: 0.8rem; color: #94a3b8; margin-bottom: 12px; font-family: ui-monospace, Menlo, monospace; }
    ul { margin: 0 0 20px; padding-left: 18px; color: #e2e8f0; font-size: 0.82rem; font-family: ui-monospace, Menlo, monospace; background: #0f172a; border-radius: 8px; padding: 12px 14px 12px 28px; border: 1px solid #334155; }
    li { margin-bottom: 4px; word-break: break-word; }
    .actions { display: flex; gap: 10px; flex-wrap: wrap; }
    .btn { background: #059669; color: #fff; border: none; border-radius: 8px; padding: 10px 18px; font-size: 0.9rem; font-weight: 600; cursor: pointer; text-decoration: none; display: inline-flex; align-items: center; }
    .btn:hover { background: #10b981; }
    .btn-outline { background: transparent; border: 1px solid #475569; color: #e2e8f0; }
    .btn-outline:hover { background: rgba(255,255,255,0.06); }
  </style>
</head>
<body>
  <div class="card">
    <h2>RupeeCRM Could Not Render the Interface</h2>
    <p>${detail}</p>
    <div class="meta">Diagnostic Code: ${kind} · Version: ${escapeHtml(appVersion || 'unknown')}</div>
    <ul>${errorBlock}</ul>
    <div style="margin: 0 0 18px; padding: 12px 14px; border-radius: 10px; background: #0f172a; border: 1px solid #334155; font-size: 0.84rem; color: #cbd5e1;">
      <div style="font-weight: 700; color: #f8fafc; margin-bottom: 8px;">Need Help? RupeeCRM Support</div>
      <div style="display: flex; gap: 10px; flex-wrap: wrap;">
        <a class="btn btn-outline" href="mailto:rupeecrm@gmail.com?subject=${encodeURIComponent('RupeeCRM Support Request - Startup Issue (' + (appVersion || 'unknown') + ')')}&body=${encodeURIComponent('Hello RupeeCRM Support Team,\n\nIssue Category: Installation or update issue\nDiagnostic Code: ' + ((failure && failure.kind) || 'RENDERER_FAILURE') + '\nApplication Version: ' + (appVersion || 'unknown') + '\n\nPlease help resolve this startup issue.')}">Email Support</a>
        <a class="btn btn-outline" href="https://wa.me/918806390220?text=${encodeURIComponent('Hello RupeeCRM Support Team,\n\nIssue Category: Installation or update issue\nDiagnostic Code: ' + ((failure && failure.kind) || 'RENDERER_FAILURE') + '\nApplication Version: ' + (appVersion || 'unknown'))}" target="_blank" rel="noopener noreferrer">WhatsApp Support</a>
      </div>
    </div>
    <div class="actions">
      <button class="btn" onclick="location.href=${JSON.stringify(safeReloadUrl)}">Retry / Reload RupeeCRM</button>
      <button class="btn btn-outline" data-testid="developer-access-btn" onclick="window.rupeeDesktop && window.rupeeDesktop.developerAccess && window.rupeeDesktop.developerAccess.openWindow()">🛠️ Developer Access</button>
      <a class="btn btn-outline" href="/recovery.html">Open Recovery Console</a>
    </div>
  </div>
</body>
</html>`;
}

function createRendererWatchdog({ timeoutMs = 12000, onFailure }) {
  let watchdogTimer = null;
  let probeTimers = [];
  let mountConfirmed = false;
  let recoveryTriggered = false;
  const recentErrors = [];

  function clearTimers() {
    if (watchdogTimer) {
      clearTimeout(watchdogTimer);
      watchdogTimer = null;
    }
    for (const t of probeTimers) {
      clearTimeout(t);
    }
    probeTimers = [];
  }

  function recordConsoleError(level, message, sourceId, line) {
    if (level < 2) return;
    const loc = sourceId ? ` (${String(sourceId).split('/').pop()}:${line || 0})` : '';
    recentErrors.push(sanitizeDiagnosticText(`${message || 'Renderer error'}${loc}`));
    if (recentErrors.length > 8) recentErrors.shift();
  }

  function triggerFailure(failure) {
    if (recoveryTriggered || mountConfirmed) return;
    recoveryTriggered = true;
    clearTimers();
    if (typeof onFailure === 'function') {
      onFailure({
        ...failure,
        errors: recentErrors.slice()
      });
    }
  }

  function isAppUrl(url) {
    if (!url) return false;
    const lower = String(url).toLowerCase();
    if (lower.startsWith('data:') || lower.includes('/recovery.html')) return false;
    return lower.startsWith('http://localhost') || lower.startsWith('http://127.0.0.1');
  }

  function onDidFinishLoad(url, inspectMountFn) {
    if (!isAppUrl(url)) return;
    clearTimers();
    mountConfirmed = false;
    recoveryTriggered = false;

    const runProbe = async () => {
      if (mountConfirmed || recoveryTriggered) return;
      try {
        const mounted = await inspectMountFn();
        if (mounted) {
          mountConfirmed = true;
          clearTimers();
        }
      } catch (e) {
        // Ignore transient probe errors until final timeout
      }
    };

    const probeDelays = [500, 2000, 5000].filter(d => d < timeoutMs);
    for (const delay of probeDelays) {
      probeTimers.push(setTimeout(runProbe, delay));
    }

    watchdogTimer = setTimeout(async () => {
      if (mountConfirmed || recoveryTriggered) return;
      try {
        const mounted = await inspectMountFn();
        if (mounted) {
          mountConfirmed = true;
          clearTimers();
          return;
        }
      } catch (e) {
        recordConsoleError(3, e && e.message ? e.message : 'Mount probe failed', '', 0);
      }
      triggerFailure({
        kind: 'MOUNT_TIMEOUT',
        summary: 'The RupeeCRM user interface did not mount within the startup window (possible JavaScript syntax or initialization error).'
      });
    }, timeoutMs);
  }

  function onRenderProcessGone(reason, exitCode) {
    mountConfirmed = false;
    triggerFailure({
      kind: 'RENDERER_CRASH',
      summary: `The RupeeCRM renderer process exited unexpectedly (reason: ${reason || 'unknown'}, code: ${exitCode ?? 'n/a'}).`
    });
  }

  function onNonNetworkLoadFail(errorCode, errorDescription, validatedURL) {
    if (errorCode === -3 || errorCode === -102 || errorCode === -105 || errorCode === -106) return;
    if (!isAppUrl(validatedURL)) return;
    triggerFailure({
      kind: 'LOAD_FAILED',
      summary: `Failed to load RupeeCRM frontend (${errorDescription || 'unknown error'}, code ${errorCode}).`
    });
  }

  function reset() {
    clearTimers();
    mountConfirmed = false;
    recoveryTriggered = false;
  }

  return {
    recordConsoleError,
    onDidFinishLoad,
    onRenderProcessGone,
    onNonNetworkLoadFail,
    reset,
    isMountConfirmed: () => mountConfirmed,
    isRecoveryTriggered: () => recoveryTriggered
  };
}

module.exports = {
  createRendererWatchdog,
  buildRecoveryHtml,
  sanitizeDiagnosticText
};
