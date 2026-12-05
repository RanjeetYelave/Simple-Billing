/**
 * RupeeCRM Developer Access — Activity Diagnostic Centre & Universal Diagnostic Modal
 * Works online (via Spring Boot /api/system/activity) and offline (via Electron IPC fallback).
 */
(function (global) {
  'use strict';

  const React = global.React;
  if (!React) return;
  const { useState, useEffect, useMemo, useCallback, useRef } = React;

  const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

  function formatActivityTimestamp(timestampMs, timestampIso) {
    const ms = (typeof timestampMs === 'number' && timestampMs > 0)
      ? timestampMs
      : (timestampIso ? Date.parse(timestampIso) : NaN);
    if (!ms || Number.isNaN(ms)) return '-';
    const d = new Date(ms);
    const day = String(d.getDate()).padStart(2, '0');
    const mon = MONTHS[d.getMonth()] || 'Jan';
    const yr = d.getFullYear();
    const h24 = d.getHours();
    const ampm = h24 >= 12 ? 'PM' : 'AM';
    const h12 = String(h24 % 12 || 12).padStart(2, '0');
    const min = String(d.getMinutes()).padStart(2, '0');
    const sec = String(d.getSeconds()).padStart(2, '0');
    const milli = String(d.getMilliseconds()).padStart(3, '0');
    return `${day}-${mon}-${yr} ${h12}:${min}:${sec}.${milli} ${ampm}`;
  }

  // ── 1. Frontend Activity Collector (API, JS Exceptions, Promise Rejections) ──
  const clientQueue = [];
  let flushTimer = null;

  function genId(prefix, len) {
    const chars = '0123456789abcdef';
    let out = prefix || '';
    for (let i = 0; i < (len || 8); i++) {
      out += chars[Math.floor(Math.random() * 16)];
    }
    return out;
  }

  function sanitizeClientStr(val) {
    if (val === null || val === undefined) return val;
    return String(val)
      .replace(/(token|password|pwd|secret|pin|key|authorization)\s*[:=]\s*[^\s,;}{&]+/gi, '$1=***REDACTED***')
      .slice(0, 1024);
  }

  function flushClientQueue() {
    if (clientQueue.length === 0) return;
    const batch = clientQueue.splice(0, 25);
    const origin = global.location && global.location.origin ? global.location.origin : '';
    const isHttp = origin.startsWith('http://') || origin.startsWith('https://');
    if (isHttp && typeof global.fetch === 'function') {
      global.fetch(`${origin}/api/system/activity/client`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(batch),
        keepalive: true
      }).catch(() => {
        if (global.rupeeDesktop && global.rupeeDesktop.activity && global.rupeeDesktop.activity.record) {
          global.rupeeDesktop.activity.record(batch).catch(() => {});
        }
      });
    } else if (global.rupeeDesktop && global.rupeeDesktop.activity && global.rupeeDesktop.activity.record) {
      global.rupeeDesktop.activity.record(batch).catch(() => {});
    }
  }

  function recordClientEvent(evt) {
    try {
      if (!evt) return;
      const url = evt.endpoint || '';
      if (url.includes('/api/system/activity') || url.includes('/api/system/developer-access') || url.includes('/api/health')) {
        return;
      }
      const opGroup = (typeof API !== 'undefined' && API._activeOpGroup) ? API._activeOpGroup : null;
      clientQueue.push({
        eventId: evt.eventId || genId('evt_', 12),
        traceId: evt.traceId || genId('', 8),
        groupId: evt.groupId || (opGroup && opGroup.id) || undefined,
        operationGroup: evt.operationGroup || (opGroup && opGroup.name) || undefined,
        timestampMs: Date.now(),
        timestampIso: new Date().toISOString(),
        source: 'FRONTEND',
        category: evt.category || 'UI',
        component: evt.component || 'FrontendUI',
        operation: sanitizeClientStr(evt.operation || 'ClientAction'),
        method: evt.method || undefined,
        endpoint: sanitizeClientStr(evt.endpoint || undefined),
        status: evt.status || 'SUCCESS',
        httpStatus: evt.httpStatus || undefined,
        durationMs: typeof evt.durationMs === 'number' ? Math.round(evt.durationMs) : undefined,
        errorMessage: evt.errorMessage ? sanitizeClientStr(evt.errorMessage) : undefined,
        stackTrace: evt.stackTrace ? sanitizeClientStr(evt.stackTrace) : undefined
      });
      if (clientQueue.length > 100) clientQueue.shift();
      if (!flushTimer) {
        flushTimer = setTimeout(() => {
          flushTimer = null;
          flushClientQueue();
        }, 1000);
      }
    } catch (_) {}
  }

  global.__rupeeActivityRecorder = {
    newTraceId: () => genId('', 8),
    record: recordClientEvent,
    flush: flushClientQueue,
    formatTimestamp: formatActivityTimestamp
  };

  if (!global.__rupeeActivityErrorListenersAttached) {
    global.__rupeeActivityErrorListenersAttached = true;
    global.addEventListener('error', (event) => {
      recordClientEvent({
        category: 'EXCEPTION',
        component: 'WindowError',
        operation: 'UncaughtJavaScriptError',
        status: 'FAILURE',
        errorMessage: event && (event.message || 'Uncaught JS error') + (event.filename ? ` (${event.filename.split('/').pop()}:${event.lineno || 0})` : ''),
        stackTrace: event && event.error && event.error.stack ? event.error.stack : undefined
      });
    });
    global.addEventListener('unhandledrejection', (event) => {
      const reason = event && event.reason;
      recordClientEvent({
        category: 'EXCEPTION',
        component: 'PromiseRejection',
        operation: 'UnhandledPromiseRejection',
        status: 'FAILURE',
        errorMessage: reason ? (reason.message || String(reason)) : 'Unhandled promise rejection',
        stackTrace: reason && reason.stack ? reason.stack : undefined
      });
    });
  }

  // ── 2. Transport Abstraction (Backend API with Electron Offline Fallback) ──
  async function fetchActivityTransport(path, options) {
    const origin = global.location && global.location.origin ? global.location.origin : '';
    if (origin.startsWith('http://') || origin.startsWith('https://')) {
      try {
        const res = await global.fetch(`${origin}${path}`, options);
        if (res.ok) return await res.json();
        const errBody = await res.json().catch(() => ({}));
        const err = new Error(errBody.error || `HTTP ${res.status}`);
        err.status = res.status;
        throw err;
      } catch (e) {
        if (e && (e.status === 401 || e.status === 403)) throw e;
      }
    }
    throw new Error('BACKEND_UNAVAILABLE');
  }

  const ActivityApi = {
    async getDevStatus() {
      try {
        return await fetchActivityTransport('/api/system/developer-access/status');
      } catch (e) {
        if (global.rupeeDesktop && global.rupeeDesktop.developerAccess) {
          return await global.rupeeDesktop.developerAccess.status();
        }
        throw e;
      }
    },
    async verifyDevPin(pin) {
      try {
        return await fetchActivityTransport('/api/system/developer-access/verify', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ pin })
        });
      } catch (e) {
        if (e && (e.status === 401 || e.status === 403)) throw e;
        if (global.rupeeDesktop && global.rupeeDesktop.developerAccess) {
          return await global.rupeeDesktop.developerAccess.verify(pin);
        }
        throw e;
      }
    },
    async lockDev() {
      try {
        await fetchActivityTransport('/api/system/developer-access/lock', { method: 'POST' });
      } catch (_) {}
      if (global.rupeeDesktop && global.rupeeDesktop.developerAccess) {
        try { await global.rupeeDesktop.developerAccess.lock(); } catch (_) {}
      }
    },
    async listEvents(params) {
      const qs = new URLSearchParams();
      if (params.filter) qs.set('filter', params.filter);
      if (params.status) qs.set('status', params.status);
      if (params.search) qs.set('search', params.search);
      if (params.sinceMs) qs.set('sinceMs', String(params.sinceMs));
      if (params.afterSeq) qs.set('afterSeq', String(params.afterSeq));
      qs.set('page', String(params.page || 0));
      qs.set('size', String(params.size || 50));
      try {
        return await fetchActivityTransport(`/api/system/activity/events?${qs.toString()}`);
      } catch (e) {
        if (e && (e.status === 401 || e.status === 403)) throw e;
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          return await global.rupeeDesktop.activity.list(params);
        }
        throw e;
      }
    },
    async getTrace(traceId) {
      try {
        return await fetchActivityTransport(`/api/system/activity/trace/${encodeURIComponent(traceId)}`);
      } catch (e) {
        if (e && (e.status === 401 || e.status === 403)) throw e;
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          return await global.rupeeDesktop.activity.trace(traceId);
        }
        throw e;
      }
    },
    async exportPkg(params) {
      const qs = new URLSearchParams();
      if (params.scope) qs.set('scope', params.scope);
      if (params.eventId) qs.set('eventId', params.eventId);
      if (params.traceId) qs.set('traceId', params.traceId);
      try {
        const pkg = await fetchActivityTransport(`/api/system/activity/export?${qs.toString()}`);
        if (pkg && Array.isArray(pkg.events)) {
          pkg.events = pkg.events.map(e => ({ ...e, timestampLocal: formatActivityTimestamp(e.timestampMs, e.timestampIso) }));
        }
        return pkg;
      } catch (e) {
        if (e && (e.status === 401 || e.status === 403)) throw e;
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          const pkg = await global.rupeeDesktop.activity.exportPackage(params);
          if (pkg && Array.isArray(pkg.events)) {
            pkg.events = pkg.events.map(ev => ({ ...ev, timestampLocal: formatActivityTimestamp(ev.timestampMs, ev.timestampIso) }));
          }
          return pkg;
        }
        throw e;
      }
    },
    async setRecording(enabled) {
      try {
        const res = await fetchActivityTransport('/api/system/activity/recording', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ enabled })
        });
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          global.rupeeDesktop.activity.setRecording(enabled).catch(() => {});
        }
        return res;
      } catch (e) {
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          return await global.rupeeDesktop.activity.setRecording(enabled);
        }
        throw e;
      }
    },
    async clearAll() {
      try {
        return await fetchActivityTransport('/api/system/activity/clear', { method: 'DELETE' });
      } catch (e) {
        if (global.rupeeDesktop && global.rupeeDesktop.activity) {
          return await global.rupeeDesktop.activity.clear();
        }
        throw e;
      }
    }
  };

  function statusBadgeStyle(status) {
    const s = String(status || 'INFO').toUpperCase();
    if (s === 'FAILURE' || s === 'INCOMPLETE' || s === 'ROLLBACK') {
      return { background: 'rgba(239,68,68,0.12)', color: '#dc2626', border: '1px solid rgba(239,68,68,0.3)' };
    }
    if (s === 'WARNING') {
      return { background: 'rgba(245,158,11,0.12)', color: '#b45309', border: '1px solid rgba(245,158,11,0.3)' };
    }
    if (s === 'SKIPPED' || s === 'CANCELLED') {
      return { background: 'rgba(100,116,139,0.12)', color: '#475569', border: '1px solid rgba(100,116,139,0.28)' };
    }
    return { background: 'rgba(16,185,129,0.12)', color: '#059669', border: '1px solid rgba(16,185,129,0.3)' };
  }

  function downloadJsonFile(data, filename) {
    const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
  }

  function buildExecutionTree(events) {
    const byId = new Map();
    const roots = [];
    for (const e of events) {
      byId.set(e.eventId, { ...e, children: [] });
    }
    for (const node of byId.values()) {
      if (node.parentEventId && byId.has(node.parentEventId)) {
        byId.get(node.parentEventId).children.push(node);
      } else {
        roots.push(node);
      }
    }
    return roots;
  }

  function groupEventsForDisplay(events) {
    const byGroup = new Map();
    const items = [];
    for (const evt of events) {
      if (evt.groupId && evt.operationGroup) {
        if (!byGroup.has(evt.groupId)) {
          const grp = {
            isGroup: true,
            groupId: evt.groupId,
            operationGroup: evt.operationGroup,
            timestampMs: evt.timestampMs,
            sequence: evt.sequence || 0,
            children: []
          };
          byGroup.set(evt.groupId, grp);
          items.push(grp);
        }
        const grp = byGroup.get(evt.groupId);
        grp.children.push(evt);
        if ((evt.timestampMs || 0) > (grp.timestampMs || 0)) grp.timestampMs = evt.timestampMs;
        if ((evt.sequence || 0) > (grp.sequence || 0)) grp.sequence = evt.sequence;
      } else {
        items.push({ isGroup: false, event: evt, timestampMs: evt.timestampMs, sequence: evt.sequence || 0 });
      }
    }
    return items.map(item => {
      if (!item.isGroup) return item;
      if (item.children.length < 2) {
        return { isGroup: false, event: item.children[0], timestampMs: item.timestampMs, sequence: item.sequence };
      }
      const failCount = item.children.filter(c => c.status === 'FAILURE' || c.status === 'ROLLBACK' || c.status === 'INCOMPLETE').length;
      const warnCount = item.children.filter(c => c.status === 'WARNING').length;
      const okCount = item.children.length - failCount - warnCount;
      const totalDur = item.children.reduce((s, c) => s + (typeof c.durationMs === 'number' ? c.durationMs : 0), 0);
      const overallStatus = failCount > 0 ? 'FAILURE' : (warnCount > 0 ? 'WARNING' : 'SUCCESS');
      return {
        ...item,
        failCount,
        warnCount,
        okCount,
        totalDurationMs: totalDur,
        overallStatus
      };
    });
  }

  // ── 3. Main Activity UI Component ──
  function deriveFunctionalTags(evt) {
    const tags = [];
    const text = `${evt.component || ''} ${evt.operation || ''} ${evt.endpoint || ''} ${evt.source || ''}`.toLowerCase();
    if (text.includes('telegram')) tags.push('Telegram');
    if (text.includes('whatsapp') || text.includes('wa.me')) tags.push('WhatsApp');
    if (text.includes('invoice') || text.includes('billing')) tags.push('Invoices');
    if (text.includes('product')) tags.push('Products');
    if (text.includes('inventory') || text.includes('stock')) tags.push('Inventory');
    if (text.includes('purchase') || text.includes('po')) tags.push('Purchases');
    if (text.includes('employee') || text.includes('payroll') || text.includes('hr')) tags.push('HR');
    if (text.includes('backup') || text.includes('restore')) tags.push('Backup');
    if (text.includes('licens') || text.includes('licenc')) tags.push('Licence');
    if (text.includes('update') || text.includes('handoff')) tags.push('Updates');
    if (text.includes('auth') || text.includes('pin') || text.includes('login')) tags.push('Authentication');
    if (text.includes('recovery') || text.includes('lifecycle') || text.includes('system')) tags.push('System');
    if (tags.length === 0) tags.push('System');
    return tags;
  }

  function computeIssuesFromEvents(events) {
    const map = {};
    (events || []).forEach(e => {
      const st = String(e.status || '').toUpperCase();
      if (st !== 'FAILURE' && st !== 'ERROR' && st !== 'WARNING' && st !== 'INCOMPLETE') return;
      const fp = `${e.exceptionType || st}::${e.operation || e.endpoint || 'Unknown'}::${(e.rootCause || e.exceptionMessage || '').slice(0, 80)}`;
      if (!map[fp]) {
        map[fp] = {
          fingerprint: fp,
          title: e.exceptionType ? `${e.exceptionType}: ${e.operation || e.endpoint || ''}` : `${e.operation || e.endpoint || 'Operation'} (${st})`,
          severity: st === 'WARNING' ? 'Warning' : (e.exceptionType ? 'Critical' : 'Error'),
          tags: deriveFunctionalTags(e),
          count: 0,
          traces: new Set(),
          firstSeenMs: e.timestampMs || 0,
          lastSeenMs: e.timestampMs || 0,
          rootCause: e.rootCause || e.exceptionMessage || e.summary || '',
          sampleEvent: e
        };
      }
      const item = map[fp];
      item.count += 1;
      if (e.traceId) item.traces.add(e.traceId);
      if ((e.timestampMs || 0) < item.firstSeenMs) item.firstSeenMs = e.timestampMs || 0;
      if ((e.timestampMs || 0) > item.lastSeenMs) {
        item.lastSeenMs = e.timestampMs || 0;
        item.sampleEvent = e;
      }
    });
    return Object.values(map).map(x => ({ ...x, affectedTraces: x.traces.size })).sort((a, b) => b.count - a.count || b.lastSeenMs - a.lastSeenMs);
  }

  function DeveloperAccessActivityView() {
    const [events, setEvents] = useState([]);
    const [totalCount, setTotalCount] = useState(0);
    const [errorCount, setErrorCount] = useState(0);
    const [avgDurationMs, setAvgDurationMs] = useState(0);
    const [storageBytes, setStorageBytes] = useState(0);
    const [recordingEnabled, setRecordingEnabled] = useState(true);
    const [storageAvailable, setStorageAvailable] = useState(true);
    const [storageError, setStorageError] = useState('');
    const [offlineMode, setOfflineMode] = useState(false);

    const [filter, setFilter] = useState('ALL');
    const [statusFilter, setStatusFilter] = useState('ALL');
    const [timeRange, setTimeRange] = useState('24h');
    const [search, setSearch] = useState('');
    const [page, setPage] = useState(0);
    const [sortField, setSortField] = useState('timestampMs');
    const [sortDir, setSortDir] = useState('desc');
    const [viewMode, setViewMode] = useState('grouped'); // 'grouped' | 'raw'
    const [expandedGroups, setExpandedGroups] = useState({});
    const [live, setLive] = useState(true);
    const [loading, setLoading] = useState(false);
    const [loadError, setLoadError] = useState('');
    const [newEventsCount, setNewEventsCount] = useState(0);
    const seenLatestSeqRef = useRef(0);

    const [selectedEvent, setSelectedEvent] = useState(null);
    const [traceData, setTraceData] = useState(null);
    const [traceLoading, setTraceLoading] = useState(false);
    const [expandedNodes, setExpandedNodes] = useState({});
    const [detailTab, setDetailTab] = useState('overview');
    const [showClearConfirm, setShowClearConfirm] = useState(false);
    const [activeSection, setActiveSection] = useState('overview'); // 'overview' | 'explore' | 'groups' | 'execution-flow' | 'issues'
    const [tagFilter, setTagFilter] = useState('ALL');

    const computeSinceMs = useCallback(() => {
      const now = Date.now();
      if (timeRange === '15m') return now - 15 * 60 * 1000;
      if (timeRange === '1h') return now - 60 * 60 * 1000;
      if (timeRange === '24h') return now - 24 * 60 * 60 * 1000;
      if (timeRange === '7d') return now - 7 * 24 * 60 * 60 * 1000;
      return null;
    }, [timeRange]);

    const loadEvents = useCallback(async (quiet = false) => {
      if (!quiet) setLoading(true);
      setLoadError('');
      try {
        const res = await ActivityApi.listEvents({
          filter,
          status: statusFilter,
          search,
          sinceMs: computeSinceMs(),
          page,
          size: 40
        });
        const list = res.events || [];
        setEvents(list);
        setTotalCount(res.totalCount || 0);
        setErrorCount(res.errorCount || 0);
        setAvgDurationMs(res.avgDurationMs || 0);
        setStorageBytes(res.storageBytes || 0);
        setRecordingEnabled(res.recordingEnabled !== false);
        setStorageAvailable(res.storageAvailable !== false);
        setStorageError(res.storageError || '');
        setOfflineMode(Boolean(res.offlineMode));
        if (typeof res.latestSeq === 'number') {
          seenLatestSeqRef.current = res.latestSeq;
        }
        setNewEventsCount(0);
      } catch (err) {
        setLoadError((err && err.message) || 'Unable to load Activity records');
      } finally {
        if (!quiet) setLoading(false);
      }
    }, [filter, statusFilter, search, page, computeSinceMs]);

    useEffect(() => {
      loadEvents(false);
    }, [loadEvents]);

    // Modest live refresh: auto-update list when no older event is selected, or show new-events indicator without jumping scroll
    useEffect(() => {
      if (!live || !recordingEnabled) return;
      const id = setInterval(async () => {
        if (!selectedEvent && page === 0) {
          loadEvents(true);
        } else if (seenLatestSeqRef.current > 0) {
          try {
            const check = await ActivityApi.listEvents({
              filter,
              status: statusFilter,
              search,
              sinceMs: computeSinceMs(),
              afterSeq: seenLatestSeqRef.current,
              page: 0,
              size: 1
            });
            if (check && typeof check.totalCount === 'number' && check.totalCount > 0) {
              setNewEventsCount(check.totalCount);
            }
          } catch (_) {}
        }
      }, 3000);
      return () => clearInterval(id);
    }, [live, recordingEnabled, selectedEvent, page, filter, statusFilter, search, computeSinceMs, loadEvents]);

    const handleSelectEvent = async (evt) => {
      setSelectedEvent(evt);
      setDetailTab('overview');
      if (!evt || !evt.traceId) {
        setTraceData(null);
        return;
      }
      setTraceLoading(true);
      try {
        const res = await ActivityApi.getTrace(evt.traceId);
        setTraceData(res);
      } catch (_) {
        setTraceData({ traceId: evt.traceId, events: [evt], logs: [], incomplete: Boolean(evt.incomplete) });
      } finally {
        setTraceLoading(false);
      }
    };

    const sortedEvents = useMemo(() => {
      const copy = [...events];
      copy.sort((a, b) => {
        if (sortField === 'timestampMs') {
          const diff = (b.timestampMs || 0) - (a.timestampMs || 0);
          const seqDiff = (b.sequence || 0) - (a.sequence || 0);
          const cmp = diff !== 0 ? diff : seqDiff;
          return sortDir === 'desc' ? cmp : -cmp;
        }
        let va = a[sortField];
        let vb = b[sortField];
        if (va === undefined || va === null) va = '';
        if (vb === undefined || vb === null) vb = '';
        if (typeof va === 'number' && typeof vb === 'number') {
          return sortDir === 'asc' ? va - vb : vb - va;
        }
        return sortDir === 'asc' ? String(va).localeCompare(String(vb)) : String(vb).localeCompare(String(va));
      });
      return copy;
    }, [events, sortField, sortDir]);

    const displayRows = useMemo(() => {
      if (viewMode === 'raw') {
        return sortedEvents.map(e => ({ isGroup: false, event: e, timestampMs: e.timestampMs, sequence: e.sequence || 0 }));
      }
      return groupEventsForDisplay(sortedEvents);
    }, [sortedEvents, viewMode]);

    const toggleSort = (field) => {
      if (sortField === field) {
        setSortDir(d => (d === 'asc' ? 'desc' : 'asc'));
      } else {
        setSortField(field);
        setSortDir('desc');
      }
    };

    const handleExport = async (scope) => {
      try {
        const pkg = await ActivityApi.exportPkg({
          scope,
          eventId: selectedEvent && selectedEvent.eventId,
          traceId: selectedEvent && selectedEvent.traceId
        });
        downloadJsonFile(pkg, `rupeecrm-activity-${scope}-${Date.now()}.json`);
      } catch (err) {
        setLoadError('Export failed: ' + ((err && err.message) || 'Unknown error'));
      }
    };

    const handleClear = async () => {
      try {
        await ActivityApi.clearAll();
        setShowClearConfirm(false);
        setSelectedEvent(null);
        setTraceData(null);
        seenLatestSeqRef.current = 0;
        loadEvents(false);
      } catch (err) {
        setLoadError('Clear failed: ' + ((err && err.message) || 'Unknown error'));
      }
    };

    const handleToggleRecording = async () => {
      try {
        const res = await ActivityApi.setRecording(!recordingEnabled);
        const next = Boolean(res && res.recordingEnabled);
        setRecordingEnabled(next);
        if (next) loadEvents(true);
      } catch (_) {}
    };

    const copyText = (txt) => {
      if (navigator.clipboard && txt) {
        navigator.clipboard.writeText(String(txt)).catch(() => {});
      }
    };

    const traceTree = useMemo(() => {
      return traceData && Array.isArray(traceData.events) ? buildExecutionTree(traceData.events) : [];
    }, [traceData]);

    const renderTreeNode = (node, depth) => {
      const hasChildren = node.children && node.children.length > 0;
      const isExpanded = expandedNodes[node.eventId] !== false;
      const isSelected = selectedEvent && selectedEvent.eventId === node.eventId;
      const isFail = node.status === 'FAILURE' || node.status === 'ROLLBACK' || node.status === 'INCOMPLETE';
      return React.createElement('div', { key: node.eventId, style: { marginLeft: depth * 16, marginBottom: 4 } },
        React.createElement('div', {
          onClick: () => setSelectedEvent(node),
          style: {
            display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8,
            padding: '6px 10px', borderRadius: 8, cursor: 'pointer', fontSize: '0.8rem',
            background: isSelected ? 'rgba(16,185,129,0.12)' : (isFail ? 'rgba(239,68,68,0.06)' : 'var(--bg-secondary, #f8fafc)'),
            border: isSelected ? '1px solid #10b981' : (isFail ? '1px solid rgba(239,68,68,0.35)' : '1px solid var(--border)')
          }
        },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 } },
            hasChildren && React.createElement('button', {
              type: 'button',
              onClick: (e) => { e.stopPropagation(); setExpandedNodes(p => ({ ...p, [node.eventId]: !isExpanded })); },
              style: { border: 'none', background: 'transparent', cursor: 'pointer', fontSize: '0.75rem', padding: 0, color: 'var(--text-secondary)' }
            }, isExpanded ? '▼' : '▶'),
            React.createElement('span', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, node.component || node.source),
            React.createElement('span', { style: { color: 'var(--text-secondary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } }, node.operation)
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 } },
            React.createElement('span', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)', fontFamily: 'monospace' } },
              formatActivityTimestamp(node.timestampMs, node.timestampIso)
            ),
            React.createElement('span', { style: { ...statusBadgeStyle(node.status), padding: '1px 6px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700 } }, node.status),
            React.createElement('span', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontFamily: 'monospace' } },
              typeof node.durationMs === 'number' ? `${node.durationMs}ms` : '-'
            )
          )
        ),
        hasChildren && isExpanded && React.createElement('div', { style: { marginTop: 4 } },
          node.children.map(child => renderTreeNode(child, depth + 1))
        )
      );
    };

    const filterButtons = [
      { id: 'ALL', label: 'All' },
      { id: 'REQUESTS', label: 'Requests' },
      { id: 'ERRORS', label: 'Errors' },
      { id: 'WARNINGS', label: 'Warnings' },
      { id: 'BACKGROUND', label: 'Background' },
      { id: 'FRONTEND', label: 'Frontend' },
      { id: 'BACKEND', label: 'Backend' },
      { id: 'ELECTRON', label: 'Electron' }
    ];

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 14 } },
      // Header
      React.createElement('div', {
        className: 'card',
        style: { padding: '16px 20px', borderRadius: 12, display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }
      },
        React.createElement('div', null,
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' } },
            React.createElement('h3', { style: { margin: 0, fontSize: '1.1rem', fontWeight: 700 } }, 'Activity'),
            React.createElement('span', {
              'data-testid': 'activity-recording-badge',
              style: {
                fontSize: '0.72rem', fontWeight: 700, padding: '2px 8px', borderRadius: 12,
                ...(recordingEnabled ? statusBadgeStyle('SUCCESS') : statusBadgeStyle('SKIPPED'))
              }
            }, recordingEnabled ? 'Activity Recording: Enabled' : 'Activity Recording: Disabled'),
            !storageAvailable && React.createElement('span', {
              title: storageError || 'Activity database unavailable; using local file fallback',
              style: { fontSize: '0.72rem', fontWeight: 700, padding: '2px 8px', borderRadius: 12, ...statusBadgeStyle('FAILURE') }
            }, 'DB Fallback Active'),
            offlineMode && React.createElement('span', {
              style: { fontSize: '0.72rem', fontWeight: 700, padding: '2px 8px', borderRadius: 12, ...statusBadgeStyle('WARNING') }
            }, 'Offline Mode')
          ),
          React.createElement('p', { style: { margin: '2px 0 0', fontSize: '0.8rem', color: 'var(--text-secondary)' } },
            'Application events and execution monitoring'
          )
        ),
        React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' } },
          React.createElement('button', {
            type: 'button', className: 'btn btn-outline btn-sm',
            onClick: () => setLive(v => !v)
          }, live ? '⏸ Pause Live' : '▶ Live'),
          React.createElement('button', {
            type: 'button', 'data-testid': 'activity-kill-switch',
            className: `btn btn-sm ${recordingEnabled ? 'btn-outline' : 'btn-primary'}`,
            onClick: handleToggleRecording
          }, recordingEnabled ? 'Disable Recording' : 'Enable Recording'),
          React.createElement('button', {
            type: 'button', className: 'btn btn-outline btn-sm',
            onClick: () => loadEvents(false), disabled: loading
          }, loading ? 'Refreshing...' : '↻ Refresh'),
          React.createElement('button', {
            type: 'button', className: 'btn btn-primary btn-sm',
            onClick: () => handleExport('full')
          }, '⬇ Export Package'),
          React.createElement('button', {
            type: 'button', className: 'btn btn-outline btn-sm',
            style: { color: '#dc2626', borderColor: 'rgba(239,68,68,0.35)' },
            onClick: () => setShowClearConfirm(true)
          }, 'Clear')
        )
      ),

      // 5-Section Observability Navigation
      React.createElement('div', {
        'data-testid': 'activity-section-nav',
        style: {
          display: 'flex', gap: 6, flexWrap: 'wrap', padding: '6px 8px',
          background: 'var(--bg-card)', borderRadius: 10, border: '1px solid var(--border)'
        }
      },
        [
          { id: 'overview', label: 'Overview' },
          { id: 'explore', label: 'Explore' },
          { id: 'groups', label: 'Groups' },
          { id: 'execution-flow', label: 'Execution Flow' },
          { id: 'issues', label: `Issues & Diagnostics (${computeIssuesFromEvents(events).length})` }
        ].map(sec => React.createElement('button', {
          key: sec.id,
          type: 'button',
          'data-testid': `activity-nav-${sec.id}`,
          className: `btn btn-sm ${activeSection === sec.id ? 'btn-primary' : 'btn-ghost'}`,
          style: { fontWeight: 600, fontSize: '0.8rem' },
          onClick: () => {
            setActiveSection(sec.id);
            if (sec.id === 'groups') setViewMode('grouped');
            if (sec.id === 'explore') setViewMode('raw');
          }
        }, sec.label))
      ),

      // Issues & Diagnostics Section
      activeSection === 'issues' && React.createElement('div', {
        className: 'card',
        'data-testid': 'activity-issues-section',
        style: { padding: '14px 16px', borderRadius: 10, display: 'flex', flexDirection: 'column', gap: 10 }
      },
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
          React.createElement('strong', { style: { fontSize: '0.95rem' } }, 'Issues & Diagnostics'),
          React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'Grouped by error fingerprint & root cause')
        ),
        (() => {
          const issues = computeIssuesFromEvents(events);
          if (issues.length === 0) {
            return React.createElement('div', { style: { padding: 16, textAlign: 'center', color: 'var(--text-secondary)', fontSize: '0.84rem' } },
              'No recurring errors or warnings detected in the current time range.'
            );
          }
          return issues.map(iss => React.createElement('div', {
            key: iss.fingerprint,
            onClick: () => {
              if (iss.sampleEvent) {
                openEventDetail(iss.sampleEvent);
                setActiveSection('execution-flow');
              }
            },
            style: {
              padding: '10px 12px', borderRadius: 8, border: '1px solid var(--border)',
              background: 'var(--bg-secondary, rgba(0,0,0,0.02))', cursor: 'pointer',
              display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap'
            }
          },
            React.createElement('div', { style: { minWidth: 0, flex: 1 } },
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' } },
                React.createElement('span', {
                  style: {
                    ...statusBadgeStyle(iss.severity === 'Warning' ? 'WARNING' : 'FAILURE'),
                    padding: '1px 7px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700
                  }
                }, iss.severity),
                React.createElement('strong', { style: { fontSize: '0.85rem' } }, iss.title),
                iss.tags.map(t => React.createElement('span', {
                  key: t,
                  style: { fontSize: '0.68rem', padding: '1px 6px', borderRadius: 8, background: 'rgba(16,185,129,0.12)', color: '#059669', fontWeight: 600 }
                }, t))
              ),
              iss.rootCause && React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 4 } }, iss.rootCause)
            ),
            React.createElement('div', { style: { textAlign: 'right', fontSize: '0.74rem', color: 'var(--text-secondary)', flexShrink: 0 } },
              React.createElement('div', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, `${iss.count}x (${iss.affectedTraces} traces)`),
              React.createElement('div', null, `Last: ${formatActivityTimestamp(iss.lastSeenMs)}`)
            )
          ));
        })()
      ),

      // Summary Metrics
      React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 10 } },
        [
          { label: 'Total Events', val: String(totalCount) },
          { label: 'Error Count', val: String(errorCount), color: errorCount > 0 ? '#dc2626' : '#059669' },
          { label: 'Avg Duration', val: `${avgDurationMs} ms` },
          { label: 'Storage Used', val: `${Math.round(storageBytes / 1024)} KB / 100 MB` }
        ].map(m => React.createElement('div', { key: m.label, className: 'card', style: { padding: '10px 14px', borderRadius: 10 } },
          React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600, textTransform: 'uppercase' } }, m.label),
          React.createElement('div', { style: { fontSize: '1.15rem', fontWeight: 700, color: m.color || 'var(--text-primary)', marginTop: 2 } }, m.val)
        ))
      ),

      // New Events Arrived Banner (when inspecting older record)
      newEventsCount > 0 && React.createElement('div', {
        style: {
          padding: '8px 14px', borderRadius: 8, background: 'rgba(16,185,129,0.1)',
          border: '1px solid rgba(16,185,129,0.35)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: '0.8rem'
        }
      },
        React.createElement('span', { style: { fontWeight: 600, color: '#059669' } }, `🔔 ${newEventsCount} new event(s) arrived while inspecting`),
        React.createElement('button', {
          type: 'button', className: 'btn btn-primary btn-sm',
          onClick: () => { setPage(0); loadEvents(false); }
        }, 'Refresh List')
      ),

      // Search & Filters
      React.createElement('div', { className: 'card', style: { padding: '12px 14px', borderRadius: 10, display: 'flex', flexDirection: 'column', gap: 10 } },
        React.createElement('div', { style: { display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' } },
          React.createElement('input', {
            type: 'text',
            placeholder: 'Search operation, endpoint, component, Trace ID, Event ID, or error...',
            value: search,
            onChange: (e) => { setSearch(e.target.value); setPage(0); },
            style: { flex: 1, minWidth: 220, padding: '7px 10px', borderRadius: 8, border: '1px solid var(--border)', fontSize: '0.82rem', background: 'var(--bg-secondary, #f8fafc)', color: 'var(--text)' }
          }),
          React.createElement('div', { style: { display: 'inline-flex', border: '1px solid var(--border)', borderRadius: 8, overflow: 'hidden' } },
            ['grouped', 'raw'].map(vm => React.createElement('button', {
              key: vm, type: 'button',
              'data-testid': `activity-view-${vm}`,
              onClick: () => setViewMode(vm),
              style: {
                padding: '6px 10px', fontSize: '0.76rem', fontWeight: 600, border: 'none', cursor: 'pointer',
                background: viewMode === vm ? 'var(--primary, #059669)' : 'transparent',
                color: viewMode === vm ? '#fff' : 'var(--text-secondary)'
              }
            }, vm === 'grouped' ? 'Grouped' : 'Raw Events'))
          ),
          React.createElement('select', {
            value: timeRange,
            onChange: (e) => { setTimeRange(e.target.value); setPage(0); },
            style: { padding: '7px 10px', borderRadius: 8, border: '1px solid var(--border)', fontSize: '0.82rem', background: 'var(--bg-secondary, #f8fafc)', color: 'var(--text)' }
          },
            React.createElement('option', { value: '15m' }, 'Last 15 min'),
            React.createElement('option', { value: '1h' }, 'Last 1 hour'),
            React.createElement('option', { value: '24h' }, 'Last 24 hours'),
            React.createElement('option', { value: '7d' }, 'Last 7 days'),
            React.createElement('option', { value: 'ALL' }, 'All time')
          ),
          React.createElement('select', {
            value: statusFilter,
            onChange: (e) => { setStatusFilter(e.target.value); setPage(0); },
            style: { padding: '7px 10px', borderRadius: 8, border: '1px solid var(--border)', fontSize: '0.82rem', background: 'var(--bg-secondary, #f8fafc)', color: 'var(--text)' }
          },
            React.createElement('option', { value: 'ALL' }, 'All Statuses'),
            React.createElement('option', { value: 'SUCCESS' }, 'Success'),
            React.createElement('option', { value: 'FAILURE' }, 'Failure'),
            React.createElement('option', { value: 'WARNING' }, 'Warning'),
            React.createElement('option', { value: 'ROLLBACK' }, 'Rollback'),
            React.createElement('option', { value: 'INCOMPLETE' }, 'Incomplete')
          )
        ),
        React.createElement('div', { style: { display: 'flex', gap: 6, flexWrap: 'wrap' } },
          filterButtons.map(fb => React.createElement('button', {
            key: fb.id, type: 'button',
            className: `btn btn-sm ${filter === fb.id ? 'btn-primary' : 'btn-ghost'}`,
            onClick: () => { setFilter(fb.id); setPage(0); },
            style: { fontSize: '0.76rem', padding: '4px 10px' }
          }, fb.label))
        )
      ),

      // 5-Section Observability Navigation
      React.createElement('div', {
        'data-testid': 'activity-section-nav',
        style: {
          display: 'flex', gap: 6, flexWrap: 'wrap', padding: '6px 8px',
          background: 'var(--bg-card)', borderRadius: 10, border: '1px solid var(--border)'
        }
      },
        [
          { id: 'overview', label: 'Overview' },
          { id: 'explore', label: 'Explore' },
          { id: 'groups', label: 'Groups' },
          { id: 'execution-flow', label: 'Execution Flow' },
          { id: 'issues', label: `Issues & Diagnostics (${computeIssuesFromEvents(events).length})` }
        ].map(sec => React.createElement('button', {
          key: sec.id,
          type: 'button',
          'data-testid': `activity-nav-${sec.id}`,
          className: `btn btn-sm ${activeSection === sec.id ? 'btn-primary' : 'btn-ghost'}`,
          style: { fontWeight: 600, fontSize: '0.8rem' },
          onClick: () => {
            setActiveSection(sec.id);
            if (sec.id === 'groups') setViewMode('grouped');
            if (sec.id === 'explore') setViewMode('raw');
          }
        }, sec.label))
      ),

      // Issues & Diagnostics Section
      activeSection === 'issues' && React.createElement('div', {
        className: 'card',
        'data-testid': 'activity-issues-section',
        style: { padding: '14px 16px', borderRadius: 10, display: 'flex', flexDirection: 'column', gap: 10 }
      },
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
          React.createElement('strong', { style: { fontSize: '0.95rem' } }, 'Issues & Diagnostics'),
          React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'Grouped by error fingerprint & root cause')
        ),
        (() => {
          const issues = computeIssuesFromEvents(events);
          if (issues.length === 0) {
            return React.createElement('div', { style: { padding: 16, textAlign: 'center', color: 'var(--text-secondary)', fontSize: '0.84rem' } },
              'No recurring errors or warnings detected in the current time range.'
            );
          }
          return issues.map(iss => React.createElement('div', {
            key: iss.fingerprint,
            onClick: () => {
              if (iss.sampleEvent) {
                openEventDetail(iss.sampleEvent);
                setActiveSection('execution-flow');
              }
            },
            style: {
              padding: '10px 12px', borderRadius: 8, border: '1px solid var(--border)',
              background: 'var(--bg-secondary, rgba(0,0,0,0.02))', cursor: 'pointer',
              display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap'
            }
          },
            React.createElement('div', { style: { minWidth: 0, flex: 1 } },
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' } },
                React.createElement('span', {
                  style: {
                    ...statusBadgeStyle(iss.severity === 'Warning' ? 'WARNING' : 'FAILURE'),
                    padding: '1px 7px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700
                  }
                }, iss.severity),
                React.createElement('strong', { style: { fontSize: '0.85rem' } }, iss.title),
                iss.tags.map(t => React.createElement('span', {
                  key: t,
                  style: { fontSize: '0.68rem', padding: '1px 6px', borderRadius: 8, background: 'rgba(16,185,129,0.12)', color: '#059669', fontWeight: 600 }
                }, t))
              ),
              iss.rootCause && React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 4 } }, iss.rootCause)
            ),
            React.createElement('div', { style: { textAlign: 'right', fontSize: '0.74rem', color: 'var(--text-secondary)', flexShrink: 0 } },
              React.createElement('div', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, `${iss.count}x (${iss.affectedTraces} traces)`),
              React.createElement('div', null, `Last: ${formatActivityTimestamp(iss.lastSeenMs)}`)
            )
          ));
        })()
      ),

      loadError && React.createElement('div', {
        style: { padding: '10px 14px', borderRadius: 8, background: 'rgba(239,68,68,0.08)', color: '#dc2626', fontSize: '0.82rem', fontWeight: 600 }
      }, loadError),

      // Main Split: Table + Execution Flow / Details
      React.createElement('div', { style: { display: 'grid', gridTemplateColumns: selectedEvent ? 'minmax(320px, 1fr) minmax(340px, 1.15fr)' : '1fr', gap: 14, alignItems: 'start' } },
        // Recent Activity Table
        React.createElement('div', { className: 'card', style: { padding: 0, borderRadius: 10, overflow: 'hidden' } },
          React.createElement('div', { style: { overflowX: 'auto' } },
            React.createElement('table', { className: 'data-table', style: { width: '100%', margin: 0, fontSize: '0.78rem' } },
              React.createElement('thead', null,
                React.createElement('tr', null,
                  React.createElement('th', { style: { cursor: 'pointer' }, onClick: () => toggleSort('timestampMs') }, 'Time'),
                  React.createElement('th', { style: { cursor: 'pointer' }, onClick: () => toggleSort('operation') }, 'Component / Operation'),
                  React.createElement('th', { style: { cursor: 'pointer' }, onClick: () => toggleSort('status') }, 'Status'),
                  React.createElement('th', { style: { cursor: 'pointer', textAlign: 'right' }, onClick: () => toggleSort('durationMs') }, 'Duration')
                )
              ),
              React.createElement('tbody', null,
                displayRows.length === 0
                  ? React.createElement('tr', null, React.createElement('td', { colSpan: 4, style: { textAlign: 'center', padding: 24, color: 'var(--text-secondary)' } },
                      loading ? 'Loading Activity...' : 'No Activity events match the current filters.'
                    ))
                  : displayRows.map(row => {
                      if (row.isGroup) {
                        const isOpen = Boolean(expandedGroups[row.groupId]);
                        return React.createElement(React.Fragment, { key: row.groupId },
                          React.createElement('tr', {
                            onClick: () => setExpandedGroups(p => ({ ...p, [row.groupId]: !isOpen })),
                            style: { cursor: 'pointer', background: 'rgba(16,185,129,0.04)' }
                          },
                            React.createElement('td', { style: { fontFamily: 'monospace', whiteSpace: 'nowrap', color: 'var(--text-secondary)', fontSize: '0.72rem' } },
                              formatActivityTimestamp(row.timestampMs)
                            ),
                            React.createElement('td', null,
                              React.createElement('div', { style: { fontWeight: 700 } }, `${isOpen ? '▼' : '▶'} ${row.operationGroup}`),
                              React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                                `${row.children.length} requests • ${row.okCount} successful${row.failCount ? ` • ${row.failCount} failed` : ''}${row.warnCount ? ` • ${row.warnCount} warnings` : ''}`
                              )
                            ),
                            React.createElement('td', null,
                              React.createElement('span', { style: { ...statusBadgeStyle(row.overallStatus), padding: '2px 7px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700 } }, row.overallStatus)
                            ),
                            React.createElement('td', { style: { textAlign: 'right', fontFamily: 'monospace', whiteSpace: 'nowrap' } }, `${row.totalDurationMs} ms`)
                          ),
                          isOpen && row.children.map(evt => {
                            const isSel = selectedEvent && selectedEvent.eventId === evt.eventId;
                            return React.createElement('tr', {
                              key: evt.eventId,
                              onClick: () => handleSelectEvent(evt),
                              style: { cursor: 'pointer', background: isSel ? 'rgba(16,185,129,0.1)' : 'var(--bg-secondary, #f8fafc)' }
                            },
                              React.createElement('td', { style: { fontFamily: 'monospace', whiteSpace: 'nowrap', color: 'var(--text-secondary)', fontSize: '0.7rem', paddingLeft: 20 } },
                                formatActivityTimestamp(evt.timestampMs, evt.timestampIso)
                              ),
                              React.createElement('td', { style: { paddingLeft: 20 } },
                                React.createElement('div', { style: { fontWeight: 600 } }, `${evt.component || evt.source}: ${evt.operation || ''}`),
                                evt.endpoint && React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)', fontFamily: 'monospace' } }, evt.endpoint),
                                evt.errorMessage && React.createElement('div', { style: { fontSize: '0.7rem', color: '#dc2626' } }, evt.errorMessage)
                              ),
                              React.createElement('td', null,
                                React.createElement('span', { style: { ...statusBadgeStyle(evt.status), padding: '2px 7px', borderRadius: 10, fontSize: '0.68rem', fontWeight: 700 } }, evt.status || 'INFO')
                              ),
                              React.createElement('td', { style: { textAlign: 'right', fontFamily: 'monospace', whiteSpace: 'nowrap' } },
                                typeof evt.durationMs === 'number' ? `${evt.durationMs} ms` : '-'
                              )
                            );
                          })
                        );
                      }

                      const evt = row.event;
                      const isSel = selectedEvent && selectedEvent.eventId === evt.eventId;
                      return React.createElement('tr', {
                        key: evt.eventId,
                        onClick: () => handleSelectEvent(evt),
                        style: { cursor: 'pointer', background: isSel ? 'rgba(16,185,129,0.08)' : undefined }
                      },
                        React.createElement('td', { style: { fontFamily: 'monospace', whiteSpace: 'nowrap', color: 'var(--text-secondary)', fontSize: '0.72rem' } },
                          formatActivityTimestamp(evt.timestampMs, evt.timestampIso)
                        ),
                        React.createElement('td', null,
                          React.createElement('div', { style: { fontWeight: 700 } }, `${evt.component || evt.source}: ${evt.operation || ''}`),
                          evt.endpoint && React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontFamily: 'monospace' } }, evt.endpoint),
                          evt.errorMessage && React.createElement('div', { style: { fontSize: '0.72rem', color: '#dc2626' } }, evt.errorMessage)
                        ),
                        React.createElement('td', null,
                          React.createElement('span', { style: { ...statusBadgeStyle(evt.status), padding: '2px 7px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700 } }, evt.status || 'INFO')
                        ),
                        React.createElement('td', { style: { textAlign: 'right', fontFamily: 'monospace', whiteSpace: 'nowrap' } },
                          typeof evt.durationMs === 'number' ? `${evt.durationMs} ms` : '-'
                        )
                      );
                    })
              )
            )
          ),
          React.createElement('div', { style: { padding: '8px 12px', display: 'flex', justifyContent: 'space-between', alignItems: 'center', borderTop: '1px solid var(--border)', fontSize: '0.76rem' } },
            React.createElement('span', { style: { color: 'var(--text-secondary)' } }, `Page ${page + 1} (${totalCount} total)`),
            React.createElement('div', { style: { display: 'flex', gap: 6 } },
              React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', disabled: page === 0, onClick: () => setPage(p => Math.max(0, p - 1)) }, 'Prev'),
              React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', disabled: (page + 1) * 40 >= totalCount, onClick: () => setPage(p => p + 1) }, 'Next')
            )
          )
        ),

        // Execution Flow & Event Details Panel
        selectedEvent && React.createElement('div', { className: 'card', style: { padding: '14px 16px', borderRadius: 10, display: 'flex', flexDirection: 'column', gap: 12 } },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 } },
            React.createElement('div', null,
              React.createElement('div', { style: { fontWeight: 700, fontSize: '0.95rem' } }, `${selectedEvent.operation || 'Event'} — ${selectedEvent.status}`),
              React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-secondary)', fontFamily: 'monospace' } },
                `${formatActivityTimestamp(selectedEvent.timestampMs, selectedEvent.timestampIso)} · Trace: ${selectedEvent.traceId || 'N/A'}`
              )
            ),
            React.createElement('div', { style: { display: 'flex', gap: 6 } },
              React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: () => copyText(selectedEvent.traceId) }, 'Copy Trace'),
              React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: () => handleExport('trace') }, 'Export Trace'),
              React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-sm', onClick: () => { setSelectedEvent(null); setTraceData(null); } }, '✕')
            )
          ),

          // Execution Flow Tree
          React.createElement('div', null,
            React.createElement('div', { style: { fontSize: '0.74rem', fontWeight: 700, textTransform: 'uppercase', color: 'var(--text-secondary)', marginBottom: 6 } },
              traceLoading ? 'Loading Execution Flow...' : `Execution Flow${traceData && traceData.incomplete ? ' (Incomplete Trace)' : ''}`
            ),
            traceTree.map(root => renderTreeNode(root, 0))
          ),

          // Details Tabs
          React.createElement('div', { style: { display: 'flex', gap: 6, borderBottom: '1px solid var(--border)', paddingBottom: 6, flexWrap: 'wrap' } },
            ['overview', 'request', 'response', 'logs', 'exception'].map(t => React.createElement('button', {
              key: t, type: 'button',
              className: `btn btn-sm ${detailTab === t ? 'btn-primary' : 'btn-ghost'}`,
              onClick: () => setDetailTab(t),
              style: { fontSize: '0.75rem', textTransform: 'capitalize', padding: '3px 9px' }
            }, t))
          ),

          // Lazy Details Body
          React.createElement('div', { style: { fontSize: '0.78rem', maxHeight: 280, overflowY: 'auto' } },
            detailTab === 'overview' && React.createElement('pre', { style: { margin: 0, whiteSpace: 'pre-wrap', fontFamily: 'monospace', fontSize: '0.75rem' } },
              JSON.stringify({
                eventId: selectedEvent.eventId,
                sequence: selectedEvent.sequence,
                traceId: selectedEvent.traceId,
                parentEventId: selectedEvent.parentEventId,
                groupId: selectedEvent.groupId,
                operationGroup: selectedEvent.operationGroup,
                timestampLocal: formatActivityTimestamp(selectedEvent.timestampMs, selectedEvent.timestampIso),
                timestampIso: selectedEvent.timestampIso,
                source: selectedEvent.source,
                category: selectedEvent.category,
                component: selectedEvent.component,
                operation: selectedEvent.operation,
                status: selectedEvent.status,
                durationMs: selectedEvent.durationMs,
                endpoint: selectedEvent.endpoint,
                threadName: selectedEvent.threadName,
                processInfo: selectedEvent.processInfo,
                metadata: selectedEvent.metadata
              }, null, 2)
            ),
            detailTab === 'request' && React.createElement('pre', { style: { margin: 0, whiteSpace: 'pre-wrap', fontFamily: 'monospace', fontSize: '0.75rem' } },
              JSON.stringify({
                method: selectedEvent.method,
                endpoint: selectedEvent.endpoint,
                headers: selectedEvent.headers,
                payloadTruncated: selectedEvent.payloadTruncated,
                payload: selectedEvent.requestPayload || null
              }, null, 2)
            ),
            detailTab === 'response' && React.createElement('pre', { style: { margin: 0, whiteSpace: 'pre-wrap', fontFamily: 'monospace', fontSize: '0.75rem' } },
              JSON.stringify({
                httpStatus: selectedEvent.httpStatus,
                durationMs: selectedEvent.durationMs,
                payloadTruncated: selectedEvent.payloadTruncated,
                payload: selectedEvent.responsePayload || null
              }, null, 2)
            ),
            detailTab === 'logs' && React.createElement('div', null,
              (traceData && traceData.logs && traceData.logs.length > 0)
                ? traceData.logs.map((l, idx) => React.createElement('div', { key: idx, style: { fontFamily: 'monospace', fontSize: '0.73rem', padding: '4px 0', borderBottom: '1px solid var(--border)' } }, l.formatted || l.message))
                : React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'No correlated Log4j2/Logback entries available for this Trace ID.')
            ),
            detailTab === 'exception' && React.createElement('pre', { style: { margin: 0, whiteSpace: 'pre-wrap', fontFamily: 'monospace', fontSize: '0.74rem', color: '#dc2626' } },
              selectedEvent.exceptionClass || selectedEvent.errorMessage || selectedEvent.stackTrace
                ? `${selectedEvent.exceptionClass || 'Error'}: ${selectedEvent.errorMessage || ''}\n${selectedEvent.rootCause ? 'Root Cause: ' + selectedEvent.rootCause + '\n' : ''}\n${selectedEvent.stackTrace || ''}`
                : 'No exception recorded for this event.'
            )
          )
        )
      ),

      // 5-Section Observability Navigation
      React.createElement('div', {
        'data-testid': 'activity-section-nav',
        style: {
          display: 'flex', gap: 6, flexWrap: 'wrap', padding: '6px 8px',
          background: 'var(--bg-card)', borderRadius: 10, border: '1px solid var(--border)'
        }
      },
        [
          { id: 'overview', label: 'Overview' },
          { id: 'explore', label: 'Explore' },
          { id: 'groups', label: 'Groups' },
          { id: 'execution-flow', label: 'Execution Flow' },
          { id: 'issues', label: `Issues & Diagnostics (${computeIssuesFromEvents(events).length})` }
        ].map(sec => React.createElement('button', {
          key: sec.id,
          type: 'button',
          'data-testid': `activity-nav-${sec.id}`,
          className: `btn btn-sm ${activeSection === sec.id ? 'btn-primary' : 'btn-ghost'}`,
          style: { fontWeight: 600, fontSize: '0.8rem' },
          onClick: () => {
            setActiveSection(sec.id);
            if (sec.id === 'groups') setViewMode('grouped');
            if (sec.id === 'explore') setViewMode('raw');
          }
        }, sec.label))
      ),

      // Issues & Diagnostics Section
      activeSection === 'issues' && React.createElement('div', {
        className: 'card',
        'data-testid': 'activity-issues-section',
        style: { padding: '14px 16px', borderRadius: 10, display: 'flex', flexDirection: 'column', gap: 10 }
      },
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
          React.createElement('strong', { style: { fontSize: '0.95rem' } }, 'Issues & Diagnostics'),
          React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'Grouped by error fingerprint & root cause')
        ),
        (() => {
          const issues = computeIssuesFromEvents(events);
          if (issues.length === 0) {
            return React.createElement('div', { style: { padding: 16, textAlign: 'center', color: 'var(--text-secondary)', fontSize: '0.84rem' } },
              'No recurring errors or warnings detected in the current time range.'
            );
          }
          return issues.map(iss => React.createElement('div', {
            key: iss.fingerprint,
            onClick: () => {
              if (iss.sampleEvent) {
                openEventDetail(iss.sampleEvent);
                setActiveSection('execution-flow');
              }
            },
            style: {
              padding: '10px 12px', borderRadius: 8, border: '1px solid var(--border)',
              background: 'var(--bg-secondary, rgba(0,0,0,0.02))', cursor: 'pointer',
              display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap'
            }
          },
            React.createElement('div', { style: { minWidth: 0, flex: 1 } },
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' } },
                React.createElement('span', {
                  style: {
                    ...statusBadgeStyle(iss.severity === 'Warning' ? 'WARNING' : 'FAILURE'),
                    padding: '1px 7px', borderRadius: 10, fontSize: '0.7rem', fontWeight: 700
                  }
                }, iss.severity),
                React.createElement('strong', { style: { fontSize: '0.85rem' } }, iss.title),
                iss.tags.map(t => React.createElement('span', {
                  key: t,
                  style: { fontSize: '0.68rem', padding: '1px 6px', borderRadius: 8, background: 'rgba(16,185,129,0.12)', color: '#059669', fontWeight: 600 }
                }, t))
              ),
              iss.rootCause && React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 4 } }, iss.rootCause)
            ),
            React.createElement('div', { style: { textAlign: 'right', fontSize: '0.74rem', color: 'var(--text-secondary)', flexShrink: 0 } },
              React.createElement('div', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, `${iss.count}x (${iss.affectedTraces} traces)`),
              React.createElement('div', null, `Last: ${formatActivityTimestamp(iss.lastSeenMs)}`)
            )
          ));
        })()
      ),

      // Clear Confirmation Modal
      showClearConfirm && React.createElement('div', {
        style: { position: 'fixed', inset: 0, background: 'rgba(15,23,42,0.55)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 12000 }
      },
        React.createElement('div', { className: 'card', style: { maxWidth: 400, width: '90%', padding: 20, borderRadius: 12 } },
          React.createElement('h4', { style: { margin: '0 0 8px' } }, 'Clear Activity History?'),
          React.createElement('p', { style: { fontSize: '0.84rem', color: 'var(--text-secondary)', margin: '0 0 14px' } },
            'This will delete local Activity diagnostic records. Business data and audit logs are unaffected.'
          ),
          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8 } },
            React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: () => setShowClearConfirm(false) }, 'Cancel'),
            React.createElement('button', { type: 'button', className: 'btn btn-danger btn-sm', onClick: handleClear }, 'Clear Activity')
          )
        )
      )
    );
  }

  // ── 4. Universal Developer Access Modal (works on ALL blocking/lock/restriction screens) ──
  function DeveloperAccessUniversalModal({ isOpen, onClose }) {
    const [unlocked, setUnlocked] = useState(false);
    const [pin, setPin] = useState('');
    const [error, setError] = useState('');
    const [submitting, setSubmitting] = useState(false);
    const pinInputRef = useRef(null);

    useEffect(() => {
      if (!isOpen) return;
      // Always require fresh Developer Access PIN verification on open
      setUnlocked(false);
      setPin('');
      setError('');
    }, [isOpen]);

    const handleClose = async () => {
      try {
        await ActivityApi.lockDev();
      } catch (_) {}
      setUnlocked(false);
      setPin('');
      setError('');
      if (onClose) onClose();
    };

    useEffect(() => {
      if (!isOpen) return;
      const onKeyDown = (e) => {
        if (e.key === 'Escape') handleClose();
      };
      window.addEventListener('keydown', onKeyDown);
      return () => window.removeEventListener('keydown', onKeyDown);
    }, [isOpen]);

    if (!isOpen) return null;

    const handleVerify = async (e) => {
      if (e && e.preventDefault) e.preventDefault();
      if (!pin.trim() || submitting) return;
      setSubmitting(true);
      setError('');
      try {
        const res = await ActivityApi.verifyDevPin(pin.trim());
        if (res && res.unlocked) {
          setUnlocked(true);
          setPin('');
        } else {
          setPin('');
          setError('Incorrect PIN. Please try again.');
          setTimeout(() => { pinInputRef.current && pinInputRef.current.focus(); }, 0);
        }
      } catch (_) {
        setPin('');
        setError('Incorrect PIN. Please try again.');
        setTimeout(() => { pinInputRef.current && pinInputRef.current.focus(); }, 0);
      } finally {
        setSubmitting(false);
      }
    };

    const handleLock = async () => {
      await ActivityApi.lockDev();
      setUnlocked(false);
      setPin('');
    };

    return React.createElement('div', {
      'data-testid': 'universal-developer-access-modal',
      style: {
        position: 'fixed', inset: 0, background: 'rgba(15,23,42,0.72)', backdropFilter: 'blur(4px)',
        display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 200000, padding: 16
      },
      onClick: (e) => { if (e.target === e.currentTarget) handleClose(); }
    },
      React.createElement('div', {
        className: 'card',
        style: {
          width: unlocked ? 'min(1120px, 96vw)' : 'min(480px, 94vw)',
          maxHeight: '92vh', display: 'flex', flexDirection: 'column',
          padding: 0, borderRadius: 14, overflow: 'hidden', background: 'var(--bg-card)'
        }
      },
        React.createElement('div', {
          style: {
            padding: '14px 20px', borderBottom: '1px solid var(--border)',
            display: 'flex', justifyContent: 'space-between', alignItems: 'center'
          }
        },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
            React.createElement('span', null, '🛠️'),
            React.createElement('strong', { style: { fontSize: '1rem' } }, 'Developer Access — Activity & Diagnostics')
          ),
          React.createElement('div', { style: { display: 'flex', gap: 8, alignItems: 'center' } },
            unlocked && React.createElement('button', { type: 'button', className: 'btn btn-outline btn-sm', onClick: handleLock }, '🔒 Lock'),
            React.createElement('button', { type: 'button', className: 'btn btn-ghost btn-sm', onClick: handleClose }, 'Close ✕')
          )
        ),
        React.createElement('div', { style: { padding: 20, overflowY: 'auto', flex: 1 } },
          !unlocked
            ? React.createElement('form', { onSubmit: handleVerify, style: { display: 'flex', flexDirection: 'column', gap: 12 } },
                React.createElement('p', { style: { margin: 0, fontSize: '0.86rem', color: 'var(--text-secondary)', lineHeight: 1.5 } },
                  'Enter the Developer PIN to inspect Activity diagnostics and export sanitized troubleshooting packages. Opening Developer Access does not unlock the business application or bypass licence/PIN restrictions.'
                ),
                React.createElement('div', { style: { display: 'flex', gap: 8 } },
                  React.createElement('input', {
                    ref: pinInputRef,
                    type: 'password',
                    inputMode: 'numeric',
                    autoComplete: 'off',
                    autoFocus: true,
                    placeholder: 'Enter Developer PIN',
                    value: pin,
                    onChange: (e) => { setPin(e.target.value); if (error) setError(''); },
                    style: { flex: 1, padding: '10px 12px', borderRadius: 8, border: '1px solid var(--border)', background: 'var(--bg-secondary, #f8fafc)', color: 'var(--text)' }
                  }),
                  React.createElement('button', { type: 'submit', className: 'btn btn-primary', disabled: submitting || !pin.trim() },
                    submitting ? 'Verifying...' : 'Unlock'
                  )
                ),
                error && React.createElement('div', { role: 'alert', style: { color: '#dc2626', fontSize: '0.82rem', fontWeight: 600 } }, error)
              )
            : React.createElement(DeveloperAccessActivityView, null)
        )
      )
    );
  }

  function DeveloperAccessTriggerButton({ style = {}, corner = false }) {
    if (corner) {
      return React.createElement('button', {
        type: 'button',
        'data-testid': 'developer-access-btn',
        onClick: () => global.openDeveloperAccessModal && global.openDeveloperAccessModal(),
        onMouseEnter: (e) => { e.currentTarget.style.opacity = '1'; },
        onMouseLeave: (e) => { e.currentTarget.style.opacity = '0.55'; },
        style: {
          position: 'fixed',
          bottom: 12,
          right: 16,
          zIndex: 100000,
          background: 'transparent',
          border: 'none',
          padding: '4px 6px',
          fontSize: '11px',
          fontWeight: 500,
          color: 'var(--text-secondary, #94a3b8)',
          opacity: 0.55,
          cursor: 'pointer',
          transition: 'opacity 150ms ease',
          ...style
        }
      }, 'Developer Access');
    }
    return React.createElement('button', {
      type: 'button',
      'data-testid': 'developer-access-btn',
      className: 'btn btn-outline btn-sm',
      onClick: () => global.openDeveloperAccessModal && global.openDeveloperAccessModal(),
      style: {
        display: 'inline-flex', alignItems: 'center', gap: 6,
        fontSize: '0.78rem', fontWeight: 600, ...style
      }
    }, '🛠️ Developer Access');
  }

  global.DeveloperAccessActivityView = DeveloperAccessActivityView;
  global.DeveloperAccessUniversalModal = DeveloperAccessUniversalModal;
  global.DeveloperAccessTriggerButton = DeveloperAccessTriggerButton;
})(window);
