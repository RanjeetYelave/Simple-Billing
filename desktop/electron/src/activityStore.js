/**
 * Offline-first Activity diagnostic store for Electron main process.
 * Reads and writes rotating JSONL files in <dataDir>/diagnostics/activity/
 * independently of Spring Boot or H2 database availability.
 */
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const os = require('os');

const DEVELOPER_PIN_HASH = '888df25ae35772424a560c7152a1de794440e0ea5cfee62828333a456a506e05';
const ELECTRON_FILE = 'activity-electron.jsonl';
const MAX_FILE_BYTES = 10 * 1024 * 1024;
const MAX_TOTAL_BYTES = 100 * 1024 * 1024;
const REDACTED = '***REDACTED***';

const SENSITIVE_KEYS = new Set([
  'password', 'pwd', 'pass', 'pin', 'otp', 'secret', 'token', 'apikey', 'api_key',
  'authorization', 'auth', 'cookie', 'set-cookie', 'x-auth-token', 'x-employee-pin',
  'x-master-password', 'x-diagnostic-key', 'licensekey', 'licencekey', 'license_key',
  'licence_key', 'pat', 'githubpat', 'github_pat', 'privatekey', 'private_key',
  'signingkey', 'signing_key', 'masterkey', 'master_key', 'masterpassword',
  'master_password', 'diagnostickey', 'clearancekey', 'bottoken', 'bot_token',
  'telegramtoken', 'telegram_token', 'cardnumber', 'cvv', 'upipin', 'bankaccount',
  'accountnumber', 'sessionid', 'jsessionid', 'credential', 'credentials'
]);

function isSensitiveKey(key) {
  if (!key) return false;
  const lower = String(key).trim().toLowerCase();
  if (SENSITIVE_KEYS.has(lower)) return true;
  return lower.includes('password') || lower.includes('secret') || lower.includes('token')
    || lower.includes('apikey') || lower.includes('api_key') || lower.includes('privatekey')
    || lower.includes('signingkey') || lower.includes('licensekey') || lower.includes('licencekey')
    || lower.endsWith('pin') || lower.endsWith('otp');
}

function sanitizeText(text) {
  if (text === null || text === undefined) return text;
  let clean = String(text);
  clean = clean.replace(/Saidarshan\*1/gi, REDACTED);
  clean = clean.replace(/(bearer\s+)[a-zA-Z0-9._-]+/gi, '$1' + REDACTED);
  clean = clean.replace(/\beyJ[a-zA-Z0-9_-]{10,}\.[a-zA-Z0-9_-]{10,}\.[a-zA-Z0-9_-]+\b/g, REDACTED);
  clean = clean.replace(/\b\d{7,12}:[A-Za-z0-9_•*-]{8,}\b/g, REDACTED);
  clean = clean.replace(/\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{10,}\b/g, REDACTED);
  clean = clean.replace(/("?)(password|pwd|secret|pin|otp|masterKey|masterPassword|diagnosticKey|clearanceKey|token|apiKey|authorization|licenseKey|licenceKey|botToken|pat|privateKey|signingKey)("?)\s*[:=]\s*"?([^"\s,;}{&]+)"?/gi, `$1$2$3=${REDACTED}`);
  clean = clean.replace(/\b(?:\d[ -]*?){13,16}\b/g, '***CARD_REDACTED***');
  return clean;
}

function sanitizeValue(val, depth = 0) {
  if (val === null || val === undefined) return val;
  if (depth > 10) return '[depth-limit]';
  if (typeof val === 'string') {
    const s = sanitizeText(val);
    return s.length > 2048 ? s.slice(0, 2048) + '...[truncated]' : s;
  }
  if (Array.isArray(val)) {
    return val.slice(0, 50).map(item => sanitizeValue(item, depth + 1));
  }
  if (typeof val === 'object') {
    const out = {};
    for (const [k, v] of Object.entries(val)) {
      out[k] = isSensitiveKey(k) ? REDACTED : sanitizeValue(v, depth + 1);
    }
    return out;
  }
  return val;
}

function verifyDeveloperPinOffline(pin) {
  if (!pin || typeof pin !== 'string') return false;
  try {
    const digest = crypto.createHash('sha256').update(pin.trim(), 'utf8').digest();
    const expected = Buffer.from(DEVELOPER_PIN_HASH, 'hex');
    return digest.length === expected.length && crypto.timingSafeEqual(digest, expected);
  } catch (_) {
    return false;
  }
}

function createActivityStore({ dataDir, appVersion }) {
  const activityDir = path.join(dataDir, 'diagnostics', 'activity');
  const configPath = path.join(activityDir, 'recording-config.json');
  let recordingEnabled = true;
  let seqCounter = 0;

  try {
    if (fs.existsSync(configPath)) {
      const cfg = JSON.parse(fs.readFileSync(configPath, 'utf8'));
      if (cfg && typeof cfg.recordingEnabled === 'boolean') {
        recordingEnabled = cfg.recordingEnabled;
      }
    }
  } catch (_) {}

  function setRecordingEnabled(v) {
    recordingEnabled = Boolean(v);
    try {
      fs.mkdirSync(activityDir, { recursive: true });
      fs.writeFileSync(configPath, JSON.stringify({ recordingEnabled }), 'utf8');
    } catch (_) {}
    return recordingEnabled;
  }

  function ensureDir() {
    try {
      fs.mkdirSync(activityDir, { recursive: true });
    } catch (_) {}
  }

  function newEventId() {
    return 'evt_' + crypto.randomBytes(6).toString('hex');
  }

  function newTraceId() {
    return crypto.randomBytes(4).toString('hex');
  }

  function listActivityFiles() {
    try {
      if (!fs.existsSync(activityDir)) return [];
      return fs.readdirSync(activityDir)
        .filter(n => n.startsWith('activity-') && n.endsWith('.jsonl'))
        .map(n => {
          const full = path.join(activityDir, n);
          let mtimeMs = 0;
          let size = 0;
          try {
            const st = fs.statSync(full);
            mtimeMs = st.mtimeMs;
            size = st.size;
          } catch (_) {}
          return { name: n, path: full, mtimeMs, size };
        })
        .sort((a, b) => a.mtimeMs - b.mtimeMs);
    } catch (_) {
      return [];
    }
  }

  function enforceTotalSizeCap() {
    try {
      const files = listActivityFiles();
      let total = files.reduce((acc, f) => acc + f.size, 0);
      for (const f of files) {
        if (total <= MAX_TOTAL_BYTES) break;
        if (f.name === 'activity-current.jsonl' || f.name === ELECTRON_FILE) continue;
        try {
          fs.unlinkSync(f.path);
          total -= f.size;
        } catch (_) {}
      }
    } catch (_) {}
  }

  function record(rawEvt) {
    if (!recordingEnabled || !rawEvt) return null;
    try {
      ensureDir();
      const now = rawEvt.timestampMs && rawEvt.timestampMs > 0 ? rawEvt.timestampMs : Date.now();
      const evt = sanitizeValue({
        sequence: rawEvt.sequence || (++seqCounter),
        eventId: rawEvt.eventId || newEventId(),
        traceId: rawEvt.traceId || newTraceId(),
        parentEventId: rawEvt.parentEventId || undefined,
        timestampMs: now,
        timestampIso: rawEvt.timestampIso || new Date(now).toISOString(),
        source: rawEvt.source || 'ELECTRON',
        category: rawEvt.category || 'LIFECYCLE',
        component: rawEvt.component || 'ElectronMain',
        operation: rawEvt.operation || 'UnknownOperation',
        method: rawEvt.method || undefined,
        endpoint: rawEvt.endpoint || undefined,
        status: rawEvt.status || 'SUCCESS',
        httpStatus: rawEvt.httpStatus || undefined,
        durationMs: typeof rawEvt.durationMs === 'number' ? rawEvt.durationMs : undefined,
        processInfo: rawEvt.processInfo || `electron:${process.pid}`,
        exceptionClass: rawEvt.exceptionClass || undefined,
        errorMessage: rawEvt.errorMessage || undefined,
        stackTrace: rawEvt.stackTrace || undefined,
        metadata: rawEvt.metadata || undefined,
        incomplete: rawEvt.incomplete || undefined
      });

      const target = path.join(activityDir, ELECTRON_FILE);
      try {
        if (fs.existsSync(target)) {
          const st = fs.statSync(target);
          if (st.size >= MAX_FILE_BYTES) {
            fs.renameSync(target, path.join(activityDir, `activity-electron-${Date.now()}.jsonl`));
          } else if (st.size > 0) {
            const fd = fs.openSync(target, 'r');
            const buf = Buffer.alloc(1);
            fs.readSync(fd, buf, 0, 1, st.size - 1);
            fs.closeSync(fd);
            if (buf[0] !== 10) { // '\n'
              fs.appendFileSync(target, '\n', 'utf8');
            }
          }
        }
      } catch (_) {}

      fs.appendFileSync(target, JSON.stringify(evt) + '\n', 'utf8');
      enforceTotalSizeCap();
      return evt;
    } catch (_) {
      return null;
    }
  }

  function detectAbruptTerminationOnStartup() {
    try {
      const target = path.join(activityDir, ELECTRON_FILE);
      if (!fs.existsSync(target)) return;
      const lines = fs.readFileSync(target, 'utf8').trim().split('\n').slice(-40);
      const parsed = [];
      for (const line of lines) {
        try { parsed.push(JSON.parse(line)); } catch (_) {}
      }
      if (parsed.length === 0) return;
      const hasCleanShutdown = parsed.some(e => e.operation === 'AppShutdown' && e.category === 'LIFECYCLE');
      const last = parsed[parsed.length - 1];
      if (!hasCleanShutdown && last.operation !== 'AppStartup') {
        record({
          traceId: last.traceId || newTraceId(),
          parentEventId: last.eventId,
          source: 'ELECTRON',
          category: 'LIFECYCLE',
          component: 'CrashRecovery',
          operation: 'IncompleteSessionDetected',
          status: 'INCOMPLETE',
          incomplete: true,
          errorMessage: 'Previous RupeeCRM desktop session did not terminate cleanly.'
        });
      }
    } catch (_) {}
  }

  function readRecentEvents(maxEvents = 2000) {
    const all = [];
    const files = listActivityFiles();
    for (let i = files.length - 1; i >= 0 && all.length < maxEvents; i--) {
      try {
        const content = fs.readFileSync(files[i].path, 'utf8');
        const lines = content.split('\n');
        for (let j = lines.length - 1; j >= 0 && all.length < maxEvents; j--) {
          const line = lines[j].trim();
          if (!line) continue;
          try {
            all.push(JSON.parse(line));
          } catch (_) {
            // Gracefully ignore truncated line from abrupt crash
          }
        }
      } catch (_) {}
    }
    all.sort((a, b) => ((b.timestampMs || 0) - (a.timestampMs || 0)) || ((b.sequence || 0) - (a.sequence || 0)));
    return all;
  }

  function matchesFilter(e, f) {
    if (!f || f === 'ALL') return true;
    switch (f) {
      case 'REQUESTS': return e.category === 'REQUEST';
      case 'ERRORS': return e.status === 'FAILURE' || e.status === 'ROLLBACK' || e.status === 'INCOMPLETE';
      case 'WARNINGS': return e.status === 'WARNING';
      case 'BACKGROUND': return e.category === 'BACKGROUND';
      case 'FRONTEND': return e.source === 'FRONTEND';
      case 'BACKEND': return e.source === 'BACKEND';
      case 'ELECTRON': return e.source === 'ELECTRON';
      default: return true;
    }
  }

  function queryEvents({ filter = 'ALL', status = 'ALL', search = '', sinceMs = null, page = 0, size = 50 } = {}) {
    const recent = readRecentEvents(2000);
    const f = String(filter || 'ALL').toUpperCase();
    const st = String(status || 'ALL').toUpperCase();
    const q = String(search || '').trim().toLowerCase();

    const filtered = recent.filter(e => {
      if (sinceMs && sinceMs > 0 && (e.timestampMs || 0) < sinceMs) return false;
      if (st !== 'ALL' && String(e.status || '').toUpperCase() !== st) return false;
      if (!matchesFilter(e, f)) return false;
      if (q) {
        const hay = [e.operation, e.endpoint, e.component, e.traceId, e.eventId, e.errorMessage, e.exceptionClass]
          .filter(Boolean).join(' ').toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    const errorCount = filtered.filter(e => e.status === 'FAILURE' || e.status === 'ROLLBACK' || e.status === 'INCOMPLETE').length;
    const durations = filtered.map(e => e.durationMs).filter(d => typeof d === 'number' && d >= 0);
    const avgDurationMs = durations.length > 0 ? Math.round(durations.reduce((a, b) => a + b, 0) / durations.length) : 0;

    const safePage = Math.max(0, Number(page) || 0);
    const safeSize = Math.max(1, Math.min(200, Number(size) || 50));
    const from = Math.min(safePage * safeSize, filtered.length);
    const to = Math.min(from + safeSize, filtered.length);

    return {
      events: filtered.slice(from, to),
      totalCount: filtered.length,
      errorCount,
      avgDurationMs,
      page: safePage,
      size: safeSize,
      recordingEnabled,
      offlineMode: true,
      storageBytes: listActivityFiles().reduce((acc, file) => acc + file.size, 0)
    };
  }

  function getTrace(traceId) {
    if (!traceId) return { traceId, events: [], logs: [], incomplete: false };
    const events = readRecentEvents(3000)
      .filter(e => e.traceId === traceId)
      .sort((a, b) => (a.timestampMs || 0) - (b.timestampMs || 0));
    return {
      traceId,
      events,
      logs: [],
      incomplete: events.some(e => e.incomplete || e.status === 'INCOMPLETE')
    };
  }

  function exportPackage({ scope = 'full', eventId = null, traceId = null } = {}) {
    const recent = readRecentEvents(2000);
    let selected;
    if (scope === 'event' && eventId) {
      selected = recent.filter(e => e.eventId === eventId);
    } else if (scope === 'trace' && traceId) {
      selected = recent.filter(e => e.traceId === traceId).sort((a, b) => (a.timestampMs || 0) - (b.timestampMs || 0));
    } else if (scope === 'errors') {
      selected = recent.filter(e => e.status === 'FAILURE' || e.status === 'ROLLBACK' || e.status === 'INCOMPLETE');
    } else {
      selected = recent.slice(0, 1000);
    }
    const safeEvents = selected.map(e => sanitizeValue(e));
    return {
      format: 'rupeecrm-diagnostic-package-v1',
      exportedAt: new Date().toISOString(),
      offlineExport: true,
      scope,
      appVersion: appVersion || 'unknown',
      osName: os.platform(),
      osRelease: os.release(),
      arch: os.arch(),
      incompleteTraceCount: safeEvents.filter(e => e.incomplete || e.status === 'INCOMPLETE').length,
      eventCount: safeEvents.length,
      events: safeEvents,
      correlatedLogs: []
    };
  }

  function clearAll() {
    for (const f of listActivityFiles()) {
      try { fs.unlinkSync(f.path); } catch (_) {}
    }
  }

  return {
    activityDir,
    record,
    detectAbruptTerminationOnStartup,
    queryEvents,
    getTrace,
    exportPackage,
    clearAll,
    setRecordingEnabled,
    isRecordingEnabled: () => recordingEnabled
  };
}

module.exports = {
  createActivityStore,
  verifyDeveloperPinOffline,
  sanitizeText,
  sanitizeValue,
  isSensitiveKey
};
