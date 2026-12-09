/**
 * RupeeCRM Desktop - Electron Main Process
 *
 * Responsibilities:
 * - Native application window, tray, and taskbar identity
 * - Single-instance enforcement and secondary invocation focusing
 * - Bundled Java Supervisor lifecycle and health readiness polling
 * - Graceful coordinated shutdown preventing orphaned Java processes
 * - Context-isolated, sandbox-compliant security architecture
 * - Seamless integration with existing Spring Boot backend & in-app updater
 */

const electron = require('electron');
const isElectron = typeof electron === 'object' && electron !== null && !!electron.app;

const app = isElectron ? electron.app : {
  isPackaged: false,
  getVersion: () => {
    try {
      const p = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'package.json'), 'utf8'));
      return p.version || '1.0.0';
    } catch (e) {
      return '1.0.0';
    }
  },
  getPath: (name) => path.join(process.env.LOCALAPPDATA || process.env.HOME || '.', '.rupeecrm'),
  requestSingleInstanceLock: () => true,
  setAppUserModelId: () => { },
  getLoginItemSettings: () => ({ openAtLogin: false }),
  setLoginItemSettings: () => { },
  quit: () => { },
  on: () => { },
  whenReady: () => new Promise(() => { })
};
const BrowserWindow = isElectron ? electron.BrowserWindow : class { };
const Tray = isElectron ? electron.Tray : class { };
const Menu = isElectron ? electron.Menu : class { static buildFromTemplate() { return {}; } static setApplicationMenu() { } };
const ipcMain = isElectron ? electron.ipcMain : { handle: () => { }, on: () => { } };
const shell = isElectron ? electron.shell : { openPath: () => { }, openExternal: () => { } };
const dialog = isElectron ? electron.dialog : { showSaveDialogSync: () => null };
const session = isElectron ? electron.session : null;
const nativeImage = isElectron ? electron.nativeImage : { createFromPath: () => ({ isEmpty: () => true }) };
const safeStorage = isElectron && electron.safeStorage ? electron.safeStorage : {
  isEncryptionAvailable: () => false,
  encryptString: (str) => Buffer.from(str, 'utf8'),
  decryptString: (buf) => buf.toString('utf8')
};

const path = require('path');
const http = require('http');
const net = require('net');
const fs = require('fs');
const crypto = require('crypto');
const { pathToFileURL } = require('url');
const child_process = require('child_process');
const { createRendererWatchdog, buildRecoveryHtml } = require('./rendererWatchdog');
const { createActivityStore, verifyDeveloperPinOffline } = require('./activityStore');
let activityStore = null;
let offlineDeveloperUnlocked = false;
function getActivityStore() {
  if (!activityStore && dirs && dirs.dataDir) {
    activityStore = createActivityStore({ dataDir: dirs.dataDir, appVersion: app ? app.getVersion() : '1.0.0' });
  }
  return activityStore;
}

// Ephemeral 256-bit loopback bridge authentication secret (per-launch)
const INTERNAL_BRIDGE_SECRET = process.env.RUPEECRM_INTERNAL_BRIDGE_SECRET || crypto.randomBytes(32).toString('hex');

if (process.env.RUPEECRM_DATA_DIR) {
  const customUserData = path.join(path.resolve(process.env.RUPEECRM_DATA_DIR), 'electron_userdata');
  try {
    fs.mkdirSync(customUserData, { recursive: true });
    app.setPath('userData', customUserData);
  } catch (e) {
    console.warn('[RupeeCRM] Could not set custom userData:', e.message);
  }
}

// =========================================================================
// 1. Single Instance Lock
// =========================================================================
const gotTheLock = app.requestSingleInstanceLock();
if (!gotTheLock) {
  console.log('[RupeeCRM] Another desktop instance is already running. Exiting secondary launcher.');
  app.quit();
  process.exit(0);
}

// App Configuration & Constants
const PORT = parseInt(process.env.RUPEECRM_PORT || '28080', 10);
const APP_URL = `http://localhost:${PORT}/`;
const HEALTH_URL = `http://127.0.0.1:${PORT}/api/health`;
const IDENTITY_URL = `http://127.0.0.1:${PORT}/api/system/runtime-identity`;
const SHUTDOWN_URL = `http://127.0.0.1:${PORT}/api/shutdown`;

// Global State
let mainWindow = null;
let splashWindow = null;
let diagnosticsWindow = null;
let tray = null;
let supervisorProcess = null;
let isQuitting = false;
let startHidden = false;
let backendHealthy = false;
let hasShownTrayNotice = false;
let recentLogs = [];
let legacyMigrationDetected = false;
let legacyMigrationDetails = [];
let activeBackendIdentity = null;
let unidentifiedProcessConflict = null;

function logMessage(msg) {
  const line = `[${new Date().toLocaleTimeString()}] ${msg}`;
  console.log(line);
  recentLogs.push(line);
  if (recentLogs.length > 50) recentLogs.shift();
}

// Inspect Launch Arguments
for (const arg of process.argv) {
  if (arg === '--hidden' || arg === '--background' || arg === '-b') {
    startHidden = true;
  }
}

// Set Windows AppUserModelId for proper taskbar grouping & notifications
if (process.platform === 'win32') {
  app.setAppUserModelId('com.rupeecrm.desktop');
}

// =========================================================================
// 2. Path Resolution (Authoritative Local Storage & Binaries)
// =========================================================================
function resolveDirectories() {
  let dataDir, logsDir, backupsDir, stagingDir, appBaseDir;

  if (process.platform === 'win32') {
    const localAppData = process.env.LOCALAPPDATA || path.join(process.env.USERPROFILE || 'C:\\', 'AppData', 'Local');
    const root = path.join(localAppData, 'RupeeCRM');
    dataDir = path.join(root, 'data');
    logsDir = path.join(root, 'logs');
    backupsDir = path.join(root, 'backups');
    stagingDir = path.join(root, 'staging');
    appBaseDir = path.join(root, 'app');
  } else {
    const userData = app.getPath('userData');
    dataDir = path.join(userData, 'data');
    logsDir = path.join(userData, 'logs');
    backupsDir = path.join(userData, 'backups');
    stagingDir = path.join(userData, 'staging');
    appBaseDir = path.join(userData, 'app');
  }

  if (process.env.RUPEECRM_DATA_DIR) {
    dataDir = path.resolve(process.env.RUPEECRM_DATA_DIR);
  }

  try {
    fs.mkdirSync(dataDir, { recursive: true });
    fs.mkdirSync(logsDir, { recursive: true });
    fs.mkdirSync(backupsDir, { recursive: true });
    fs.mkdirSync(stagingDir, { recursive: true });
  } catch (e) {
    console.warn('[RupeeCRM] Could not ensure directory structure:', e.message);
  }

  return { dataDir, logsDir, backupsDir, stagingDir, appBaseDir };
}

const dirs = resolveDirectories();

function resolveAssetPath(assetName) {
  const appPath = typeof app.getAppPath === 'function' ? app.getAppPath() : __dirname;
  const resPath = process.resourcesPath || path.join(__dirname, '..');
  const candidates = [
    path.join(__dirname, '..', 'assets', assetName),
    path.join(appPath, 'assets', assetName),
    path.join(resPath, assetName),
    path.join(resPath, 'assets', assetName)
  ];
  for (const c of candidates) {
    if (fs.existsSync(c)) {
      return c;
    }
  }
  return candidates[0];
}

function resolveJavaRuntime() {
  if (app.isPackaged) {
    const jreExe = process.platform === 'win32'
      ? path.join(process.resourcesPath, 'jre', 'bin', 'javaw.exe')
      : path.join(process.resourcesPath, 'jre', 'bin', 'java');
    if (fs.existsSync(jreExe)) return jreExe;

    const jreExeFallback = process.platform === 'win32'
      ? path.join(process.resourcesPath, 'jre', 'bin', 'java.exe')
      : jreExe;
    if (fs.existsSync(jreExeFallback)) return jreExeFallback;
  }

  // Development environment fallbacks
  if (process.env.JAVA_HOME) {
    const devJava = path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'javaw.exe' : 'java');
    if (fs.existsSync(devJava)) return devJava;
  }
  if (process.platform === 'darwin') {
    try {
      const jh = child_process.execSync('/usr/libexec/java_home', { encoding: 'utf8' }).trim();
      if (jh && fs.existsSync(path.join(jh, 'bin', 'java'))) {
        return path.join(jh, 'bin', 'java');
      }
    } catch (e) { }
  }
  return process.platform === 'win32' ? 'javaw' : 'java';
}

function resolveLauncherJar() {
  if (app.isPackaged) {
    const jar = path.join(process.resourcesPath, 'launcher.jar');
    if (fs.existsSync(jar)) return jar;
  }

  // Check workspace built target
  const candidate = path.resolve(__dirname, '../../../launcher/target/launcher-0.0.1-SNAPSHOT.jar');
  if (fs.existsSync(candidate)) return candidate;

  return null;
}

// =========================================================================
// 3. Backend Health, Lifecycle & Supervisor Management
// =========================================================================
function checkBackendHealth(timeoutMs = 1500) {
  return new Promise((resolve) => {
    const req = http.get(HEALTH_URL, { timeout: timeoutMs }, (res) => {
      resolve(res.statusCode === 200);
    });
    req.on('error', () => resolve(false));
    req.on('timeout', () => {
      req.destroy();
      resolve(false);
    });
  });
}

function isPortListening(port, timeoutMs = 400) {
  return new Promise((resolve) => {
    const socket = new net.Socket();
    let settled = false;

    const cleanup = (status) => {
      if (!settled) {
        settled = true;
        socket.destroy();
        resolve(status);
      }
    };

    socket.setTimeout(timeoutMs);
    socket.once('connect', () => cleanup(true));
    socket.once('timeout', () => cleanup(false));
    socket.once('error', () => cleanup(false));

    socket.connect(port, '127.0.0.1');
  });
}

function inspectListeningProcess(port) {
  return new Promise((resolve) => {
    if (process.platform === 'win32') {
      const psCmd = `powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "$c = Get-NetTCPConnection -LocalPort ${port} -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1; if ($c) { $p = Get-CimInstance Win32_Process -Filter \\"ProcessId = $($c.OwningProcess)\\" -ErrorAction SilentlyContinue; if ($p) { [PSCustomObject]@{ pid = $p.ProcessId; name = $p.Name; path = $p.ExecutablePath; cmd = $p.CommandLine } | ConvertTo-Json -Compress } else { [PSCustomObject]@{ pid = $c.OwningProcess; name = ''; path = ''; cmd = '' } | ConvertTo-Json -Compress } }"`;
      child_process.exec(psCmd, { timeout: 3500 }, (err, stdout) => {
        if (err || !stdout || !stdout.trim()) {
          try {
            const netstatOut = child_process.execSync('netstat -ano -p tcp', { encoding: 'utf8', timeout: 2000 });
            const line = netstatOut.split(/\r?\n/).find(l => l.includes(`:${port}`) && l.includes('LISTENING'));
            if (line) {
              const parts = line.trim().split(/\s+/);
              const pid = parseInt(parts[parts.length - 1], 10);
              if (!isNaN(pid)) {
                return resolve({ pid, name: 'unknown', executablePath: '', commandLine: '', isRupeeCRM: false });
              }
            }
          } catch (ignored) { }
          return resolve({ pid: null, name: '', executablePath: '', commandLine: '', isRupeeCRM: false });
        }
        try {
          const parsed = JSON.parse(stdout.trim());
          const cmd = (parsed.cmd || '').toLowerCase();
          const pPath = (parsed.path || '').toLowerCase();
          const pName = (parsed.name || '').toLowerCase();
          const isRupeeCRM = cmd.includes('rupeecrm') || cmd.includes('billsoft') || cmd.includes('launcher.jar') ||
            pPath.includes('rupeecrm') || pPath.includes('simple-billing') || pName.includes('rupeecrm');
          resolve({
            pid: parsed.pid || null,
            name: parsed.name || '',
            executablePath: parsed.path || '',
            commandLine: parsed.cmd || '',
            isRupeeCRM
          });
        } catch (e) {
          resolve({ pid: null, name: '', executablePath: '', commandLine: '', isRupeeCRM: false });
        }
      });
    } else {
      // macOS / Linux
      child_process.exec(`lsof -nP -iTCP:${port} -sTCP:LISTEN -t`, { timeout: 2500 }, (err, stdout) => {
        if (err || !stdout || !stdout.trim()) {
          return resolve({ pid: null, name: '', executablePath: '', commandLine: '', isRupeeCRM: false });
        }
        const pid = parseInt(stdout.trim().split(/\s+/)[0], 10);
        if (isNaN(pid)) {
          return resolve({ pid: null, name: '', executablePath: '', commandLine: '', isRupeeCRM: false });
        }
        child_process.exec(`ps -p ${pid} -o comm=,args=`, { timeout: 2000 }, (err2, stdout2) => {
          const raw = stdout2 ? stdout2.trim() : '';
          const lower = raw.toLowerCase();
          const isRupeeCRM = lower.includes('rupeecrm') || lower.includes('billsoft') || lower.includes('launcher') || lower.includes('simple-billing');
          resolve({
            pid,
            name: raw.split(/\s+/)[0] || '',
            executablePath: raw.split(/\s+/)[0] || '',
            commandLine: raw,
            isRupeeCRM
          });
        });
      });
    }
  });
}

function getBackendRuntimeIdentity(timeoutMs = 1500) {
  return new Promise((resolve) => {
    // 1. First query authoritative /api/system/runtime-identity endpoint
    const req = http.get(IDENTITY_URL, { timeout: timeoutMs }, (res) => {
      if (res.statusCode === 200) {
        let data = '';
        res.on('data', (chunk) => { data += chunk; });
        res.on('end', () => {
          try {
            const json = JSON.parse(data);
            return resolve({
              version: json.version || null,
              commit: json.commit || null,
              buildTimestamp: json.buildTimestamp || null,
              pid: json.pid || null,
              warPath: json.warPath || null,
              service: json.service || 'RupeeCRM',
              authoritative: true
            });
          } catch (e) {
            // fallback to /api/health
          }
        });
        return;
      }

      // 2. Fallback to /api/health
      queryHealthFallback(resolve, timeoutMs);
    });

    req.on('error', () => queryHealthFallback(resolve, timeoutMs));
    req.on('timeout', () => {
      req.destroy();
      resolve(null);
    });
  });
}

function queryHealthFallback(resolve, timeoutMs) {
  const req = http.get(HEALTH_URL, { timeout: timeoutMs }, (res) => {
    if (res.statusCode !== 200) return resolve(null);
    let data = '';
    res.on('data', (chunk) => { data += chunk; });
    res.on('end', () => {
      try {
        const json = JSON.parse(data);
        resolve({
          version: json.version || null,
          commit: json.commit || null,
          pid: json.pid || null,
          service: json.service || null,
          authoritative: false
        });
      } catch (e) {
        resolve(null);
      }
    });
  });
  req.on('error', () => resolve(null));
  req.on('timeout', () => {
    req.destroy();
    resolve(null);
  });
}

function normalizeVersionStr(v) {
  if (!v || typeof v !== 'string') return '';
  return v.trim().replace(/^[vV]+/, '').trim();
}

function formatDisplayVersionStr(v) {
  const norm = normalizeVersionStr(v);
  return norm ? `v${norm}` : '';
}

function compareAppVersions(v1, v2) {
  const s1 = normalizeVersionStr(v1);
  const s2 = normalizeVersionStr(v2);
  if (!s1 && !s2) return 0;
  if (!s1) return -1;
  if (!s2) return 1;
  const p1 = s1.split(/[-+]/)[0].split('.');
  const p2 = s2.split(/[-+]/)[0].split('.');
  const max = Math.max(p1.length, p2.length);
  for (let i = 0; i < max; i++) {
    const n1 = parseInt((p1[i] || '0').replace(/\D/g, ''), 10) || 0;
    const n2 = parseInt((p2[i] || '0').replace(/\D/g, ''), 10) || 0;
    if (n1 !== n2) return n1 > n2 ? 1 : -1;
  }
  return 0;
}

function cleanLegacyStartupEntries() {
  if (process.platform !== 'win32') return;

  try {
    // 1. Inspect and remove legacy Startup folder VBS script from v1.0.280
    const appData = process.env.APPDATA || path.join(process.env.USERPROFILE || 'C:\\', 'AppData', 'Roaming');
    const startupDir = path.join(appData, 'Microsoft', 'Windows', 'Start Menu', 'Programs', 'Startup');
    const vbsPath = path.join(startupDir, 'RupeeCRM.vbs');

    if (fs.existsSync(vbsPath)) {
      try {
        const content = fs.readFileSync(vbsPath, 'utf8');
        if (/rupeecrm|billsoft/i.test(content)) {
          fs.unlinkSync(vbsPath);
          legacyMigrationDetected = true;
          legacyMigrationDetails.push(`Removed legacy startup script: ${vbsPath}`);
          logMessage(`[Migration] Cleaned legacy startup script: ${vbsPath}`);
        }
      } catch (err) {
        logMessage(`[Migration] Notice: Could not remove legacy VBS script: ${err.message}`);
      }
    }

    // 2. Inspect and remove legacy HKCU Run registry value from v1.0.280
    try {
      const queryOut = child_process.execSync(
        'reg query "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run" /v RupeeCRMService',
        { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 2000 }
      );
      if (/rupeecrm|billsoft/i.test(queryOut)) {
        child_process.execSync(
          'reg delete "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run" /v RupeeCRMService /f',
          { stdio: ['ignore', 'pipe', 'ignore'], timeout: 2000 }
        );
        legacyMigrationDetected = true;
        legacyMigrationDetails.push('Removed legacy registry Run key: RupeeCRMService');
        logMessage('[Migration] Cleaned legacy registry key: HKCU Run -> RupeeCRMService');
      }
    } catch (ignored) { }

    // 3. Clean legacy jpackage binary directory if present alongside modern installation
    const localAppData = process.env.LOCALAPPDATA || path.join(process.env.USERPROFILE || 'C:\\', 'AppData', 'Local');
    const legacyAppDir = path.join(localAppData, 'Programs', 'RupeeCRM', 'app');
    const legacyCfg = path.join(legacyAppDir, 'RupeeCRM.cfg');
    if (fs.existsSync(legacyCfg)) {
      try {
        fs.rmSync(legacyAppDir, { recursive: true, force: true });
        legacyMigrationDetected = true;
        legacyMigrationDetails.push(`Removed stale jpackage app directory: ${legacyAppDir}`);
        logMessage(`[Migration] Cleaned stale jpackage directory: ${legacyAppDir}`);
      } catch (err) {
        logMessage(`[Migration] Notice: Could not remove stale jpackage app dir: ${err.message}`);
      }
    }
  } catch (err) {
    logMessage(`[Migration] Error during legacy cleanup: ${err.message}`);
  }
}

let currentSessionToken = null;

function sendBackendRequest(method, reqPath, postData = null, timeoutMs = 4000, authToken = null) {
  return new Promise((resolve, reject) => {
    try {
      const token = authToken || currentSessionToken;
      const headers = {
        'User-Agent': 'RupeeCRM-Desktop-Electron',
        'Content-Type': 'application/json'
      };
      if (token) {
        headers['Authorization'] = `Bearer ${token}`;
        headers['X-Auth-Token'] = token;
      }
      const options = {
        hostname: '127.0.0.1',
        port: PORT,
        path: reqPath,
        method: method,
        timeout: timeoutMs,
        headers: headers
      };
      if (postData) {
        const bodyStr = typeof postData === 'string' ? postData : JSON.stringify(postData);
        options.headers['Content-Length'] = Buffer.byteLength(bodyStr);
      }
      const req = http.request(options, (res) => {
        let data = '';
        res.on('data', chunk => { data += chunk; });
        res.on('end', () => {
          try {
            resolve({ statusCode: res.statusCode, body: data ? JSON.parse(data) : {} });
          } catch (e) {
            resolve({ statusCode: res.statusCode, body: data });
          }
        });
      });
      req.on('error', (err) => reject(err));
      req.on('timeout', () => {
        req.destroy();
        reject(new Error('Request timed out to ' + reqPath));
      });
      if (postData) {
        const bodyStr = typeof postData === 'string' ? postData : JSON.stringify(postData);
        req.write(bodyStr);
      }
      req.end();
    } catch (e) {
      reject(e);
    }
  });
}

async function triggerGracefulBackendShutdown(targetPort = PORT) {
  logMessage(`Triggering graceful backend HTTP shutdown on port ${targetPort}...`);
  return new Promise((resolve) => {
    try {
      const req = http.request(
        {
          hostname: '127.0.0.1',
          port: targetPort,
          path: '/api/shutdown',
          method: 'POST',
          timeout: 2000
        },
        (res) => {
          resolve(res.statusCode === 200);
        }
      );
      req.on('error', () => resolve(false));
      req.on('timeout', () => {
        req.destroy();
        resolve(false);
      });
      req.end();
    } catch (e) {
      resolve(false);
    }
  });
}

async function terminateRupeeCRMProcess(procInfo, maxWaitMs = 6000, targetPort = PORT) {
  if (!procInfo || !procInfo.isRupeeCRM) {
    logMessage('Refusing to terminate process: Target process is not verified as RupeeCRM.');
    return false;
  }

  logMessage(`Initiating controlled shutdown of RupeeCRM process (PID: ${procInfo.pid || 'unknown'}) on port ${targetPort}...`);

  // Step 1: Attempt graceful HTTP shutdown signal
  await triggerGracefulBackendShutdown(targetPort);

  // Wait up to 1500ms for port to release naturally
  const start = Date.now();
  while (Date.now() - start < 1500) {
    const stillListening = await isPortListening(targetPort, 250);
    if (!stillListening) {
      logMessage(`Backend (PID: ${procInfo.pid}) exited cleanly following HTTP shutdown signal.`);
      return true;
    }
    await new Promise((r) => setTimeout(r, 200));
  }

  // Step 2: Target-specific PID termination (OS-level fallback)
  if (procInfo.pid) {
    logMessage(`Backend still active after graceful shutdown signal. Terminating verified RupeeCRM PID ${procInfo.pid}...`);
    try {
      if (process.platform === 'win32') {
        try {
          const ppidScript = `powershell -NoProfile -NonInteractive -Command "$p = Get-CimInstance Win32_Process -Filter \\"ProcessId = ${procInfo.pid}\\"; if ($p -and $p.ParentProcessId) { $parent = Get-CimInstance Win32_Process -Filter \\"ProcessId = $($p.ParentProcessId)\\"; if ($parent -and ($parent.Name -like '*java*.exe' -or $parent.CommandLine -match 'launcher')) { Stop-Process -Id $parent.ProcessId -Force -ErrorAction SilentlyContinue } }"`;
          child_process.execSync(ppidScript, { stdio: 'ignore', timeout: 3000 });
        } catch (_) { }
        child_process.execSync(`taskkill /PID ${procInfo.pid} /F /T`, { stdio: 'ignore', timeout: 3000 });
      } else {
        process.kill(procInfo.pid, 'SIGKILL');
      }
    } catch (err) {
      logMessage(`Notice: Process termination command returned: ${err.message}`);
    }
  }

  // Step 3: Wait for port to become available
  const deadline = Date.now() + maxWaitMs;
  while (Date.now() < deadline) {
    const occupied = await isPortListening(targetPort, 250);
    if (!occupied) {
      logMessage(`Port ${targetPort} confirmed released.`);
      return true;
    }
    await new Promise((r) => setTimeout(r, 250));
  }

  logMessage(`Warning: Port ${targetPort} remained occupied after termination attempts.`);
  return false;
}

async function waitForBackend(maxSeconds = 60, onProgress = null, enforceVersionMatch = false) {
  const start = Date.now();
  const maxMs = maxSeconds * 1000;
  let attempts = 0;
  const packagedVer = app ? app.getVersion() : null;

  while (Date.now() - start < maxMs) {
    attempts++;
    const healthy = await checkBackendHealth(1200);
    if (healthy) {
      const identity = await getBackendRuntimeIdentity(1500);
      if (enforceVersionMatch && packagedVer && identity && identity.version) {
        const cmp = compareAppVersions(packagedVer, identity.version);
        if (cmp !== 0) {
          logMessage(`CRITICAL: Backend runtime version (v${identity.version}) does not match packaged Electron application version (v${packagedVer})!`);
          backendHealthy = false;
          activeBackendIdentity = identity;
          updateTrayMenu();
          return false;
        }
      }
      backendHealthy = true;
      activeBackendIdentity = identity;
      updateTrayMenu();
      migrateOldTelegramCredentialIfNeeded();
      return true;
    }

    if (onProgress) {
      if (attempts < 6) {
        onProgress('Initializing RupeeCRM supervisor & JVM...');
      } else if (attempts < 15) {
        onProgress('Starting Spring Boot application engine...');
      } else {
        onProgress('Verifying database schema & business services...');
      }
    }

    await new Promise((r) => setTimeout(r, 600));
  }
  return false;
}

async function startJavaSupervisor() {
  cleanLegacyStartupEntries();

  const packagedVer = app.getVersion();
  logMessage(`Evaluating backend lifecycle. Packaged Electron version: v${packagedVer}`);

  // Purge any obsolete AppData WAR copy before evaluating or launching supervisor
  try {
    const localAppData = process.env.LOCALAPPDATA;
    if (localAppData) {
      const staleWar = path.join(localAppData, 'RupeeCRM', 'app', 'rupeecrm.war');
      if (fs.existsSync(staleWar)) {
        try {
          fs.unlinkSync(staleWar);
          logMessage(`Purged obsolete AppData WAR on startup: ${staleWar}`);
        } catch (_) { }
      }
    }
  } catch (_) { }

  const portOccupied = await isPortListening(PORT, 300);

  if (portOccupied) {
    logMessage(`Port ${PORT} is occupied. Inspecting owning process & backend identity...`);
    // First query authoritative backend identity endpoint directly
    let identity = await getBackendRuntimeIdentity(1000);
    let procInfo = null;

    if (identity && identity.service === 'RupeeCRM') {
      procInfo = {
        pid: identity.pid || null,
        name: 'java',
        executablePath: '',
        commandLine: '',
        isRupeeCRM: true
      };
    } else {
      procInfo = await inspectListeningProcess(PORT);
    }
    const runningVer = identity ? identity.version : null;

    logMessage(`Process on port ${PORT}: PID=${procInfo.pid || 'unknown'}, isRupeeCRM=${procInfo.isRupeeCRM}, reportedVersion=${runningVer || 'UNKNOWN'}`);

    if (!procInfo.isRupeeCRM) {
      // Case D-unidentified: Unrelated process occupying port
      logMessage(`CRITICAL: Port ${PORT} is occupied by an unidentified non-RupeeCRM process (PID: ${procInfo.pid}, Path: ${procInfo.executablePath}).`);
      unidentifiedProcessConflict = procInfo;
      updateSplashStatus(`Port ${PORT} is occupied by an unidentified process (${procInfo.name || 'PID ' + procInfo.pid}). Startup halted for safety.`, true);
      showDiagnosticsWindow();
      return false;
    }

    // Process IS verified as RupeeCRM
    if (!runningVer) {
      // Case D-legacy: Legacy RupeeCRM without version reporting (e.g. v1.0.280)
      logMessage(`Legacy RupeeCRM process detected on port ${PORT} (PID ${procInfo.pid}) without version metadata. Migrating to packaged v${packagedVer}...`);
      updateSplashStatus('Migrating legacy RupeeCRM backend process...');
      const terminated = await terminateRupeeCRMProcess(procInfo);
      if (!terminated) {
        logMessage('Failed to release port from legacy RupeeCRM process.');
        updateSplashStatus('Could not terminate legacy RupeeCRM process. Please close it manually.', true);
        return false;
      }
    } else {
      const cmp = compareAppVersions(packagedVer, runningVer);

      if (cmp === 0) {
        // Case B: Matching version & verified RupeeCRM process
        logMessage(`Legitimate RupeeCRM backend (${formatDisplayVersionStr(runningVer)}, PID ${procInfo.pid}) is active and matches packaged version. Reusing.`);
        backendHealthy = true;
        activeBackendIdentity = identity;
        return true;
      } else if (cmp > 0) {
        // Case C: Older version (e.g. running 1.0.340 while packaged is 1.0.347)
        logMessage(`Active RupeeCRM backend (${formatDisplayVersionStr(runningVer)}) is older than packaged version (${formatDisplayVersionStr(packagedVer)}). Terminating older backend...`);
        updateSplashStatus(`Updating RupeeCRM runtime from ${formatDisplayVersionStr(runningVer)} to ${formatDisplayVersionStr(packagedVer)}...`);
        const terminated = await terminateRupeeCRMProcess(procInfo);
        if (!terminated) {
          logMessage('Failed to release port from older RupeeCRM process.');
          updateSplashStatus('Could not terminate older RupeeCRM process. Please close it manually.', true);
          return false;
        }
      } else {
        // Case E: Running backend is newer than packaged Electron
        logMessage(`Active RupeeCRM backend reports newer version (${formatDisplayVersionStr(runningVer)} > packaged ${formatDisplayVersionStr(packagedVer)}). Retaining newer active backend under compatibility policy.`);
        backendHealthy = true;
        activeBackendIdentity = identity;
        return true;
      }
    }
  }

  // Case A (or post-termination of Case C/D): Spawn packaged supervisor
  const javaBin = resolveJavaRuntime();
  const launcherJar = resolveLauncherJar();

  if (!launcherJar) {
    logMessage('Warning: launcher.jar not located. Assuming backend started externally.');
    return false;
  }

  logMessage(`Spawning packaged Java Supervisor via: ${javaBin} -jar ${launcherJar}`);

  const args = [
    '-Xms128m',
    '-Xmx512m',
    '-Dfile.encoding=UTF-8',
    '-Djava.awt.headless=true',
    `-DRUPEECRM_DATA_DIR=${dirs.dataDir}`,
    '-jar',
    launcherJar,
    '--background'
  ];

  try {
    const logOutPath = path.join(dirs.logsDir, 'supervisor-stdout.log');
    const logErrPath = path.join(dirs.logsDir, 'supervisor-stderr.log');
    const outStream = fs.openSync(logOutPath, 'a');
    const errStream = fs.openSync(logErrPath, 'a');

    supervisorProcess = child_process.spawn(javaBin, args, {
      detached: false,
      stdio: ['ignore', outStream, errStream],
      windowsHide: true,
      cwd: path.dirname(launcherJar),
      env: {
        ...process.env,
        RUPEECRM_INTERNAL_BRIDGE_SECRET: INTERNAL_BRIDGE_SECRET
      }
    });

    logMessage(`Java supervisor spawned (PID: ${supervisorProcess.pid})`);

    supervisorProcess.on('error', (err) => {
      logMessage(`Supervisor process error: ${err.message}`);
    });

    function consumeUpdateHandoff() {
      try {
        const stagingDir = dirs && dirs.stagingDir;
        if (!stagingDir) return;
        const handoffPath = path.join(stagingDir, 'update.handoff');
        if (!fs.existsSync(handoffPath)) return;

        const stagedWar = fs.existsSync(path.join(stagingDir, 'rupeecrm-update.war'))
          ? path.join(stagingDir, 'rupeecrm-update.war')
          : path.join(stagingDir, 'rupeecrm.war');
        const activeWar = path.join(dirs.appDir || path.dirname(stagingDir), 'rupeecrm.war');
        const backupWar = `${activeWar}.bak`;

        if (fs.existsSync(stagedWar) && fs.statSync(stagedWar).size > 0 && fs.existsSync(path.dirname(activeWar))) {
          if (fs.existsSync(activeWar)) {
            fs.copyFileSync(activeWar, backupWar);
          }
          try {
            fs.copyFileSync(stagedWar, activeWar);
            fs.unlinkSync(stagedWar);
            logMessage(`Update handoff consumed: activated staged WAR at ${activeWar}`);
          } catch (swapErr) {
            logMessage(`Update handoff swap failed (${swapErr.message}); restoring backup WAR`);
            if (fs.existsSync(backupWar)) {
              fs.copyFileSync(backupWar, activeWar);
            }
          }
        } else {
          logMessage('Update handoff file present but staged WAR missing or empty; clearing stale handoff');
        }

        try { fs.unlinkSync(handoffPath); } catch (_) {}
      } catch (err) {
        logMessage(`Error consuming update handoff: ${err.message}`);
      }
    }

    supervisorProcess.on('exit', (code, signal) => {
      logMessage(`Supervisor process exited with code ${code}, signal ${signal}`);
      if (code === 10) {
        logMessage('Supervisor process exited with code 10 (Update Restart requested). Consuming handoff and restarting supervisor...');
        consumeUpdateHandoff();
        supervisorProcess = null;
        backendHealthy = false;
        setTimeout(() => startSupervisor(), 1000);
        return;
      }
      supervisorProcess = null;
      backendHealthy = false;
      updateTrayMenu();
    });

    return true;
  } catch (err) {
    logMessage(`Failed to spawn supervisor: ${err.message}`);
    return false;
  }
}

async function stopSupervisor() {
  logMessage('Stopping Java supervisor and RupeeCRM backend processes...');
  // 1. Signal graceful HTTP shutdown to Spring Boot / JVM
  await triggerGracefulBackendShutdown();

  // 2. If Electron spawned a supervisor child process, signal and wait for termination
  if (supervisorProcess && !supervisorProcess.killed) {
    const spid = supervisorProcess.pid;
    logMessage(`Signaling Java supervisor process (PID: ${spid}) to terminate...`);
    try {
      supervisorProcess.kill('SIGTERM');
      const waitPromise = new Promise((resolve) => {
        if (!supervisorProcess) return resolve(true);
        supervisorProcess.once('exit', () => resolve(true));
        setTimeout(() => resolve(false), 3000);
      });

      const exited = await waitPromise;
      if (!exited && supervisorProcess) {
        logMessage(`Supervisor (PID ${spid}) did not exit within timeout; terminating forcefully.`);
        supervisorProcess.kill('SIGKILL');
      }
    } catch (ignored) { }
    supervisorProcess = null;
  }

  // 3. Ensure port 28080 is verified released and no orphan RupeeCRM process is left behind
  const startWait = Date.now();
  let portReleased = false;
  while (Date.now() - startWait < 3000) {
    const listening = await isPortListening(PORT, 200);
    if (!listening) {
      portReleased = true;
      break;
    }
    await new Promise((r) => setTimeout(r, 200));
  }

  if (!portReleased) {
    logMessage(`Port ${PORT} is still listening after supervisor termination. Inspecting process...`);
    const proc = await inspectListeningProcess(PORT);
    if (proc && proc.isRupeeCRM) {
      logMessage(`Terminating orphan RupeeCRM process (PID ${proc.pid}) on port ${PORT}...`);
      await terminateRupeeCRMProcess(proc, 3000, PORT);
    }
  }

  backendHealthy = false;
  activeBackendIdentity = null;
  updateTrayMenu();
}

// =========================================================================
// 4. Window Creation & Splash Management
// =========================================================================
function createSplashWindow() {
  splashWindow = new BrowserWindow({
    width: 440,
    height: 380,
    resizable: false,
    frame: false,
    transparent: true,
    alwaysOnTop: true,
    show: false,
    icon: resolveAssetPath(process.platform === 'win32' ? 'icon.ico' : 'icon.png'),
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      preload: path.join(__dirname, 'preload.js')
    }
  });

  splashWindow.loadFile(path.join(__dirname, 'splash', 'splash.html'));

  splashWindow.once('ready-to-show', () => {
    if (!startHidden) {
      splashWindow.show();
    }
  });

  splashWindow.on('closed', () => {
    splashWindow = null;
  });
}

function updateSplashStatus(text, isError = false) {
  if (splashWindow && !splashWindow.isDestroyed()) {
    splashWindow.webContents.send('message', { type: 'status', text, isError });
  }
}

function createMainWindow() {
  mainWindow = new BrowserWindow({
    width: 1366,
    height: 850,
    minWidth: 1024,
    minHeight: 700,
    title: 'RupeeCRM',
    icon: resolveAssetPath(process.platform === 'win32' ? 'icon.ico' : 'icon.png'),
    show: false,
    backgroundColor: '#f8fafc',
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      preload: path.join(__dirname, 'preload.js')
    }
  });

  // Native Application Menu
  const menuTemplate = [
    {
      label: 'File',
      submenu: [
        {
          label: 'System Diagnostics',
          click: () => showDiagnosticsWindow()
        },
        {
          label: 'Open Data Folder',
          click: () => shell.openPath(dirs.dataDir)
        },
        {
          label: 'Open Logs Folder',
          click: () => shell.openPath(dirs.logsDir)
        },
        { type: 'separator' },
        {
          label: 'Hide to System Tray',
          accelerator: 'CmdOrCtrl+W',
          click: () => mainWindow.hide()
        },
        {
          label: 'Exit RupeeCRM',
          accelerator: 'CmdOrCtrl+Q',
          click: () => quitApplication()
        }
      ]
    },
    {
      label: 'Edit',
      submenu: [
        { role: 'undo' },
        { role: 'redo' },
        { type: 'separator' },
        { role: 'cut' },
        { role: 'copy' },
        { role: 'paste' },
        { role: 'selectAll' }
      ]
    },
    {
      label: 'View',
      submenu: [
        { role: 'reload' },
        { role: 'forceReload' },
        { type: 'separator' },
        { role: 'resetZoom' },
        { role: 'zoomIn' },
        { role: 'zoomOut' },
        { type: 'separator' },
        { role: 'togglefullscreen' }
      ]
    },
    {
      label: 'Help',
      submenu: [
        {
          label: 'RupeeCRM Diagnostics',
          click: () => showDiagnosticsWindow()
        },
        {
          label: 'About RupeeCRM',
          click: () => {
            dialog.showMessageBox(mainWindow, {
              type: 'info',
              title: 'About RupeeCRM',
              message: 'RupeeCRM Desktop Edition',
              detail: `Version: ${app.getVersion()}\nAuthoritative Data: ${dirs.dataDir}\nPlatform: Windows Desktop (Electron)\nBackend: Spring Boot on OpenJDK 21`,
              buttons: ['OK']
            });
          }
        }
      ]
    }
  ];

  const menu = Menu.buildFromTemplate(menuTemplate);
  Menu.setApplicationMenu(menu);

  // Load backend UI with cache-busting version parameter
  const appVer = app.getVersion();
  const targetUrl = `${APP_URL}?v=${encodeURIComponent(appVer)}`;

  const rendererWatchdog = createRendererWatchdog({
    timeoutMs: 12000,
    onFailure: (failure) => {
      logMessage(`Renderer failure detected (${failure.kind}): ${failure.summary}`);
      if (splashWindow && !splashWindow.isDestroyed()) {
        splashWindow.close();
        splashWindow = null;
      }
      if (mainWindow && !mainWindow.isDestroyed()) {
        if (!startHidden) {
          mainWindow.show();
          mainWindow.focus();
        }
        const html = buildRecoveryHtml({ appUrl: APP_URL, appVersion: appVer, failure });
        mainWindow.webContents.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
      }
    }
  });

  mainWindow.webContents.on('console-message', (event, level, message, line, sourceId) => {
    if (level >= 2) {
      rendererWatchdog.recordConsoleError(level, message, sourceId, line);
    }
  });

  mainWindow.webContents.on('did-finish-load', () => {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    const loadedUrl = mainWindow.webContents.getURL();
    rendererWatchdog.onDidFinishLoad(loadedUrl, () =>
      mainWindow.webContents.executeJavaScript(
        "Boolean(window.__rupeecrmMounted || (document.getElementById('root') && document.getElementById('root').children.length > 0))"
      )
    );
  });

  mainWindow.webContents.on('render-process-gone', (event, details) => {
    const store = getActivityStore();
    if (store) {
      store.record({
        source: 'ELECTRON',
        category: 'LIFECYCLE',
        component: 'ElectronRenderer',
        operation: 'RendererProcessGone',
        status: 'FAILURE',
        errorMessage: `Renderer exited: reason=${details && details.reason}, exitCode=${details && details.exitCode}`
      });
    }
    rendererWatchdog.onRenderProcessGone(details && details.reason, details && details.exitCode);
  });

  mainWindow.on('unresponsive', () => {
    const store = getActivityStore();
    if (store) {
      store.record({
        source: 'ELECTRON',
        category: 'LIFECYCLE',
        component: 'ElectronRenderer',
        operation: 'RendererUnresponsive',
        status: 'WARNING',
        errorMessage: 'Main window renderer became unresponsive.'
      });
    }
  });

  mainWindow.on('closed', () => {
    rendererWatchdog.reset();
  });

  mainWindow.loadURL(targetUrl);

  mainWindow.once('ready-to-show', () => {
    if (splashWindow && !splashWindow.isDestroyed()) {
      splashWindow.close();
      splashWindow = null;
    }
    if (!startHidden) {
      mainWindow.show();
      mainWindow.focus();
    }
  });

  // Handle OTA In-App Update Disconnects Gracefully
  mainWindow.webContents.on('did-fail-load', (event, errorCode, errorDescription, validatedURL) => {
    logMessage(`Navigation failed to ${validatedURL} (code: ${errorCode}, error: ${errorDescription})`);
    if (errorCode === -102 || errorCode === -105 || errorCode === -106) {
      rendererWatchdog.reset();
      // Backend temporarily offline during restart or update handoff
      mainWindow.webContents.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(`
        <!DOCTYPE html>
        <html>
        <head>
          <title>RupeeCRM - Reconnecting</title>
          <style>
            body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #064e3b; color: #f8fafc; display: flex; flex-direction: column; align-items: center; justify-content: center; height: 100vh; margin: 0; }
            .card { background: rgba(15, 23, 42, 0.75); border: 1px solid rgba(16, 185, 129, 0.25); border-radius: 16px; padding: 36px 40px; text-align: center; max-width: 480px; box-shadow: 0 20px 40px rgba(0,0,0,0.4); backdrop-filter: blur(12px); }
            h2 { margin: 16px 0 8px 0; font-size: 1.35rem; font-weight: 700; color: #34d399; }
            p { color: #94a3b8; font-size: 14px; margin: 0 0 16px 0; line-height: 1.5; }
            .timer { font-size: 12px; color: #6ee7b7; font-family: monospace; margin-bottom: 20px; }
            .spinner { width: 40px; height: 40px; border: 3px solid rgba(16, 185, 129, 0.2); border-top-color: #10b981; border-radius: 50%; animation: spin 0.9s infinite linear; margin: 0 auto; }
            @keyframes spin { 0% { transform: rotate(0deg); } 100% { transform: rotate(360deg); } }
            .actions { display: none; margin-top: 16px; gap: 10px; justify-content: center; }
            .btn { background: #059669; color: white; border: none; padding: 8px 16px; border-radius: 8px; font-weight: 600; font-size: 13px; cursor: pointer; transition: background 0.2s; }
            .btn:hover { background: #10b981; }
            .btn-outline { background: transparent; border: 1px solid rgba(255,255,255,0.2); color: #cbd5e1; }
            .btn-outline:hover { background: rgba(255,255,255,0.08); }
          </style>
          <script>
            let elapsed = 0;
            const startTime = Date.now();
            function updateTimer() {
              elapsed = Math.floor((Date.now() - startTime) / 1000);
              const tElem = document.getElementById('timer-text');
              if (tElem) tElem.innerText = 'Elapsed: ' + elapsed + 's (checking health...)';
              if (elapsed >= 45) {
                const act = document.getElementById('action-buttons');
                const sub = document.getElementById('sub-text');
                if (act) act.style.display = 'flex';
                if (sub) sub.innerText = 'Service is taking longer than expected to restart. The supervisor maintains automatic recovery and rollback.';
              }
            }
            setInterval(updateTimer, 1000);

            function pollHealth() {
              fetch('${HEALTH_URL}').then(r => {
                if (r.ok) location.href = '${APP_URL}?v=${encodeURIComponent(appVer)}&t=' + Date.now();
                else setTimeout(pollHealth, 1200);
              }).catch(() => setTimeout(pollHealth, 1200));
            }
            pollHealth();
          </script>
        </head>
        <body>
          <div class="card">
            <div class="spinner"></div>
            <h2>Updating RupeeCRM Backend...</h2>
            <p id="sub-text">Please wait while services restart and complete transaction verification.</p>
            <div class="timer" id="timer-text">Elapsed: 0s (checking health...)</div>
            <div class="actions" id="action-buttons">
              <button class="btn" onclick="pollHealth()">Reconnect Now</button>
              <button class="btn btn-outline" data-testid="developer-access-btn" onclick="window.rupeeDesktop && window.rupeeDesktop.developerAccess && window.rupeeDesktop.developerAccess.openWindow()">🛠️ Developer Access</button>
              <button class="btn btn-outline" onclick="location.reload()">Reload Window</button>
            </div>
          </div>
        </body>
        </html>
      `)}`);
    } else {
      rendererWatchdog.onNonNetworkLoadFail(errorCode, errorDescription, validatedURL);
    }
  });

  // External Navigation Restriction (Prevent arbitrary URL navigation)
  mainWindow.webContents.on('will-navigate', (event, targetUrl) => {
    try {
      const parsed = new URL(targetUrl);
      if (parsed.hostname !== 'localhost' && parsed.hostname !== '127.0.0.1') {
        event.preventDefault();
        shell.openExternal(targetUrl);
      }
    } catch (e) {
      event.preventDefault();
    }
  });

  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    shell.openExternal(url);
    return { action: 'deny' };
  });

  // Minimize to Tray on Window Close
  mainWindow.on('close', (event) => {
    if (!isQuitting) {
      event.preventDefault();
      mainWindow.hide();

      if (!hasShownTrayNotice && tray) {
        hasShownTrayNotice = true;
        if (process.platform === 'win32') {
          tray.displayBalloon({
            title: 'RupeeCRM',
            content: 'RupeeCRM is running in the background. Click the tray icon to restore.',
            iconType: 'info'
          });
        }
      }
    }
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

function showDiagnosticsWindow() {
  if (diagnosticsWindow && !diagnosticsWindow.isDestroyed()) {
    diagnosticsWindow.show();
    diagnosticsWindow.focus();
    return;
  }

  diagnosticsWindow = new BrowserWindow({
    width: 680,
    height: 580,
    title: 'RupeeCRM System Diagnostics',
    icon: resolveAssetPath(process.platform === 'win32' ? 'icon.ico' : 'icon.png'),
    resizable: true,
    minimizable: false,
    backgroundColor: '#0f172a',
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      preload: path.join(__dirname, 'preload.js')
    }
  });

  diagnosticsWindow.setMenu(null);
  diagnosticsWindow.loadFile(path.join(__dirname, 'diagnostics', 'diagnostics.html'));

  diagnosticsWindow.on('closed', () => {
    diagnosticsWindow = null;
  });
}

// =========================================================================
// 5. System Tray & Context Menu
// =========================================================================
function setupSystemTray() {
  try {
    const iconName = process.platform === 'win32' ? 'icon.ico' : 'icon.png';
    const iconPath = resolveAssetPath(iconName);
    tray = new Tray(iconPath);
    tray.setToolTip('RupeeCRM [Starting...]');

    updateTrayMenu();

    tray.on('click', () => {
      if (mainWindow) {
        if (mainWindow.isVisible()) {
          mainWindow.focus();
        } else {
          mainWindow.show();
        }
      }
    });
  } catch (err) {
    logMessage('Tray initialization warning: ' + err.message);
  }
}

function updateTrayMenu() {
  if (!tray) return;

  const autostart = app.getLoginItemSettings().openAtLogin;
  const statusLabel = backendHealthy
    ? `Backend: Online (Port ${PORT})`
    : 'Backend: Offline / Starting';

  tray.setToolTip(`RupeeCRM [${backendHealthy ? 'Online' : 'Starting'}]`);

  const contextMenu = Menu.buildFromTemplate([
    {
      label: 'Open RupeeCRM',
      click: () => {
        if (mainWindow) {
          mainWindow.show();
          mainWindow.focus();
        }
      }
    },
    {
      label: mainWindow && mainWindow.isVisible() ? 'Hide Window' : 'Show Window',
      click: () => {
        if (!mainWindow) return;
        if (mainWindow.isVisible()) {
          mainWindow.hide();
        } else {
          mainWindow.show();
          mainWindow.focus();
        }
      }
    },
    { type: 'separator' },
    {
      label: statusLabel,
      enabled: false
    },
    {
      label: 'System Diagnostics',
      click: () => showDiagnosticsWindow()
    },
    {
      label: 'Restart Application',
      click: async () => {
        logMessage('Manual application restart requested via tray.');
        backendHealthy = false;
        updateTrayMenu();
        await stopSupervisor();
        await startJavaSupervisor();
        await waitForBackend(45);
        if (mainWindow && !mainWindow.isDestroyed()) {
          mainWindow.loadURL(APP_URL);
        }
      }
    },
    {
      label: 'Start with Windows',
      type: 'checkbox',
      checked: autostart,
      click: (item) => {
        logMessage(`Toggling Start with Windows to: ${item.checked}`);
        app.setLoginItemSettings({
          openAtLogin: item.checked,
          args: ['--hidden']
        });
      }
    },
    { type: 'separator' },
    {
      label: 'Exit RupeeCRM',
      click: () => quitApplication()
    }
  ]);

  tray.setContextMenu(contextMenu);
}

// =========================================================================
// 6. IPC Handlers
// =========================================================================
function registerIpcHandlers() {
  ipcMain.handle('app:get-version', () => app.getVersion());

  ipcMain.handle('backend:get-status', () => ({
    healthy: backendHealthy,
    port: PORT,
    pid: supervisorProcess ? supervisorProcess.pid : null
  }));

  ipcMain.handle('diagnostics:get-info', async () => {
    let latencyMs = null;
    let identity = activeBackendIdentity;

    if (backendHealthy) {
      const start = Date.now();
      try {
        await checkBackendHealth(1000);
        latencyMs = Date.now() - start;
        const freshId = await getBackendRuntimeIdentity(1000);
        if (freshId) identity = freshId;
      } catch (ignored) { }
    }

    const dbPath = path.join(dirs.dataDir, 'rupeecrm.mv.db');
    const dbExists = fs.existsSync(dbPath);

    return {
      appVersion: app.getVersion(),
      javaRuntime: resolveJavaRuntime(),
      supervisorPid: supervisorProcess ? supervisorProcess.pid : (identity && identity.pid ? identity.pid : 'External / Managed'),
      supervisorMode: 'Background Service',
      backendPort: PORT,
      backendHealthy,
      latencyMs,
      backendVersion: identity ? (identity.version || 'v' + app.getVersion()) : 'Unknown',
      backendCommit: identity ? (identity.commit || 'HEAD') : 'HEAD',
      warPath: identity && identity.warPath ? identity.warPath : 'authoritative packaged WAR',
      legacyMigrationDetected,
      legacyMigrationDetails,
      unidentifiedProcessConflict,
      dataDir: dirs.dataDir,
      dbExists,
      logsDir: dirs.logsDir,
      recentLogs: recentLogs.slice(-20)
    };
  });

  ipcMain.handle('system:open-logs', () => shell.openPath(dirs.logsDir));
  ipcMain.handle('system:open-data', () => shell.openPath(dirs.dataDir));

  // Offline-capable Developer Access & Activity Diagnostics IPC
  ipcMain.handle('developer-access:status', () => ({ unlocked: offlineDeveloperUnlocked }));
  ipcMain.handle('developer-access:verify', (event, payload) => {
    const ok = verifyDeveloperPinOffline(payload && payload.pin);
    if (ok) offlineDeveloperUnlocked = true;
    return { unlocked: ok, error: ok ? null : 'Invalid Developer Access PIN.' };
  });
  ipcMain.handle('developer-access:lock', () => {
    offlineDeveloperUnlocked = false;
    return { unlocked: false };
  });
  ipcMain.handle('developer-access:open-window', () => {
    showDiagnosticsWindow();
    return { opened: true };
  });

  ipcMain.handle('activity:list', (event, params) => {
    if (!offlineDeveloperUnlocked) return { error: 'Developer Access is locked', events: [] };
    const store = getActivityStore();
    return store ? store.queryEvents(params || {}) : { events: [], totalCount: 0, errorCount: 0, avgDurationMs: 0 };
  });
  ipcMain.handle('activity:trace', (event, payload) => {
    if (!offlineDeveloperUnlocked) return { error: 'Developer Access is locked', events: [] };
    const store = getActivityStore();
    return store ? store.getTrace(payload && payload.traceId) : { events: [], logs: [] };
  });
  ipcMain.handle('activity:export', (event, params) => {
    if (!offlineDeveloperUnlocked) return { error: 'Developer Access is locked' };
    const store = getActivityStore();
    return store ? store.exportPackage(params || {}) : { events: [] };
  });
  ipcMain.handle('activity:clear', () => {
    if (!offlineDeveloperUnlocked) return { error: 'Developer Access is locked' };
    const store = getActivityStore();
    if (store) store.clearAll();
    return { cleared: true };
  });
  ipcMain.handle('activity:set-recording', (event, payload) => {
    if (!offlineDeveloperUnlocked) return { error: 'Developer Access is locked' };
    const store = getActivityStore();
    const enabled = store ? store.setRecordingEnabled(payload && payload.enabled) : false;
    return { recordingEnabled: enabled };
  });
  ipcMain.handle('activity:record', (event, events) => {
    const store = getActivityStore();
    if (!store) return { accepted: 0 };
    const list = Array.isArray(events) ? events : [events];
    let accepted = 0;
    for (const item of list.slice(0, 50)) {
      if (item && store.record(item)) accepted++;
    }
    return { accepted };
  });

  ipcMain.handle('backend:restart', async () => {
    logMessage('Backend restart invoked via IPC');
    await stopSupervisor();
    await startJavaSupervisor();
    await waitForBackend(45);
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.loadURL(APP_URL);
    }
    return { success: true };
  });

  // Session Token Synchronization
  ipcMain.on('session:set-token', (event, token) => {
    if (typeof token === 'string' && token.trim().length > 0) {
      currentSessionToken = token.trim();
    }
  });

  // OTA Updater IPC Handlers
  ipcMain.handle('updater:pause', async (event, payload = {}) => {
    try {
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const res = await sendBackendRequest('POST', '/api/system/pause-update', null, 4000, token);
      return res.body;
    } catch (e) {
      return { error: e.message };
    }
  });

  ipcMain.handle('updater:resume', async (event, payload = {}) => {
    try {
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const res = await sendBackendRequest('POST', '/api/system/resume-update', null, 4000, token);
      return res.body;
    } catch (e) {
      return { error: e.message };
    }
  });

  ipcMain.handle('updater:retry', async (event, payload = {}) => {
    try {
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const res = await sendBackendRequest('POST', '/api/system/retry-update', null, 4000, token);
      return res.body;
    } catch (e) {
      return { error: e.message };
    }
  });

  let activeUpdateSession = null;

  ipcMain.handle('updater:install', async (event, payload = {}) => {
    try {
      activeUpdateSession = {
        startTime: Date.now(),
        lastStatus: 'APPLYING_UPDATE'
      };
      logMessage('[Updater] Update activation requested by user.');
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const targetVersion = (payload && payload.targetVersion) ? payload.targetVersion : null;
      const endpoint = targetVersion ? `/api/system/install-update?targetVersion=${encodeURIComponent(targetVersion)}` : '/api/system/install-update';
      const res = await sendBackendRequest('POST', endpoint, null, 10000, token);
      return res.body;
    } catch (e) {
      activeUpdateSession = null;
      return { error: e.message };
    }
  });

  ipcMain.handle('updater:cancel', async (event, payload = {}) => {
    try {
      activeUpdateSession = null;
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const res = await sendBackendRequest('POST', '/api/system/cancel-update', null, 4000, token);
      return res.body;
    } catch (e) {
      return { error: e.message };
    }
  });

  ipcMain.handle('updater:diagnostics', async (event, payload = {}) => {
    try {
      const token = payload && (payload.token || payload.authToken);
      if (token) currentSessionToken = token;
      const res = await sendBackendRequest('GET', '/api/system/update-diagnostics', null, 2500, token);
      return res.body;
    } catch (e) {
      // Backend offline or restarting: read durable transaction state directly from staging directory on disk
      try {
        const stateFile = path.join(dirs.stagingDir, 'update-state.json');
        if (fs.existsSync(stateFile)) {
          const raw = fs.readFileSync(stateFile, 'utf8');
          const state = JSON.parse(raw);
          return {
            status: state.status,
            targetVersion: state.targetVersion,
            currentVersion: state.currentVersion,
            errorMessage: state.errorMessage,
            errorCategory: state.errorCategory,
            transactionId: state.transactionId,
            fromDiskFallback: true,
            backendHealthy: false
          };
        }
      } catch (diskErr) {
        logMessage(`[Updater] Notice: could not read update-state.json from disk: ${diskErr.message}`);
      }
      return { error: e.message, status: 'BACKEND_OFFLINE', backendHealthy: false };
    }
  });

  ipcMain.handle('updater:select-manual-package', async (event, options = {}) => {
    try {
      const confirmReplace = Boolean(options && options.confirmReplace);
      const token = options && (options.token || options.authToken);
      if (token) {
        currentSessionToken = token;
      }
      const res = await dialog.showOpenDialog(mainWindow, {
        title: 'Select RupeeCRM Update Package',
        filters: [
          { name: 'RupeeCRM Update Package (*.zip)', extensions: ['zip'] }
        ],
        properties: ['openFile']
      });

      if (res.canceled || !res.filePaths || res.filePaths.length === 0) {
        return { cancelled: true };
      }

      const filePath = res.filePaths[0];
      if (!filePath.toLowerCase().endsWith('.zip')) {
        return { error: 'Selected file must be a .zip update package' };
      }

      if (!fs.existsSync(filePath)) {
        return { error: 'Selected file does not exist on disk' };
      }

      const stat = fs.statSync(filePath);
      if (stat.size < 10000 || stat.size > 350000000) {
        return { error: 'Invalid update package size: expected between 10KB and 350MB' };
      }

      logMessage(`[Updater] User selected manual package: ${filePath} (${stat.size} bytes). Requesting backend staging...`);
      const backendRes = await sendBackendRequest(
        'POST',
        `/api/system/manual-update/stage-local?packagePath=${encodeURIComponent(filePath)}${confirmReplace ? '&confirmReplace=true' : ''}`,
        null,
        60000, // 60s timeout for large file verification
        token
      );

      return backendRes.body;
    } catch (e) {
      logMessage(`[Updater] Manual package selection error: ${e.message}`);
      return { error: e.message };
    }
  });

  ipcMain.on('system:open-external', (event, urlStr) => {
    if (typeof urlStr === 'string' && (urlStr.startsWith('http:') || urlStr.startsWith('https:') || urlStr.startsWith('mailto:'))) {
      shell.openExternal(urlStr);
    }
  });

  ipcMain.on('window:minimize', () => {
    if (mainWindow) mainWindow.minimize();
  });

  ipcMain.on('window:maximize', () => {
    if (mainWindow) {
      if (mainWindow.isMaximized()) mainWindow.unmaximize();
      else mainWindow.maximize();
    }
  });

  ipcMain.on('window:close', () => {
    if (mainWindow) mainWindow.hide();
  });

  // Native PDF Document Actions (Print & Save)
  ipcMain.handle('pdf:save', async (event, { base64Data, defaultFilename }) => {
    try {
      if (!base64Data) throw new Error('No PDF content provided for saving');
      const win = BrowserWindow.fromWebContents(event.sender) || mainWindow;
      const { canceled, filePath } = await dialog.showSaveDialog(win, {
        title: 'Save PDF Document',
        defaultPath: defaultFilename || 'document.pdf',
        filters: [
          { name: 'PDF Documents', extensions: ['pdf'] },
          { name: 'All Files', extensions: ['*'] }
        ]
      });
      if (canceled || !filePath) {
        return { canceled: true };
      }
      const buffer = Buffer.from(base64Data, 'base64');
      await fs.promises.writeFile(filePath, buffer);
      logMessage(`PDF saved successfully to: ${filePath}`);
      return { success: true, filePath };
    } catch (err) {
      logMessage(`PDF save failed: ${err.message}`);
      return { success: false, error: err.message };
    }
  });

  // Native Backup File Actions (Save to Selected Directory with Validation)
  ipcMain.handle('backup:save', async (event, { data, defaultFilename }) => {
    try {
      if (!data) throw new Error('No backup data provided for saving');
      const win = BrowserWindow.fromWebContents(event.sender) || mainWindow;
      const { canceled, filePath } = await dialog.showSaveDialog(win, {
        title: 'Save RupeeCRM Backup File',
        defaultPath: defaultFilename || `rupeecrm-backup-${new Date().toISOString().slice(0, 10)}.json`,
        filters: [
          { name: 'RupeeCRM Backups (*.json, *.zip)', extensions: ['json', 'zip'] },
          { name: 'JSON Files (*.json)', extensions: ['json'] },
          { name: 'ZIP Archives (*.zip)', extensions: ['zip'] },
          { name: 'All Files (*.*)', extensions: ['*'] }
        ]
      });
      if (canceled || !filePath) {
        return { canceled: true };
      }

      // Ensure target directory exists (supporting non-ASCII, spaces)
      const targetDir = path.dirname(filePath);
      await fs.promises.mkdir(targetDir, { recursive: true });

      // Convert payload into buffer
      let buffer;
      if (Buffer.isBuffer(data)) {
        buffer = data;
      } else if (typeof data === 'string') {
        buffer = Buffer.from(data, 'utf8');
      } else if (data instanceof ArrayBuffer) {
        buffer = Buffer.from(data);
      } else {
        buffer = Buffer.from(JSON.stringify(data, null, 2), 'utf8');
      }

      // Staging write to .tmp file first for atomic finalization
      const tempPath = path.join(targetDir, `.tmp_backup_${Date.now()}_${Math.random().toString(36).substring(2, 8)}`);
      await fs.promises.writeFile(tempPath, buffer);

      const stats = await fs.promises.stat(tempPath);
      if (stats.size === 0) {
        try { await fs.promises.unlink(tempPath); } catch (_) { }
        throw new Error('Exported backup file was empty after writing to disk.');
      }

      // Verify JSON integrity if file extension is .json
      if (filePath.toLowerCase().endsWith('.json')) {
        const fileContent = await fs.promises.readFile(tempPath, 'utf8');
        try {
          const parsed = JSON.parse(fileContent);
          if (!parsed || (!parsed.metadata && !parsed.firmDetails && !parsed.allFirms)) {
            logMessage('Warning: exported backup file lacks standard RupeeCRM metadata/firm keys.');
          }
        } catch (jsonErr) {
          try { await fs.promises.unlink(tempPath); } catch (_) { }
          throw new Error('Exported file failed JSON integrity validation: ' + jsonErr.message);
        }
      }

      // Atomic rename/promotion to target destination path
      try {
        await fs.promises.rename(tempPath, filePath);
      } catch (renameErr) {
        // Fallback for cross-device filesystem links
        await fs.promises.copyFile(tempPath, filePath);
        await fs.promises.unlink(tempPath);
      }

      logMessage(`RupeeCRM backup successfully saved and verified at: ${filePath} (${stats.size} bytes)`);
      return {
        success: true,
        filePath,
        filename: path.basename(filePath),
        sizeBytes: stats.size
      };
    } catch (err) {
      logMessage(`RupeeCRM backup save failed: ${err.message}`);
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('pdf:print', async (event, payload = {}) => {
    let printWin = null;
    try {
      const base64Data = payload.base64Data || (typeof payload === 'string' ? payload : null);
      const pages = payload.pages || null;
      const format = payload.format || 'A4';
      const options = payload.options || {};

      if (!base64Data && (!pages || pages.length === 0)) {
        throw new Error('No PDF content or rendered pages provided for printing');
      }

      logMessage(`[Print] Native print requested: format=${format}, hasPreRenderedPages=${Boolean(pages && pages.length)}, pageCount=${pages ? pages.length : 'dynamic'}, silent=${Boolean(options.silent)}`);

      const runnerPath = path.join(__dirname, 'print/print-runner.html');
      if (!fs.existsSync(runnerPath)) {
        throw new Error(`Print runner template not found at ${runnerPath}`);
      }

      printWin = new BrowserWindow({
        show: false,
        webPreferences: {
          nodeIntegration: false,
          contextIsolation: true,
          sandbox: true
        }
      });

      await printWin.loadURL(pathToFileURL(runnerPath).href);
      logMessage('[Print] Print runner loaded; rendering document pages into DOM...');

      if (Array.isArray(pages) && pages.length > 0) {
        await printWin.webContents.executeJavaScript(
          `window.renderPagesFromImages(${JSON.stringify(pages)}, ${JSON.stringify(format)})`
        );
      } else {
        await printWin.webContents.executeJavaScript(
          `window.renderPagesFromPdfBase64(${JSON.stringify(base64Data)}, ${JSON.stringify(format)}, 2.5)`
        );
      }

      const renderedCount = await printWin.webContents.executeJavaScript(
        `document.querySelectorAll('.print-page img').length`
      );
      logMessage(`[Print] Document rendering verified: ${renderedCount} page(s) ready in print pipeline`);

      if (renderedCount === 0) {
        throw new Error('Document rendering failed: 0 pages rendered');
      }

      // Ensure layout and paint pass before invoking native print dialog
      await printWin.webContents.executeJavaScript(
        `new Promise(resolve => requestAnimationFrame(() => setTimeout(resolve, 80)))`
      );

      const printOpts = {
        silent: Boolean(options.silent),
        printBackground: true,
        color: true,
        margins: { marginType: 'none' },
        ...(options || {})
      };

      logMessage('[Print] Invoking native webContents.print...');
      return new Promise((resolve) => {
        printWin.webContents.print(printOpts, (success, failureReason) => {
          if (!success) {
            logMessage(`[Print] Native print dismissed/cancelled: ${failureReason || 'User cancelled'}`);
          } else {
            logMessage('[Print] Native print job successfully sent to printer spooler');
          }
          if (printWin && !printWin.isDestroyed()) {
            printWin.close();
            printWin = null;
          }
          resolve({ success, failureReason: success ? null : (failureReason || 'User cancelled') });
        });
      });
    } catch (err) {
      if (printWin && !printWin.isDestroyed()) {
        printWin.close();
        printWin = null;
      }
      logMessage(`[Print] Native print error: ${err.message}`);
      return { success: false, error: err.message };
    }
  });

  // Telegram Assistant Internal Loopback Bridge & IPC Handlers
  ipcMain.handle('telegram:configure', async (event, payload = {}) => {
    try {
      const token = payload && payload.token ? payload.token.trim() : '';
      if (!token || !token.match(/^[0-9]+:[a-zA-Z0-9_-]+$/)) {
        throw new Error('Invalid Telegram Bot Token format. Expected format: 123456789:ABCdef...');
      }

      // Configure bot in Spring Boot backend (persisted directly to local H2 database)
      const result = await callInternalTelegramBridge('configure', 'POST', { botToken: token });
      logMessage(`[Telegram] Bot configured and persisted to local database: @${result.botUsername}`);
      return { success: true, botUsername: result.botUsername, isEnabled: result.isEnabled, maskedToken: result.maskedToken };
    } catch (err) {
      logMessage(`[Telegram] Configuration failed: ${err.message}`);
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:get-status', async () => {
    try {
      const status = await callInternalTelegramBridge('status', 'GET');
      return { success: true, ...status };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:toggle', async (event, payload = {}) => {
    try {
      const res = await callInternalTelegramBridge('toggle', 'POST', { enabled: Boolean(payload.enabled) });
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:generate-challenge', async (event, payload = {}) => {
    try {
      const res = await callInternalTelegramBridge('generate-challenge', 'POST', payload);
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:get-users', async () => {
    try {
      const users = await callInternalTelegramBridge('users', 'GET');
      return { success: true, users: Array.isArray(users) ? users : [] };
    } catch (err) {
      return { success: false, error: err.message, users: [] };
    }
  });

  ipcMain.handle('telegram:approve-user', async (event, payload = {}) => {
    try {
      const res = await callInternalTelegramBridge('approve-user', 'POST', { userId: payload.userId });
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:send-test-message', async (event, payload = {}) => {
    try {
      const res = await callInternalTelegramBridge('send-test-message', 'POST', payload);
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:revoke-user', async (event, payload = {}) => {
    try {
      const res = await callInternalTelegramBridge('revoke-user', 'POST', { userId: payload.userId });
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:resume-poller', async () => {
    try {
      const res = await callInternalTelegramBridge('resume-poller', 'POST');
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });

  ipcMain.handle('telegram:disconnect', async () => {
    try {
      // Retire any legacy credential file if present
      const credFile = path.join(dirs.dataDir, 'telegram-credential.enc');
      if (fs.existsSync(credFile)) {
        try {
          await fs.promises.unlink(credFile);
        } catch (e) {
          logMessage(`[Telegram] Notice unlinking legacy file: ${e.message}`);
        }
      }
      const res = await callInternalTelegramBridge('disconnect', 'POST');
      logMessage('[Telegram] Bot disconnected and token removed from database.');
      return { success: true, ...res };
    } catch (err) {
      return { success: false, error: err.message };
    }
  });
}

// Helper to query Spring Boot loopback bridge with per-launch secret
function callInternalTelegramBridge(endpoint, method = 'GET', body = null) {
  return new Promise((resolve, reject) => {
    const dataStr = body ? JSON.stringify(body) : null;
    const req = http.request({
      hostname: '127.0.0.1',
      port: PORT,
      path: `/api/internal/telegram/${endpoint}`,
      method: method,
      headers: {
        'Content-Type': 'application/json',
        'X-Internal-Bridge-Secret': INTERNAL_BRIDGE_SECRET,
        ...(dataStr ? { 'Content-Length': Buffer.byteLength(dataStr) } : {})
      },
      timeout: 10000
    }, (res) => {
      let resBody = '';
      res.on('data', chunk => { resBody += chunk; });
      res.on('end', () => {
        try {
          const parsed = resBody ? JSON.parse(resBody) : {};
          if (res.statusCode >= 200 && res.statusCode < 300) {
            resolve(parsed);
          } else {
            reject(new Error(parsed.error || `HTTP ${res.statusCode}: ${resBody}`));
          }
        } catch (e) {
          reject(new Error(`Invalid JSON from bridge: ${resBody}`));
        }
      });
    });
    req.on('error', err => reject(err));
    req.on('timeout', () => {
      req.destroy();
      reject(new Error('Internal bridge request timeout'));
    });
    if (dataStr) {
      req.write(dataStr);
    }
    req.end();
  });
}

async function migrateOldTelegramCredentialIfNeeded() {
  try {
    const credFile = path.join(dirs.dataDir, 'telegram-credential.enc');
    if (!fs.existsSync(credFile)) return;

    // 1. Check whether database already contains a valid token
    let status = null;
    try {
      status = await callInternalTelegramBridge('status', 'GET');
    } catch (statusErr) {
      logMessage(`[Telegram] Warning querying status during credential migration: ${statusErr.message}`);
    }

    if (status && status.hasStoredToken) {
      logMessage('[Telegram] Database already contains bot token. Retiring legacy encrypted credential file.');
      try {
        await fs.promises.unlink(credFile);
        logMessage('[Telegram] Legacy credential file retired successfully.');
      } catch (unlinkErr) {
        logMessage(`[Telegram] Warning removing legacy credential file: ${unlinkErr.message}`);
      }
      return;
    }

    // 2. If not, retrieve existing token via safeStorage
    const base64Str = await fs.promises.readFile(credFile, 'utf8');
    if (!base64Str || !base64Str.trim()) {
      try { await fs.promises.unlink(credFile); } catch (e) {}
      return;
    }

    const buf = Buffer.from(base64Str.trim(), 'base64');
    let token = null;
    try {
      if (safeStorage && typeof safeStorage.isEncryptionAvailable === 'function' && safeStorage.isEncryptionAvailable()) {
        token = safeStorage.decryptString(buf);
      } else if (safeStorage && typeof safeStorage.decryptString === 'function') {
        token = safeStorage.decryptString(buf);
      } else {
        token = buf.toString('utf8');
      }
    } catch (decryptErr) {
      logMessage(`[Telegram] Could not decrypt legacy credential with OS safeStorage: ${decryptErr.message}. Preserving file.`);
      return;
    }

    if (!token || !token.trim().match(/^[0-9]+:[a-zA-Z0-9_-]+$/)) {
      logMessage('[Telegram] Legacy credential is not a valid token format. Preserving file.');
      return;
    }

    // 3. Save it to the database
    logMessage('[Telegram] Migrating legacy safeStorage credential to local H2 database...');
    const configureRes = await callInternalTelegramBridge('configure', 'POST', { botToken: token.trim() });

    // 4. Verify that saved token can be retrieved and used
    const verifyStatus = await callInternalTelegramBridge('status', 'GET');
    if (verifyStatus && verifyStatus.hasStoredToken && configureRes && configureRes.success) {
      logMessage(`[Telegram] Migration verified! Bot @${configureRes.botUsername} active in database.`);
      // 5. Only after successful verification, retire old credential
      try {
        await fs.promises.unlink(credFile);
        logMessage('[Telegram] Legacy encrypted credential file successfully retired.');
      } catch (unlinkErr) {
        logMessage(`[Telegram] Warning removing legacy credential file: ${unlinkErr.message}`);
      }
    } else {
      logMessage('[Telegram] Migration verification failed. Preserving legacy credential file.');
    }
  } catch (err) {
    // 6. If migration fails, preserve old credential
    logMessage(`[Telegram] Legacy credential migration failed: ${err.message}. Preserving old credential.`);
  }
}

// =========================================================================
// 7. Application Lifecycle & Secondary Launch
// =========================================================================
app.on('second-instance', (event, commandLine) => {
  logMessage('Secondary instance launched; focusing active window.');
  if (mainWindow) {
    if (mainWindow.isMinimized()) mainWindow.restore();
    if (!mainWindow.isVisible()) mainWindow.show();
    mainWindow.focus();
  }
});

async function quitApplication() {
  if (isQuitting) return;
  isQuitting = true;
  logMessage('Exiting RupeeCRM desktop application...');

  if (tray) {
    tray.destroy();
    tray = null;
  }

  await stopSupervisor();
  app.quit();
}

app.on('before-quit', (event) => {
  const store = getActivityStore();
  if (store) {
    store.record({ source: 'ELECTRON', category: 'LIFECYCLE', component: 'ElectronMain', operation: 'AppShutdown', status: 'SUCCESS' });
  }
  if (!isQuitting) {
    event.preventDefault();
    quitApplication();
  }
});

app.on('window-all-closed', () => {
  // On Windows, keep running in the tray unless explicit exit requested
  if (isQuitting) {
    app.quit();
  }
});

app.whenReady().then(async () => {
  logMessage('RupeeCRM Desktop Shell starting up...');

  // Explicitly configure macOS Dock icon with branded asset
  if (process.platform === 'darwin' && app.dock) {
    try {
      const dockIconPath = resolveAssetPath('icon.png');
      if (fs.existsSync(dockIconPath)) {
        const image = nativeImage.createFromPath(dockIconPath);
        if (!image.isEmpty()) {
          app.dock.setIcon(image);
        }
      }
    } catch (err) {
      logMessage(`Notice: Could not set macOS Dock icon: ${err.message}`);
    }
  }

  registerIpcHandlers();
  const store = getActivityStore();
  if (store) {
    store.detectAbruptTerminationOnStartup();
    store.record({ source: 'ELECTRON', category: 'LIFECYCLE', component: 'ElectronMain', operation: 'AppStartup', status: 'SUCCESS' });
  }
  setupSystemTray();

  if (!startHidden) {
    createSplashWindow();
  }

  // Clear HTTP/storage cache asynchronously on startup to prevent blocking UI
  session.defaultSession.clearCache().catch((err) => {
    logMessage(`Notice: Error clearing session cache: ${err.message}`);
  });
  session.defaultSession.clearStorageData({
    storages: ['serviceworkers', 'cachestorage']
  }).catch(() => { });

  // Handle native file downloads cleanly
  session.defaultSession.on('will-download', (event, item, webContents) => {
    const defaultFilename = item.getFilename();
    const win = BrowserWindow.fromWebContents(webContents) || mainWindow;
    const ext = path.extname(defaultFilename).replace('.', '').toLowerCase();
    let filters = [];
    if (ext === 'pdf') {
      filters = [
        { name: 'PDF Documents', extensions: ['pdf'] },
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else if (ext === 'csv') {
      filters = [
        { name: 'CSV Spreadsheets', extensions: ['csv'] },
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else if (ext === 'xlsx' || ext === 'xls') {
      filters = [
        { name: 'Excel Spreadsheets', extensions: ['xlsx', 'xls'] },
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else if (ext === 'json') {
      filters = [
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else if (ext === 'zip') {
      filters = [
        { name: 'ZIP Archives', extensions: ['zip'] },
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else if (ext === 'txt') {
      filters = [
        { name: 'Text Files', extensions: ['txt'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    } else {
      filters = [
        { name: 'Documents', extensions: ['pdf', 'zip', 'csv', 'xlsx', 'json'] },
        { name: 'RupeeCRM Backups', extensions: ['json', 'zip'] },
        { name: 'All Files', extensions: ['*'] }
      ];
    }

    const savePath = dialog.showSaveDialogSync(win, {
      title: 'Save File',
      defaultPath: defaultFilename,
      filters: filters
    });
    if (savePath) {
      item.setSavePath(savePath);
      item.once('done', (doneEvent, state) => {
        if (state === 'completed') {
          logMessage(`Native download saved successfully: ${savePath} (${item.getTotalBytes()} bytes)`);
        } else {
          logMessage(`Native download failed or was cancelled: state=${state}, target=${savePath}`);
        }
      });
    } else {
      event.preventDefault();
    }
  });

  // Start supervisor & wait for readiness
  const supervisorStarted = await startJavaSupervisor();
  if (!supervisorStarted && !backendHealthy) {
    logMessage('Backend supervisor startup halted.');
    return;
  }

  updateSplashStatus('Waiting for RupeeCRM application backend...');
  const ready = await waitForBackend(60, (statusText) => {
    updateSplashStatus(statusText);
  }, true);

  if (ready) {
    logMessage('RupeeCRM backend readiness and version integrity verified. Creating main window...');
    createMainWindow();
  } else {
    if (activeBackendIdentity && activeBackendIdentity.version && compareAppVersions(app.getVersion(), activeBackendIdentity.version) !== 0) {
      const msg = `Version integrity error: Installed backend (${formatDisplayVersionStr(activeBackendIdentity.version)}) does not match application (${formatDisplayVersionStr(app.getVersion())}). Please run Repair or reinstall.`;
      logMessage(`FATAL: ${msg}`);
      updateSplashStatus(msg, true);
    } else {
      logMessage('RupeeCRM backend failed to signal readiness within timeout.');
      updateSplashStatus('Backend startup timed out. Check system logs.', true);
    }
  }
});

// Export lifecycle helpers for automated regression verification
if (typeof module !== 'undefined' && module.exports) {
  module.exports = {
    compareAppVersions,
    isPortListening,
    inspectListeningProcess,
    cleanLegacyStartupEntries,
    getBackendRuntimeIdentity,
    terminateRupeeCRMProcess,
    triggerGracefulBackendShutdown,
    stopSupervisor,
    waitForBackend
  };
}
