# Admin Switches Feasibility Report — RupeeCRM & SMT

**Date:** 2026-12-09  
**Scope:** Full-application audit of `RanjeetYelave/Simple-Billing` (`PROD`) and `RanjeetYelave/SoftwareManagementTool` (`main`) to identify candidate capabilities for future control via the **Admin Switches** remote configuration architecture (`license-registry/config/app-config.json`).

---

## 1. Executive Summary

The **Admin Switches** architecture (`config/app-config.json` in `license-registry`, published via SMT `AdminSwitchesService` and consumed by RupeeCRM `RemoteAppConfigManager` during `GitCheckSchedulerService` synchronization) currently exposes one production setting: `polling.intervalHours`.

Across both applications, **8 viable future candidates** were identified (3 High priority, 3 Medium priority, 2 Low priority), while **5 sensitive or customer-owned areas** were explicitly rejected because remote control would endanger business data integrity, security boundaries, or offline autonomy.

---

## 2. Scope and Methodology

1. **RupeeCRM (`Simple-Billing`):** Audited `service/`, `controllers/`, `licensing/`, `recovery/`, `support/`, `forecast/`, `activity/`, `security/`, and `desktop/electron/`.
2. **SMT (`SoftwareManagementTool`):** Audited `service/`, `controller/`, `git/`, `crypto/`, and `resources/static/`.
3. **Evaluation Criteria:** Operational/incident-response value, blast radius, runtime mutability without restart, backward compatibility, and non-interference with accounting, inventory, licensing, or credential security.

---

## 3. Application Modules Reviewed

- **RupeeCRM:** `GitCheckSchedulerService`, `RemoteAppConfigManager`, `UpdateService`, `ReleaseNotesService`, `LicenseCoordinator`, `LicenseAccessService`, `AnnouncementService`, `RemoteRecoverySyncService`, `SupportController` / `SupportPackageService`, `ForecastScheduler`, `PlannerNotificationScheduler`, `AutoBackupService`, `ActivityRecorderService`, `SystemMetricsService`, `InvoiceService`, `PurchaseOrderService`, `BackupService`.
- **SMT:** `AdminSwitchesService`, `PublicRegistryPublisher`, `AnnouncementService`, `CustomerMessageService`, `EmiReminderService`, `OverdueReconciliationService`, `SecurityControlsController`, `SupportPayloadController`, `UpdateService`, `DataResetService`.

---

## 4. Viable Candidate Switches (Grouped by Application & Priority)

### High Priority

#### 1. `updates.autoCheckEnabled` — Global Update Check & Prompt Gate
1. **Proposed switch name:** `updates.autoCheckEnabled`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.service.UpdateService` (`updateCheckEnabled` / `checkUpdate`), `GitCheckSchedulerService` (`CheckType.APP_UPDATES`)
4. **What it controls:** Enables or pauses automatic background update checks and update-available prompts across RupeeCRM installations.
5. **Why useful remotely:** Allows pausing rollout immediately if a newly published release exhibits a regression before customers auto-download it.
6. **Scope:** Global (matches incident-response need).
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** Manual "Check for Updates" can remain available or display a "temporarily paused" notice; staged downloads already verified are unaffected.
10. **Risks:** Low; leaving `true` by default preserves normal updates, and disabling during an incident prevents further spread without affecting business workflows.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **High priority**

#### 2. `announcements.enabled` — Global Announcements & Broadcast Delivery
1. **Proposed switch name:** `announcements.enabled`
2. **Application affected:** RupeeCRM (consumer) & SMT (publisher visibility)
3. **Code location:** `com.billing.simple.billsoft.service.AnnouncementService` (`refreshFromRemote`), `GitCheckSchedulerService` (`CheckType.ANNOUNCEMENTS`)
4. **What it controls:** Toggles fetching and displaying global broadcast announcements in RupeeCRM.
5. **Why useful remotely:** Provides an instant kill-switch if malformed or outdated announcement content needs to be suppressed globally without waiting for cache expiry.
6. **Scope:** Global.
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** When `false`, RupeeCRM skips `announcements/announcements.txt` fetch and hides active announcement banners.
10. **Risks:** Minimal; purely informational UI.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **High priority**

#### 3. `support.packageGenerationEnabled` — Support & Full Recovery Package Export
1. **Proposed switch name:** `support.packageGenerationEnabled`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.support.SupportController` (`/api/support/package`), `SupportPackageService`
4. **What it controls:** Controls whether the customer-facing encrypted Support Package export is enabled on normal and lock screens.
5. **Why useful remotely:** Allows disabling package export immediately if a support-key rotation or format transition is underway.
6. **Scope:** Global.
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** Lock-screen Support Centre UI should show a clear maintenance notice if disabled; does not affect local backups (`BackupService`).
10. **Risks:** Medium if left disabled long-term (blocks remote support diagnostics); safe as an emergency switch.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **High priority**

---

### Medium Priority

#### 4. `forecast.backgroundEnabled` — Background Demand Forecast Pipeline
1. **Proposed switch name:** `forecast.backgroundEnabled`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.forecast.scheduler.ForecastScheduler` (`@Scheduled` incremental/nightly jobs), `ForecastAsyncWorkerService`
4. **What it controls:** Enables or pauses periodic background demand-forecasting ingestion and model retraining.
5. **Why useful remotely:** Useful if a forecast regression causes high CPU/H2 lock contention on lower-spec customer machines.
6. **Scope:** Global.
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** On-demand manual forecast sync can still work; existing forecast tables remain readable.
10. **Risks:** Low; forecasting is advisory and does not mutate invoices or stock.
11. **Runtime safe:** Yes (checked at start of scheduled run).
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **Medium priority**

#### 5. `updates.releaseNotesEnabled` — Remote Release Notes Fetch
1. **Proposed switch name:** `updates.releaseNotesEnabled`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.service.ReleaseNotesService` (`refreshFromRemote`)
4. **What it controls:** Controls fetching remote release-notes markdown/JSON for the in-app What's New / Update modal.
5. **Why useful remotely:** Reduces non-essential GitHub raw fetches during GitHub rate-limit incidents.
6. **Scope:** Global.
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** Falls back to bundled/cached release notes when disabled.
10. **Risks:** Negligible.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **Medium priority**

#### 6. `diagnostics.activityCaptureMaxMb` — Activity Recorder Retention Cap
1. **Proposed switch name:** `diagnostics.activityCaptureMaxMb`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.activity.ActivityRecorderService` (`maxTotalBytes`, default `104857600` = 100 MB)
4. **What it controls:** Sets the maximum disk footprint for local diagnostic activity logs.
5. **Why useful remotely:** Helps cap disk usage across installations if verbose diagnostics fill small customer SSDs.
6. **Scope:** Global.
7. **Data type & values:** `INTEGER` (`10`–`500` MB)
8. **Default behavior:** `100`
9. **Dependencies & side effects:** `ActivityRecorderService` enforces rotation/pruning against the active cap.
10. **Risks:** Low if bounded between 10 MB and 500 MB.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Medium.
14. **Recommendation:** **Medium priority**

---

### Low Priority

#### 7. `smt.publicReconcileIntervalSeconds` — SMT Public Registry Reconciliation Cadence
1. **Proposed switch name:** `smt.publicReconcileIntervalSeconds`
2. **Application affected:** SMT
3. **Code location:** `com.rupeecrm.mgmt.git.PublicRegistryPublisher` (`@Scheduled(fixedDelayString = "${mgmt.public.reconcile.interval-ms:60000}")`)
4. **What it controls:** Tunes how frequently SMT reconciles pending public projections (`licenses/`, `messages/`, `announcements/`) against `license-registry`.
5. **Why useful remotely:** Lets operators slow down reconciliation if GitHub API rate limits are tight.
6. **Scope:** Global (SMT).
7. **Data type & values:** `INTEGER` (`30`–`3600` seconds)
8. **Default behavior:** `60`
9. **Dependencies & side effects:** Affects background reconciliation latency only; direct publish on operator action still runs immediately.
10. **Risks:** Low, though SMT already has local `SettingsService` / properties for operator tuning.
11. **Runtime safe:** Yes (if converted to dynamic scheduler).
12. **Restart required:** No (with dynamic reschedule).
13. **Complexity:** Medium.
14. **Recommendation:** **Low priority**

#### 8. `planner.stockAlertsEnabled` — Background Stock & Planner Alert Notifications
1. **Proposed switch name:** `planner.stockAlertsEnabled`
2. **Application affected:** RupeeCRM
3. **Code location:** `com.billing.simple.billsoft.service.PlannerNotificationScheduler` (`stock-alerts`, `due-items`)
4. **What it controls:** Toggles background desktop/in-app alert polling for low stock and planner reminders.
5. **Why useful remotely:** Emergency relief if a notification loop impacts UI responsiveness.
6. **Scope:** Global (though customers may prefer local notification preferences).
7. **Data type & values:** `BOOLEAN` (`true` / `false`)
8. **Default behavior:** `true`
9. **Dependencies & side effects:** Does not affect inventory quantities or accounting.
10. **Risks:** Low, but better kept as a local user preference unless an emergency bug arises.
11. **Runtime safe:** Yes.
12. **Restart required:** No.
13. **Complexity:** Low.
14. **Recommendation:** **Low priority**

---

## 5. Candidates Explicitly Rejected (Do Not Implement)

1. **Core Billing, GST, Inventory, or PO Workflows (`InvoiceService`, `PurchaseOrderService`, `DebtorService`):** Must never be remotely toggled; disabling or altering accounting/stock logic remotely risks financial inconsistency and customer business disruption.
2. **Licensing Enforcement & Offline Grace (`LicenseEnforcementFilter`, `LicenseCoordinator`, `LicenseAccessService`):** Must remain cryptographically signed per-installation (`licenses/{machineId}.lic`), never overridden by a global unsigned switch.
3. **Authentication, Application Password, Feature Lock PIN, or Employee Permissions (`AuthController`, `FeatureLockController`, `RemoteRecoverySyncService`):** Security boundaries and credential resets must remain strictly governed by local user setup and Ed25519-signed per-machine recovery envelopes.
4. **Local Auto-Backup & Restore (`AutoBackupService`, `BackupService`):** Customer data protection and backup retention must stay under customer local control and never be remotely disabled.
5. **Telegram Bot / Employee Pairing (`TelegramBotController`):** Customer-owned bot tokens and per-firm operational preferences belong strictly to local customer settings.

---

## 6. Recommended Implementation Order

1. **Phase 1 (Immediate value, lowest risk):** `updates.autoCheckEnabled`, `announcements.enabled`
2. **Phase 2 (Support & diagnostics):** `support.packageGenerationEnabled`, `diagnostics.activityCaptureMaxMb`
3. **Phase 3 (Performance relief):** `forecast.backgroundEnabled`, `updates.releaseNotesEnabled`

---

## 7. Architecture Evolution Recommendation

Every future switch should be registered in both SMT's `RemoteSettingRegistry` and RupeeCRM's `RemoteSettingDefinition` with strict type/range validation, safe fallback to the last valid local value, and zero speculative keys. Keep per-customer overrides out of `config/app-config.json`—per-installation controls belong in signed `licenses/{machineId}.lic` or `recovery/{machineId}.json`.
