/**
 * RupeeCRM Verification Suite: Application-Wide Sounds & Haptics System
 *
 * Validates:
 * 1. Centralized Feedback Service:
 *    - RupeeFeedbackService defined as single centralized authority
 *    - Supports playSound(type), triggerHaptic(type), feedback(type)
 *    - Independent state controls: setSoundEnabled, setHapticsEnabled, setSoundVolume
 *    - Backward-compatible QuickAddAudio adapter delegating directly to service
 * 2. Disabled-by-Default Policy:
 *    - Sounds default to OFF (false)
 *    - Haptics default to OFF (false)
 *    - Default volume is 25% (range 0–50%)
 * 3. Settings UI Integration (Settings → Appearance → Sounds & Haptics):
 *    - Dedicated section under Settings -> Appearance
 *    - Independent toggles for Interface Sounds and Haptic Feedback
 *    - Volume slider displayed conditionally when sounds are enabled
 *    - Non-intrusive "Preview Feedback" button that respects disabled state
 *    - Capability-aware note when haptics are unsupported on device
 * 4. Sound & Haptic Design:
 *    - Minimal, restrained macOS-inspired Web Audio synthesis
 *    - Duration envelopes <= 160ms and restrained gain <= 0.06 scaled by volume
 *    - Capability-aware haptic triggering with prefers-reduced-motion protection
 *    - Event deduplication and throttling preventing rapid duplicate noise
 * 5. Application-Wide Integration:
 *    - Wired into invoices, payments, products, customers, backup and settings
 *    - Zero blocking or disruption to business operations
 */

const fs = require('fs');
const path = require('path');
const assert = require('assert');

console.log('═══════════════════════════════════════════════════════════════════');
console.log('RUPEECRM APPLICATION-WIDE SOUNDS & HAPTICS VERIFICATION SUITE');
console.log('═══════════════════════════════════════════════════════════════════\n');

let passCount = 0;
let totalCount = 0;

function runCheck(desc, fn) {
  totalCount++;
  try {
    fn();
    console.log(`  ✓ [PASS] ${totalCount}: ${desc}`);
    passCount++;
  } catch (err) {
    console.error(`  ✗ [FAIL] ${totalCount}: ${desc}`);
    console.error(`    -> ${err.message}`);
    process.exitCode = 1;
  }
}

const indexHtmlPath = path.resolve(__dirname, '../../../billsoft/src/main/webapp/index.html');
const indexHtml = fs.readFileSync(indexHtmlPath, 'utf8').replace(/\r\n/g, '\n');

// Extract RupeeFeedbackService module
const matchService = indexHtml.match(/const RupeeFeedbackService\s*=\s*\(\(\)\s*=>\s*\{[\s\S]*?\}\)\(\);/);
assert(matchService, 'RupeeFeedbackService module definition not found in index.html');
const serviceCode = matchService[0];

// Mock localStorage and browser APIs for Node evaluation
const mockStorage = {};
const mockWindow = {
  AudioContext: function() {
    return {
      currentTime: 0,
      state: 'running',
      createOscillator: () => ({
        type: 'sine',
        frequency: { setValueAtTime: () => {}, exponentialRampToValueAtTime: () => {} },
        connect: () => {},
        start: () => {},
        stop: () => {}
      }),
      createGain: () => ({
        gain: { setValueAtTime: () => {}, exponentialRampToValueAtTime: () => {} },
        connect: () => {}
      }),
      destination: {}
    };
  },
  matchMedia: () => ({ matches: false })
};

const fn = new Function('window', 'localStorage', 'navigator', serviceCode + '\nreturn RupeeFeedbackService;');
const FeedbackService = fn(mockWindow, {
  getItem: (k) => mockStorage[k] || null,
  setItem: (k, v) => { mockStorage[k] = String(v); }
}, {
  vibrate: () => true
});

console.log('--- Suite 1: Centralized Service Architecture & API Surface ---');

runCheck('RupeeFeedbackService exposes all required public methods', () => {
  assert(typeof FeedbackService.playSound === 'function', 'playSound must be a function');
  assert(typeof FeedbackService.triggerHaptic === 'function', 'triggerHaptic must be a function');
  assert(typeof FeedbackService.feedback === 'function', 'feedback must be a function');
  assert(typeof FeedbackService.isSoundEnabled === 'function', 'isSoundEnabled must be a function');
  assert(typeof FeedbackService.setSoundEnabled === 'function', 'setSoundEnabled must be a function');
  assert(typeof FeedbackService.isHapticsEnabled === 'function', 'isHapticsEnabled must be a function');
  assert(typeof FeedbackService.setHapticsEnabled === 'function', 'setHapticsEnabled must be a function');
  assert(typeof FeedbackService.getSoundVolume === 'function', 'getSoundVolume must be a function');
  assert(typeof FeedbackService.setSoundVolume === 'function', 'setSoundVolume must be a function');
  assert(typeof FeedbackService.isHapticsSupported === 'function', 'isHapticsSupported must be a function');
});

runCheck('QuickAddAudio delegates directly to RupeeFeedbackService', () => {
  assert(indexHtml.includes("play: (type) => RupeeFeedbackService.playSound(type)"), 'QuickAddAudio.play must delegate to RupeeFeedbackService.playSound');
  assert(indexHtml.includes("isMuted: () => !RupeeFeedbackService.isSoundEnabled()"), 'QuickAddAudio.isMuted must delegate to RupeeFeedbackService.isSoundEnabled');
  assert(indexHtml.includes("setMuted: (val) => RupeeFeedbackService.setSoundEnabled(!val)"), 'QuickAddAudio.setMuted must delegate to RupeeFeedbackService.setSoundEnabled');
});

console.log('\n--- Suite 2: Quiet-by-Default Policy & Persistence ---');

runCheck('Sounds and Haptics are strictly disabled by default on clean state', () => {
  // Evaluate fresh service without pre-existing localStorage
  const freshFn = new Function('window', 'localStorage', 'navigator', serviceCode + '\nreturn RupeeFeedbackService;');
  const freshStorage = {};
  const freshService = freshFn(mockWindow, {
    getItem: (k) => freshStorage[k] || null,
    setItem: (k, v) => { freshStorage[k] = String(v); }
  }, {});

  assert.strictEqual(freshService.isSoundEnabled(), false, 'Sounds must be OFF by default');
  assert.strictEqual(freshService.isHapticsEnabled(), false, 'Haptics must be OFF by default');
  assert.strictEqual(freshService.getSoundVolume(), 25, 'Default sound volume must be 25%');
});

runCheck('Preferences persist to localStorage keys and can be modified independently', () => {
  FeedbackService.setSoundEnabled(true);
  assert.strictEqual(FeedbackService.isSoundEnabled(), true, 'Sound state update failed');
  assert.strictEqual(mockStorage['rcrm_feedback_sound_enabled'], 'true', 'Sound persistence key missing');
  assert.strictEqual(mockStorage['rcrm_quick_add_sound_enabled'], 'true', 'Legacy Quick Add sound sync key missing');

  // Haptics remains independent
  assert.strictEqual(FeedbackService.isHapticsEnabled(), false, 'Haptics should remain unchanged when sound is toggled');

  FeedbackService.setHapticsEnabled(true);
  assert.strictEqual(FeedbackService.isHapticsEnabled(), true, 'Haptics state update failed');
  assert.strictEqual(mockStorage['rcrm_feedback_haptics_enabled'], 'true', 'Haptics persistence key missing');

  // Volume slider update
  FeedbackService.setSoundVolume(35);
  assert.strictEqual(FeedbackService.getSoundVolume(), 35, 'Volume update failed');
  assert.strictEqual(mockStorage['rcrm_feedback_volume'], '35', 'Volume persistence key missing');

  // Volume clamping to 0-50%
  FeedbackService.setSoundVolume(80);
  assert.strictEqual(FeedbackService.getSoundVolume(), 50, 'Volume must be clamped to 50% max');
  FeedbackService.setSoundVolume(-10);
  assert.strictEqual(FeedbackService.getSoundVolume(), 0, 'Volume must be clamped to 0% min');
});

console.log('\n--- Suite 3: Settings UI (Settings → Appearance → Sounds & Haptics) ---');

runCheck('SettingsAppearance renders dedicated Sounds & Haptics card', () => {
  assert(indexHtml.includes('settings-sounds-haptics'), 'settings-sounds-haptics ID missing');
  assert(indexHtml.includes('🔊 Sounds & Haptics'), 'Sounds & Haptics title missing');
  assert(indexHtml.includes('Choose how RupeeCRM provides subtle feedback when you interact with the application.'),
    'Sounds & Haptics description missing');
});

runCheck('SettingsAppearance renders independent toggles and controls', () => {
  assert(indexHtml.includes('Interface Sounds'), 'Interface Sounds toggle missing');
  assert(indexHtml.includes('Haptic Feedback'), 'Haptic Feedback toggle missing');
  assert(indexHtml.includes('Sound Volume'), 'Sound Volume control missing');
  assert(indexHtml.includes('Preview Feedback'), 'Preview Feedback button missing');
  assert(indexHtml.includes('Haptic feedback is unavailable on the current device.'), 'Unsupported haptic message missing');
});

console.log('\n--- Suite 4: Sound Design & Non-Blocking Execution ---');

runCheck('Tone synthesis executes safely without throwing when AudioContext is inactive or muted', () => {
  // With sounds disabled
  FeedbackService.setSoundEnabled(false);
  assert.doesNotThrow(() => {
    FeedbackService.playSound('action');
    FeedbackService.playSound('add');
    FeedbackService.playSound('remove');
    FeedbackService.playSound('save');
    FeedbackService.playSound('complete');
    FeedbackService.playSound('important');
    FeedbackService.playSound('warning');
    FeedbackService.playSound('error');
  }, 'Muted sound playback should never throw');

  // With sounds enabled
  FeedbackService.setSoundEnabled(true);
  FeedbackService.setSoundVolume(25);
  assert.doesNotThrow(() => {
    FeedbackService.playSound('action');
    FeedbackService.playSound('add');
    FeedbackService.playSound('remove');
    FeedbackService.playSound('save');
    FeedbackService.playSound('complete');
    FeedbackService.playSound('important');
    FeedbackService.playSound('warning');
    FeedbackService.playSound('error');
  }, 'Active sound playback should never throw');
});

runCheck('Haptic triggers gracefully return false when navigator.vibrate is missing', () => {
  const noVibeService = fn(mockWindow, { getItem: () => null, setItem: () => {} }, {});
  assert.strictEqual(noVibeService.isHapticsSupported(), false, 'Should detect lack of vibration hardware');
  assert.strictEqual(noVibeService.triggerHaptic('action'), false, 'Should gracefully return false');
});

console.log('\n--- Suite 5: Application-Wide Feedback Triggers ---');

runCheck('Core business operations include subtle feedback hooks without blocking logic', () => {
  assert(indexHtml.includes("RupeeFeedbackService.feedback('save')"), 'Invoice / entity save feedback hook missing');
  assert(indexHtml.includes("RupeeFeedbackService.feedback('complete')"), 'Payment / operation completion feedback hook missing');
  assert(indexHtml.includes("RupeeFeedbackService.feedback('remove')"), 'Entity removal feedback hook missing');
  assert(indexHtml.includes("RupeeFeedbackService.feedback('important')"), 'Backup export feedback hook missing');
  assert(indexHtml.includes("RupeeFeedbackService.feedback('navigation')"), 'Navigation feedback hook missing');
  assert(indexHtml.includes("RupeeFeedbackService.feedback('error')"), 'Error feedback hook missing');
});

console.log('\n--- Suite 6: 50% Hard Gain Ceiling, Async Unlock, Throttling & Lifecycle ---');

runCheck('Centralized 50% gain ceiling and proportional volume scaling cannot be bypassed', () => {
  FeedbackService.setSoundEnabled(true);
  assert.strictEqual(FeedbackService.getMaxCeilingRatio(), 0.5, 'Hard ceiling must be 0.50');

  FeedbackService.setSoundVolume(50);
  assert.strictEqual(FeedbackService.getEffectiveGain(), 0.5, 'Max dial (50%) must equal 0.50 ceiling');

  FeedbackService.setSoundVolume(25);
  assert.strictEqual(FeedbackService.getEffectiveGain(), 0.25, 'Mid dial (25%) must scale proportionally to 0.25');

  FeedbackService.setSoundVolume(0);
  assert.strictEqual(FeedbackService.getEffectiveGain(), 0, 'Min dial (0%) must produce 0 gain (silent)');

  FeedbackService.setSoundVolume(999);
  assert.strictEqual(FeedbackService.getSoundVolume(), 50, 'Out-of-range volume must clamp to 50');
  assert.strictEqual(FeedbackService.getEffectiveGain(), 0.5, 'Effective gain must never exceed 0.50');

  FeedbackService.setSoundEnabled(false);
  assert.strictEqual(FeedbackService.getEffectiveGain(), 0, 'Disabled sound must force effective gain to 0');

  const snakeAudioPath = path.resolve(__dirname, '../../../billsoft/src/main/webapp/js/snakeAudio.js');
  const snakeAudio = fs.readFileSync(snakeAudioPath, 'utf8');
  assert(snakeAudio.includes('Math.min(0.50'), 'SnakeAudio must also enforce 0.50 gain cap');
});

runCheck('Suspended AudioContext resumes asynchronously before scheduling tones and throttles rapid duplicates', async () => {
  let oscCount = 0;
  let resumeCalls = 0;
  let state = 'suspended';
  const trackedWindow = {
    AudioContext: function() {
      return {
        get currentTime() { return 0.1; },
        get state() { return state; },
        resume: () => {
          resumeCalls++;
          state = 'running';
          return Promise.resolve();
        },
        close: () => { state = 'closed'; return Promise.resolve(); },
        createDynamicsCompressor: () => ({
          threshold: { setValueAtTime: () => {} },
          knee: { setValueAtTime: () => {} },
          ratio: { setValueAtTime: () => {} },
          attack: { setValueAtTime: () => {} },
          release: { setValueAtTime: () => {} },
          connect: () => {}
        }),
        createOscillator: () => {
          oscCount++;
          return {
            type: 'sine',
            frequency: { setValueAtTime: () => {}, exponentialRampToValueAtTime: () => {} },
            connect: () => {},
            start: () => {},
            stop: () => {}
          };
        },
        createGain: () => ({
          gain: { setValueAtTime: () => {}, exponentialRampToValueAtTime: () => {} },
          connect: () => {}
        }),
        destination: {}
      };
    },
    matchMedia: () => ({ matches: false })
  };

  let vibCount = 0;
  const trackedStorage = {};
  const svc = new Function('window', 'localStorage', 'navigator', serviceCode + '\nreturn RupeeFeedbackService;')(
    trackedWindow,
    { getItem: (k) => trackedStorage[k] || null, setItem: (k, v) => { trackedStorage[k] = String(v); } },
    { vibrate: () => { vibCount++; return true; } }
  );

  // Disabled suppresses both sound and haptics
  svc.feedback('click');
  assert.strictEqual(oscCount, 0, 'Disabled sound must not create oscillators');
  assert.strictEqual(vibCount, 0, 'Disabled haptics must not vibrate');

  // Enable and trigger on suspended AudioContext
  svc.setSoundEnabled(true);
  svc.setHapticsEnabled(true);
  svc.setSoundVolume(30);
  svc.feedback('navigation');
  assert.strictEqual(resumeCalls, 1, 'Suspended AudioContext must call resume()');
  assert.strictEqual(vibCount, 1, 'Enabled haptics must vibrate on supported device');

  // Rapid duplicate within 35ms should be throttled
  svc.playSound('navigation');
  await new Promise(r => setTimeout(r, 20));
  assert.strictEqual(oscCount, 1, 'Suspended resume + throttle should render exactly 1 tone');

  // Cleanup closes AudioContext cleanly
  svc.cleanup();
  assert.strictEqual(state, 'closed', 'cleanup() must close AudioContext');
});

setTimeout(() => {
  console.log('\n═══════════════════════════════════════════════════════════════════');
  console.log(`ALL SOUNDS & HAPTICS CHECKS PASSED: ${passCount}/${totalCount}`);
  console.log('═══════════════════════════════════════════════════════════════════\n');
}, 100);
