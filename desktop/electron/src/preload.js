/**
 * RupeeCRM Desktop - Secure Preload Bridge
 *
 * Enforces strict context isolation and provides an allowlisted,
 * validated API bridge between the Renderer and Main process.
 */

const { contextBridge, ipcRenderer } = require('electron');

// Disallowed URL schemes for external opening to prevent protocol hijacking
const ALLOWED_EXTERNAL_PROTOCOLS = new Set(['http:', 'https:', 'mailto:']);

contextBridge.exposeInMainWorld('rupeeDesktop', {
  isElectron: true,

  // App & Version Info
  getVersion: () => ipcRenderer.invoke('app:get-version'),

  // Backend Health & Status
  getBackendStatus: () => ipcRenderer.invoke('backend:get-status'),
  getDiagnostics: () => ipcRenderer.invoke('diagnostics:get-info'),

  // Directory & System Actions
  openLogsFolder: () => ipcRenderer.invoke('system:open-logs'),
  openDataFolder: () => ipcRenderer.invoke('system:open-data'),
  restartBackend: () => ipcRenderer.invoke('backend:restart'),

  // Window Controls
  minimizeWindow: () => ipcRenderer.send('window:minimize'),
  maximizeWindow: () => ipcRenderer.send('window:maximize'),
  closeWindow: () => ipcRenderer.send('window:close'),

  // Safe External Navigation
  openExternal: (urlStr) => {
    if (typeof urlStr !== 'string') return;
    try {
      const parsed = new URL(urlStr);
      if (ALLOWED_EXTERNAL_PROTOCOLS.has(parsed.protocol)) {
        ipcRenderer.send('system:open-external', urlStr);
      } else {
        console.warn('Blocked opening untrusted external protocol:', parsed.protocol);
      }
    } catch (e) {
      console.error('Invalid URL provided to openExternal:', e);
    }
  },

  // Native Document & Backup Actions (Print & Save)
  savePdf: (base64Data, defaultFilename) => ipcRenderer.invoke('pdf:save', { base64Data, defaultFilename }),
  saveBackup: (payload) => ipcRenderer.invoke('backup:save', payload),
  printPdf: (payload, options) => {
    if (typeof payload === 'string') {
      return ipcRenderer.invoke('pdf:print', { base64Data: payload, options });
    }
    return ipcRenderer.invoke('pdf:print', { ...(payload || {}), options: options || (payload && payload.options) });
  },

  // Session Token Synchronization
  setSessionToken: (token) => {
    if (typeof token === 'string') {
      ipcRenderer.send('session:set-token', token);
    }
  },

  // OTA Updater Controls
  updater: {
    pause: () => ipcRenderer.invoke('updater:pause'),
    resume: () => ipcRenderer.invoke('updater:resume'),
    retry: () => ipcRenderer.invoke('updater:retry'),
    install: (payload) => ipcRenderer.invoke('updater:install', payload),
    cancel: () => ipcRenderer.invoke('updater:cancel'),
    selectManualPackage: (options) => ipcRenderer.invoke('updater:select-manual-package', options),
    getDiagnostics: () => ipcRenderer.invoke('updater:diagnostics')
  },

  // Telegram Remote Assistant Secure Bridge (Write-Only Credentials)
  telegram: {
    configure: (payload) => ipcRenderer.invoke('telegram:configure', payload),
    getStatus: () => ipcRenderer.invoke('telegram:get-status'),
    toggle: (payload) => ipcRenderer.invoke('telegram:toggle', payload),
    generateChallenge: (payload) => ipcRenderer.invoke('telegram:generate-challenge', payload),
    getUsers: () => ipcRenderer.invoke('telegram:get-users'),
    approveUser: (payload) => ipcRenderer.invoke('telegram:approve-user', payload),
    sendTestMessage: (payload) => ipcRenderer.invoke('telegram:send-test-message', payload),
    revokeUser: (payload) => ipcRenderer.invoke('telegram:revoke-user', payload),
    resumePoller: () => ipcRenderer.invoke('telegram:resume-poller'),
    disconnect: () => ipcRenderer.invoke('telegram:disconnect')
  },

  // Offline-capable Developer Access & Activity Diagnostics
  developerAccess: {
    status: () => ipcRenderer.invoke('developer-access:status'),
    verify: (pin) => ipcRenderer.invoke('developer-access:verify', { pin }),
    lock: () => ipcRenderer.invoke('developer-access:lock'),
    openWindow: () => ipcRenderer.invoke('developer-access:open-window')
  },
  activity: {
    list: (params) => ipcRenderer.invoke('activity:list', params),
    trace: (traceId) => ipcRenderer.invoke('activity:trace', { traceId }),
    exportPackage: (params) => ipcRenderer.invoke('activity:export', params),
    clear: () => ipcRenderer.invoke('activity:clear'),
    record: (events) => ipcRenderer.invoke('activity:record', events),
    setRecording: (enabled) => ipcRenderer.invoke('activity:set-recording', { enabled })
  },

  // Event Listeners for State Updates
  onBackendStateChange: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const subscription = (event, data) => callback(data);
    ipcRenderer.on('backend:state-change', subscription);
    return () => ipcRenderer.removeListener('backend:state-change', subscription);
  }
});
