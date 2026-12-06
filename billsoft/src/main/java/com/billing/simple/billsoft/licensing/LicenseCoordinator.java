package com.billing.simple.billsoft.licensing;

import com.billing.simple.billsoft.dataprotection.DataProtectionCredentialStore;
import com.billing.simple.billsoft.licensing.model.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/**
 * Orchestrates local offline startup validation, low-traffic background synchronization,
 * and deliberate in-flight locked recovery for RupeeCRM Schema 3 licensing.
 */
@Service
public class LicenseCoordinator implements DataProtectionEntitlement {

    public static final long TOTAL_BUDGET_MS = 8000L;

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");
    private static final int NON_EMI_SYNC_INTERVAL_DAYS = 30;
    private static final int ACTIVE_EMI_SYNC_INTERVAL_DAYS = 3;

    private final MachineIdentity machineIdentity;
    private final LicenseVerifier licenseVerifier;
    private final LicenseStorage licenseStorage;
    private final SnoozeManager snoozeManager;
    private final DataProtectionCredentialStore credentialStore;
    private final ObjectMapper mapper;
    private final ScheduledExecutorService scheduler;

    private final AtomicBoolean inFlightSyncLock = new AtomicBoolean(false);
    private final Function<String, String> defaultFetcher = this::fetchRegistryFileDefault;
    private Function<String, String> registryFetcher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.billing.simple.billsoft.service.NotificationService notificationService;

    private LicensePayload activeLicense;
    private ValidationResult currentValidationResult = ValidationResult.CORRUPT_PAYLOAD;
    private Consumer<ValidationResult> statusChangeListener;
    private volatile Runnable backupCheckHook;
    private boolean dailySyncScheduled = false;

    public LicenseCoordinator() {
        this(new MachineIdentity(), new LicenseVerifier(), new LicenseStorage(), new SnoozeManager(), new DataProtectionCredentialStore());
    }

    public LicenseCoordinator(MachineIdentity machineIdentity, LicenseVerifier licenseVerifier, LicenseStorage licenseStorage) {
        this(machineIdentity, licenseVerifier, licenseStorage, new SnoozeManager(), new DataProtectionCredentialStore());
    }

    public LicenseCoordinator(MachineIdentity machineIdentity, LicenseVerifier licenseVerifier, LicenseStorage licenseStorage, SnoozeManager snoozeManager) {
        this(machineIdentity, licenseVerifier, licenseStorage, snoozeManager, new DataProtectionCredentialStore());
    }

    public LicenseCoordinator(MachineIdentity machineIdentity, LicenseVerifier licenseVerifier, LicenseStorage licenseStorage, SnoozeManager snoozeManager, DataProtectionCredentialStore credentialStore) {
        this.machineIdentity = machineIdentity;
        this.licenseVerifier = licenseVerifier;
        this.licenseStorage = licenseStorage;
        this.snoozeManager = snoozeManager;
        this.credentialStore = credentialStore != null ? credentialStore : new DataProtectionCredentialStore();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rupeecrm-license-sync");
            t.setDaemon(true);
            return t;
        });
        this.registryFetcher = defaultFetcher;
    }

    public void setNotificationService(com.billing.simple.billsoft.service.NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    public void setRegistryFetcher(Function<String, String> customFetcher) {
        this.registryFetcher = customFetcher != null ? customFetcher : defaultFetcher;
    }

    /**
     * Fast-path local startup check (Zero network latency).
     * Returns true if application is permitted to start.
     */
    public synchronized boolean validateOnStartup() {
        String machineId = machineIdentity.getMachineId();
        this.activeLicense = licenseStorage.loadLocalLicense();

        // If local license is missing or not valid, attempt initial online activation sync
        if (activeLicense == null || !licenseVerifier.verifyLicense(activeLicense, machineId).isValid()) {
            try {
                syncWithRegistry(true);
            } catch (Exception ignored) {
            }
        }

        if (activeLicense == null) {
            currentValidationResult = ValidationResult.CORRUPT_PAYLOAD;
            return false;
        }

        // 1. Verify cryptographic signature & machine identity
        ValidationResult result = licenseVerifier.verifyLicense(activeLicense, machineId);
        if (!result.isValid() && result != ValidationResult.EMI_RESTRICTED) {
            currentValidationResult = result;
            return false;
        }

        // 2. Rollback check against highest recorded revision for THIS license ID
        int highestSeen = licenseStorage.getHighestRevision();
        String recordedId = licenseStorage.getRecordedLicenseId();
        boolean sameLicense = (recordedId == null || recordedId.equals(activeLicense.getLicenseId()));
        if (sameLicense && activeLicense.getRevision() < highestSeen) {
            currentValidationResult = ValidationResult.INVALID_SIGNATURE;
            return false;
        }

        currentValidationResult = result;

        // Check and reset snoozes if revision changed
        snoozeManager.checkAndResetOnRevisionBump(activeLicense.getRevision());

        // Schedule background low-traffic cadence sync
        scheduleDailySync();
        return true;
    }

    /**
     * Legacy hook retained for compatibility; periodic registry synchronization is
     * consolidated in {@link com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService}.
     */
    public synchronized void scheduleDailySync() {
        dailySyncScheduled = true;
    }

    public void performOpportunisticDailySync() {
        syncWithRegistry(false);
    }

    /**
     * Synchronizes local license state with the remote registry following Low-Traffic Rules:
     * - Fully Paid / Non-EMI: checks at most once every 30 days.
     * - Active Outstanding EMI: checks at most once every 3 days.
     * - Restricted: checks once per login.
     * - Expired: checks once per login.
     * - Force ("I HAVE PAID EMI"): exactly 1 immediate check guarded by in-flight mutex.
     *
     * In-Flight Mutex: If a sync is already executing, concurrent attempts return immediately.
     */
    public boolean syncWithRegistry(boolean force) {
        return syncWithRegistry(force, null);
    }

    public boolean syncWithRegistry(boolean force, String etag) {
        ClassifiedFetchResult res = syncWithRegistryDetailed(force, etag);
        return res != null && res.isSuccess();
    }

    public ClassifiedFetchResult syncWithRegistryDetailed(boolean force, String etag) {
        if (!inFlightSyncLock.compareAndSet(false, true)) {
            // In-flight mutex locked: concurrent call rejected to prevent duplicate network traffic
            return new ClassifiedFetchResult(FetchClassification.OVERALL_DEADLINE_EXCEEDED, 429, null, 0);
        }

        try {
            if (this.activeLicense == null) {
                this.activeLicense = licenseStorage.loadLocalLicense();
            }

            LocalDate todayDate = LocalDate.now(DEFAULT_ZONE);
            String today = todayDate.toString();
            String lastChecked = licenseStorage.getLastSuccessfulCheckDate();

            if (!force && lastChecked != null && !lastChecked.isBlank()) {
                try {
                    LocalDate lastCheckedDate = LocalDate.parse(lastChecked);
                    long daysSinceCheck = java.time.temporal.ChronoUnit.DAYS.between(lastCheckedDate, todayDate);

                    boolean hasActiveEmi = activeLicense != null && activeLicense.getEmi() != null && 
                            Boolean.TRUE.equals(activeLicense.getEmi().getEnabled()) &&
                            !"SETTLED".equalsIgnoreCase(activeLicense.getEmi().getState() != null ? activeLicense.getEmi().getState().getEmiStatus() : null);

                    boolean requiresPromptSync = currentValidationResult == ValidationResult.EMI_RESTRICTED ||
                            currentValidationResult == ValidationResult.SUSPENDED ||
                            currentValidationResult == ValidationResult.INVALID_SIGNATURE ||
                            currentValidationResult == ValidationResult.CORRUPT_PAYLOAD ||
                            (activeLicense != null && activeLicense.getStatus() == LicenseStatus.SUSPENDED) ||
                            licenseVerifier.isExpired(activeLicense, Instant.now());

                    if (requiresPromptSync) {
                        // Do not suppress remote recovery checks for suspended, restricted, or invalid licenses
                    } else if (hasActiveEmi) {
                        if (daysSinceCheck < ACTIVE_EMI_SYNC_INTERVAL_DAYS) {
                            return new ClassifiedFetchResult(FetchClassification.NOT_MODIFIED, 304, null, 0);
                        }
                    } else {
                        if (daysSinceCheck < NON_EMI_SYNC_INTERVAL_DAYS) {
                            return new ClassifiedFetchResult(FetchClassification.NOT_MODIFIED, 304, null, 0);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            long startNanos = System.nanoTime();
            long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(TOTAL_BUDGET_MS);
            boolean terminalNetworkFailureEncountered = false;

            String machineId = machineIdentity.getMachineId();
            ClassifiedFetchResult licenseResult = null;

            // 1. Fetch remote license from registry within deadline
            // On forced syncs (manual Check Online / EMI recovery / suspended startup recovery),
            // bypass stale ETag and prefer authoritative GitHub API first to avoid 5-minute CDN lag.
            String effectiveEtag = force ? null : etag;
            try {
                licenseResult = fetchWithClassification("licenses/" + machineId + ".lic", deadlineNanos, effectiveEtag, force);
                if (licenseResult.isTerminalNetworkFailure()) {
                    terminalNetworkFailureEncountered = true;
                }

                if (licenseResult.isNotModified()) {
                    // Remote license not modified: local license confirmed up to date
                    if (this.activeLicense == null) {
                        this.activeLicense = licenseStorage.loadLocalLicense();
                    }
                    if (this.activeLicense != null) {
                        licenseStorage.updateSyncState(today, activeLicense.getRevision(), activeLicense.getLicenseId());
                        ValidationResult localVerify = licenseVerifier.verifyLicense(activeLicense, machineId);
                        notifyStatusChange(localVerify);
                        return licenseResult;
                    }
                }

                String body = licenseResult.getBody();

                if (body != null && !body.isBlank()) {
                    String cleanJson = deobfuscateIfNeeded(body.trim());
                    LicensePayload remoteLicense = null;
                    try {
                        remoteLicense = mapper.readValue(cleanJson, LicensePayload.class);
                    } catch (Exception parseEx) {
                        // Malformed payload preserves existing local license
                    }
                    if (remoteLicense != null) {
                        ValidationResult remoteVerify = licenseVerifier.verifyLicense(remoteLicense, machineId);

                        if (remoteVerify.isValid() || remoteVerify == ValidationResult.EMI_RESTRICTED ||
                                remoteVerify == ValidationResult.SUSPENDED || remoteVerify == ValidationResult.REVOKED) {
                            int localHighest = licenseStorage.getHighestRevision();
                            String localLicId = licenseStorage.getRecordedLicenseId();
                            if (localLicId == null && activeLicense != null) {
                                localLicId = activeLicense.getLicenseId();
                            }
                            boolean isNewLicenseId = (localLicId == null || !localLicId.equals(remoteLicense.getLicenseId()));

                            // Reject rollback attempts for the same license ID
                            if (isNewLicenseId || remoteLicense.getRevision() >= localHighest) {
                                licenseStorage.updateSyncState(today, remoteLicense.getRevision(), remoteLicense.getLicenseId());

                                if (activeLicense == null || !licenseStorage.getLicenseFile().exists() || isNewLicenseId || remoteLicense.getRevision() >= activeLicense.getRevision()) {
                                    licenseStorage.saveLocalLicense(remoteLicense);
                                    this.activeLicense = remoteLicense;
                                }

                                if (remoteLicense.getStatus() == LicenseStatus.SUSPENDED) {
                                    notifyStatusChange(ValidationResult.SUSPENDED);
                                    return licenseResult;
                                }
                                if (remoteLicense.getStatus() == LicenseStatus.REVOKED) {
                                    notifyStatusChange(ValidationResult.REVOKED);
                                    return licenseResult;
                                }
                                if (remoteVerify == ValidationResult.EMI_RESTRICTED) {
                                    notifyStatusChange(ValidationResult.EMI_RESTRICTED);
                                    return licenseResult;
                                }

                                if (licenseVerifier.isExpired(remoteLicense, Instant.now())) {
                                    notifyStatusChange(ValidationResult.EXPIRED);
                                    return licenseResult;
                                }

                                notifyStatusChange(ValidationResult.VALID);
                                return licenseResult;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                // Fail-open network resiliency: Network/DNS/HTTP error preserves existing valid local license
            }

            // If terminal network failure was encountered or budget is exhausted, abort secondary stages
            if (terminalNetworkFailureEncountered || System.nanoTime() >= deadlineNanos) {
                return licenseResult != null ? licenseResult :
                        new ClassifiedFetchResult(FetchClassification.CONNECTION_FAILURE, -1, null, 0);
            }

            // 2. Fetch customer inbox messages
            CustomerMessageSyncResult msgSync = syncCustomerMessagesWithDeadline(machineId, deadlineNanos);
            if (msgSync.isTerminalNetworkFailure()) {
                terminalNetworkFailureEncountered = true;
            }

            if (terminalNetworkFailureEncountered || System.nanoTime() >= deadlineNanos) {
                return licenseResult != null ? licenseResult :
                        new ClassifiedFetchResult(FetchClassification.CONNECTION_FAILURE, -1, null, 0);
            }

            // 3. Fetch Data Protection configuration
            try {
                ClassifiedFetchResult vaultResult = fetchWithClassification("config/vault-config.json", deadlineNanos);
                String vaultConfigBody = vaultResult.getBody();
                if (vaultConfigBody != null && !vaultConfigBody.isBlank()) {
                    JsonNode root = mapper.readTree(vaultConfigBody);
                    if (root.has("version") && root.has("protectedPayload") && root.has("signature")) {
                        int ver = root.get("version").asInt();
                        String payload = root.get("protectedPayload").asText();
                        String sig = root.get("signature").asText();
                        credentialStore.updateCredential(ver, payload, sig, licenseVerifier.getMasterPublicKey(), licenseVerifier.getFallbackPublicKey());
                    }
                }
            } catch (Exception ignored) {
            }

            if (backupCheckHook != null) {
                try {
                    backupCheckHook.run();
                } catch (Throwable ignored) {
                }
            }

            return licenseResult != null ? licenseResult :
                    new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, null, 0);
        } finally {
            inFlightSyncLock.set(false);
        }
    }

    public ClassifiedFetchResult fetchWithClassification(String subPath, long deadlineNanos) {
        return fetchWithClassification(subPath, deadlineNanos, null);
    }

    public ClassifiedFetchResult fetchWithClassification(String subPath, long deadlineNanos, String etag) {
        return fetchWithClassification(subPath, deadlineNanos, etag, false);
    }

    public ClassifiedFetchResult fetchWithClassification(String subPath, long deadlineNanos, String etag, boolean preferApiFirst) {
        if (this.registryFetcher != null && this.registryFetcher != this.defaultFetcher) {
            long start = System.nanoTime();
            try {
                String body = registryFetcher.apply(subPath);
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                if (body != null && !body.isBlank()) {
                    return new ClassifiedFetchResult(FetchClassification.SUCCESS, 200, body, elapsed);
                } else {
                    return new ClassifiedFetchResult(FetchClassification.RESOURCE_NOT_FOUND, 404, null, elapsed);
                }
            } catch (Exception e) {
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                return new ClassifiedFetchResult(FetchClassification.CONNECTION_FAILURE, -1, null, elapsed);
            }
        }
        return fetchRegistryWithFallback(subPath, deadlineNanos, etag, preferApiFirst);
    }

    public ClassifiedFetchResult fetchRegistryWithFallback(String subPath, long deadlineNanos) {
        return fetchRegistryWithFallback(subPath, deadlineNanos, null, false);
    }

    public ClassifiedFetchResult fetchRegistryWithFallback(String subPath, long deadlineNanos, String etag) {
        return fetchRegistryWithFallback(subPath, deadlineNanos, etag, false);
    }

    public ClassifiedFetchResult fetchRegistryWithFallback(String subPath, long deadlineNanos, String etag, boolean preferApiFirst) {
        long now = System.nanoTime();
        if (now >= deadlineNanos) {
            return new ClassifiedFetchResult(FetchClassification.OVERALL_DEADLINE_EXCEEDED, -1, null, 0);
        }

        String rawBase = LicensingConfig.getRegistryBaseUrl();
        String rawUrl = rawBase + "/" + subPath;
        String apiBase = LicensingConfig.getApiBaseUrl();
        String branch = LicensingConfig.getBranch();
        String apiUrl = apiBase + "/" + subPath + "?ref=" + branch;

        String primaryUrl = preferApiFirst ? apiUrl : rawUrl;
        String fallbackUrl = preferApiFirst ? rawUrl : apiUrl;

        ClassifiedFetchResult primaryResult = (etag != null)
                ? fetchHttpClassified(primaryUrl, deadlineNanos, etag)
                : fetchHttpClassified(primaryUrl, deadlineNanos);
        if (primaryResult.isSuccess()) {
            return primaryResult;
        }

        // If overall deadline is already exceeded or insufficient time remains (< 200ms), abort before fallback
        if (System.nanoTime() >= deadlineNanos || (deadlineNanos - System.nanoTime()) < TimeUnit.MILLISECONDS.toNanos(200)) {
            return primaryResult != null ? primaryResult :
                    new ClassifiedFetchResult(FetchClassification.OVERALL_DEADLINE_EXCEEDED, -1, null, 0);
        }

        ClassifiedFetchResult fallbackResult = (etag != null)
                ? fetchHttpClassified(fallbackUrl, deadlineNanos, etag)
                : fetchHttpClassified(fallbackUrl, deadlineNanos);
        if (fallbackResult.isSuccess()) {
            return fallbackResult;
        }

        return fallbackResult != null ? fallbackResult : primaryResult;
    }

    public ClassifiedFetchResult fetchHttpClassified(String urlStr, long deadlineNanos) {
        return fetchHttpClassified(urlStr, deadlineNanos, null);
    }

    public ClassifiedFetchResult fetchHttpClassified(String urlStr, long deadlineNanos, String etag) {
        long callStart = System.nanoTime();
        long remainingNanos = deadlineNanos - callStart;
        if (remainingNanos <= 0) {
            return new ClassifiedFetchResult(FetchClassification.OVERALL_DEADLINE_EXCEEDED, -1, null, 0);
        }
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        if (remainingMs < 50) {
            return new ClassifiedFetchResult(FetchClassification.OVERALL_DEADLINE_EXCEEDED, -1, null, 0);
        }

        int connectTimeout = (int) Math.min(Math.max(remainingMs / 2, 500), 3000);
        int readTimeout = (int) Math.min(Math.max(remainingMs - connectTimeout, 500), 4500);

        HttpURLConnection conn = null;
        try {
            URL url = URI.create(urlStr).toURL();
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "RupeeCRM-Desktop/1.0");
            conn.setRequestProperty("Accept", "application/vnd.github.v3.raw, application/json, text/plain, */*");

            if (etag != null && !etag.isBlank()) {
                conn.setRequestProperty("If-None-Match", etag.trim());
            }

            String token = LicensingConfig.getLicenseAuthToken();
            // ONLY send Authorization header to api.github.com, NOT to raw.githubusercontent.com
            // (raw.githubusercontent.com returns 404 when Bearer authorization is attached)
            if (token != null && !token.isBlank() && "api.github.com".equalsIgnoreCase(url.getHost())) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }

            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            conn.setInstanceFollowRedirects(false);

            int code = conn.getResponseCode();
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStart);
            String responseEtag = conn.getHeaderField("ETag");

            if ((code == 301 || code == 302 || code == 307 || code == 308)) {
                String location = conn.getHeaderField("Location");
                if (location != null && !location.isBlank() && (deadlineNanos - System.nanoTime()) > 0) {
                    URL nextUrl = URI.create(location).toURL();
                    conn.disconnect();
                    conn = (HttpURLConnection) nextUrl.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "RupeeCRM-Desktop/1.0");
                    conn.setRequestProperty("Accept", "application/vnd.github.v3.raw, application/json, text/plain, */*");
                    if (etag != null && !etag.isBlank()) {
                        conn.setRequestProperty("If-None-Match", etag.trim());
                    }
                    if (token != null && !token.isBlank() && "api.github.com".equalsIgnoreCase(nextUrl.getHost())) {
                        conn.setRequestProperty("Authorization", "Bearer " + token);
                    }
                    conn.setConnectTimeout(connectTimeout);
                    conn.setReadTimeout(readTimeout);
                    conn.setInstanceFollowRedirects(false);
                    code = conn.getResponseCode();
                    elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStart);
                    responseEtag = conn.getHeaderField("ETag");
                }
            }

            if (code == 304) {
                return new ClassifiedFetchResult(FetchClassification.NOT_MODIFIED, 304, null, elapsed, responseEtag != null ? responseEtag : etag);
            } else if (code == 200) {
                try (InputStream in = conn.getInputStream()) {
                    String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    body = extractGitHubApiContentIfNeeded(body);
                    return new ClassifiedFetchResult(FetchClassification.SUCCESS, code, body, elapsed, responseEtag);
                }
            } else if (code == 404) {
                return new ClassifiedFetchResult(FetchClassification.RESOURCE_NOT_FOUND, code, null, elapsed, responseEtag);
            } else if (code == 403 || code == 401) {
                return new ClassifiedFetchResult(FetchClassification.FORBIDDEN_OR_UNAUTHORIZED, code, null, elapsed, responseEtag);
            } else if (code >= 500 && code < 600) {
                return new ClassifiedFetchResult(FetchClassification.SERVER_ERROR, code, null, elapsed, responseEtag);
            } else {
                return new ClassifiedFetchResult(FetchClassification.SERVER_ERROR, code, null, elapsed, responseEtag);
            }
        } catch (java.net.SocketTimeoutException e) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStart);
            FetchClassification classification = elapsed >= connectTimeout ? FetchClassification.CONNECT_TIMEOUT : FetchClassification.READ_TIMEOUT;
            return new ClassifiedFetchResult(classification, -1, null, elapsed);
        } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.NoRouteToHostException e) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStart);
            return new ClassifiedFetchResult(FetchClassification.CONNECTION_FAILURE, -1, null, elapsed);
        } catch (Exception e) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callStart);
            return new ClassifiedFetchResult(FetchClassification.CONNECTION_FAILURE, -1, null, elapsed);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {}
            }
        }
    }

    private String extractGitHubApiContentIfNeeded(String body) {
        if (body == null || body.isBlank()) return body;
        String trimmed = body.trim();
        if (trimmed.startsWith("{") && trimmed.contains("\"content\"") && trimmed.contains("\"encoding\"")) {
            try {
                JsonNode root = mapper.readTree(trimmed);
                if (root.has("content") && root.has("encoding") && "base64".equalsIgnoreCase(root.get("encoding").asText())) {
                    String base64Content = root.get("content").asText().replaceAll("\\s+", "");
                    byte[] decoded = java.util.Base64.getDecoder().decode(base64Content);
                    return new String(decoded, StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            }
        }
        return body;
    }

    private static boolean isTrustedGitHubHost(String host) {
        if (host == null) {
            return false;
        }
        return host.equalsIgnoreCase("api.github.com") || host.equalsIgnoreCase("raw.githubusercontent.com");
    }

    private String fetchRegistryFileDefault(String subPath) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOTAL_BUDGET_MS);
        ClassifiedFetchResult res = fetchRegistryWithFallback(subPath, deadlineNanos);
        return res.getBody();
    }

    private String fetchHttpText(String urlStr) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOTAL_BUDGET_MS);
        ClassifiedFetchResult res = fetchHttpClassified(urlStr, deadlineNanos);
        return res.getBody();
    }

    /**
     * Installs a newly received .lic file.
     */
    public synchronized ValidationResult activateLicense(LicensePayload license) {
        String machineId = machineIdentity.getMachineId();
        ValidationResult result = licenseVerifier.verifyLicense(license, machineId);
        if (!result.isValid() && result != ValidationResult.EMI_RESTRICTED) {
            return result;
        }
        try {
            licenseStorage.saveLocalLicense(license);
            licenseStorage.updateSyncState(LocalDate.now(DEFAULT_ZONE).toString(), license.getRevision(), license.getLicenseId());
            this.activeLicense = license;
            this.currentValidationResult = result;
            scheduleDailySync();
            notifyStatusChange(result);
            return result;
        } catch (Exception e) {
            return ValidationResult.CORRUPT_PAYLOAD;
        }
    }

    public void setStatusChangeListener(Consumer<ValidationResult> listener) {
        this.statusChangeListener = listener;
    }

    private void notifyStatusChange(ValidationResult result) {
        this.currentValidationResult = result;
        if (statusChangeListener != null) {
            statusChangeListener.accept(result);
        }
    }

    public LicensePayload getActiveLicense() {
        return activeLicense;
    }

    public ValidationResult getCurrentValidationResult() {
        return currentValidationResult;
    }

    public MachineIdentity getMachineIdentity() {
        return machineIdentity;
    }

    public LicenseStorage getLicenseStorage() {
        return licenseStorage;
    }

    public LicenseVerifier getLicenseVerifier() {
        return licenseVerifier;
    }

    @Override
    public boolean isDataProtectionEnabled() {
        return false;
    }

    @Override
    public Instant getDataProtectionExpiresAt() {
        return null;
    }

    @Override
    public boolean isDataProtectionActive() {
        return false;
    }

    @Override
    public String getLicenseId() {
        return activeLicense != null && activeLicense.getLicenseId() != null ? activeLicense.getLicenseId() : "";
    }

    @Override
    public String getMachineId() {
        return machineIdentity.getMachineId();
    }

    @Override
    public void registerBackupCheckHook(Runnable hook) {
        this.backupCheckHook = hook;
    }

    public DataProtectionCredentialStore getCredentialStore() {
        return credentialStore;
    }

    public Long getLicenseDaysRemaining() {
        if (activeLicense == null || activeLicense.getExpiresAt() == null || activeLicense.getPlan() == MembershipPlan.GOLD) {
            return null; // Lifetime
        }
        Instant now = Instant.now();
        if (now.isAfter(activeLicense.getExpiresAt())) {
            return 0L;
        }
        return java.time.temporal.ChronoUnit.DAYS.between(now, activeLicense.getExpiresAt());
    }

    public Long getDataProtectionDaysRemaining() {
        if (activeLicense == null || !Boolean.TRUE.equals(activeLicense.getDataProtectionEnabled()) || activeLicense.getDataProtectionExpiresAt() == null) {
            return null;
        }
        Instant now = Instant.now();
        if (now.isAfter(activeLicense.getDataProtectionExpiresAt())) {
            return 0L;
        }
        return java.time.temporal.ChronoUnit.DAYS.between(now, activeLicense.getDataProtectionExpiresAt());
    }

    public SnoozeManager getSnoozeManager() {
        return snoozeManager;
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }

    private String deobfuscateIfNeeded(String text) {
        if (text == null || text.isBlank()) return text;
        String trimmed = text.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return trimmed;
        }
        try {
            byte[] binary = java.util.Base64.getDecoder().decode(trimmed);
            byte[] unmasked = new byte[binary.length];
            for (int i = 0; i < binary.length; i++) {
                unmasked[i] = (byte) (binary[i] ^ 0x5C);
            }
            String result = new String(unmasked, java.nio.charset.StandardCharsets.UTF_8);
            if (result.startsWith("{") || result.startsWith("[")) {
                return result;
            }
        } catch (Exception ignored) {
        }
        return trimmed;
    }

    public static record CustomerMessageSyncResult(
            boolean success,
            int activeCount,
            String error,
            boolean terminalNetworkFailure
    ) {
        public boolean isTerminalNetworkFailure() {
            return terminalNetworkFailure;
        }
    }

    /**
     * Refreshes customer-specific messages for the current Machine ID from the public registry,
     * preserving last-known-good cached messages on any failure.
     */
    public synchronized CustomerMessageSyncResult syncCustomerMessages() {
        String machineId = machineIdentity.getMachineId();
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        return syncCustomerMessagesWithDeadline(machineId, deadlineNanos);
    }

    private CustomerMessageSyncResult syncCustomerMessagesWithDeadline(String machineId, long deadlineNanos) {
        if (machineId == null || machineId.isBlank()) {
            return new CustomerMessageSyncResult(false, 0, "Machine ID unavailable", false);
        }
        try {
            ClassifiedFetchResult msgResult = fetchWithClassification("messages/" + machineId + ".json", deadlineNanos);
            if (msgResult.isTerminalNetworkFailure()) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Network error while fetching customer messages", true);
            }
            if (msgResult.getHttpStatusCode() == 404 || msgResult.getClassification() == FetchClassification.RESOURCE_NOT_FOUND) {
                return new CustomerMessageSyncResult(true, countActiveCachedMessages(machineId), null, false);
            }
            if (!msgResult.isSuccess()) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Customer messages fetch failed (HTTP " + msgResult.getHttpStatusCode() + ")", false);
            }
            String msgBody = msgResult.getBody();
            if (msgBody == null || msgBody.isBlank()) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Empty customer messages response", false);
            }
            CustomerMessageEnvelope env = mapper.readValue(msgBody, CustomerMessageEnvelope.class);
            if (env == null || env.getMessages() == null) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Invalid customer messages schema", false);
            }
            if (env.getMachineId() != null && !env.getMachineId().isBlank()
                    && !env.getMachineId().trim().equalsIgnoreCase(machineId.trim())) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Machine ID mismatch in customer messages envelope", false);
            }
            CustomerMessageEnvelope existingEnv = licenseStorage.loadInboxEnvelope();
            if (env.getRevision() != null && existingEnv != null && existingEnv.getRevision() != null
                    && env.getRevision() < existingEnv.getRevision()) {
                return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                        "Stale customer messages revision rejected", false);
            }

            List<CustomerMessage> existingLocal = existingEnv != null && existingEnv.getMessages() != null
                    ? existingEnv.getMessages() : new ArrayList<>();
            java.util.Set<String> readMessageIds = new java.util.HashSet<>();
            java.util.Set<String> previousIds = new java.util.HashSet<>();
            for (CustomerMessage existing : existingLocal) {
                if (existing.getMessageId() != null && !existing.getMessageId().isBlank()) {
                    String id = existing.getMessageId().trim();
                    previousIds.add(id);
                    if (existing.isRead()) {
                        readMessageIds.add(id);
                    }
                }
            }

            Instant now = Instant.now();
            List<CustomerMessage> verifiedMsgs = new ArrayList<>();
            java.util.Set<String> activeEligibleIds = new java.util.HashSet<>();
            int activeCount = 0;

            for (CustomerMessage msg : env.getMessages()) {
                if (licenseVerifier.verifyMessage(machineId, msg)) {
                    if (msg.getMessageId() != null && readMessageIds.contains(msg.getMessageId().trim())) {
                        msg.setRead(true);
                    }
                    verifiedMsgs.add(msg);
                    if (msg.isCurrentlyEligible(now)) {
                        activeCount++;
                        if (msg.getMessageId() != null && !msg.getMessageId().isBlank()) {
                            String id = msg.getMessageId().trim();
                            activeEligibleIds.add(id);
                            if (notificationService != null) {
                                try {
                                    notificationService.createOrUpdate(com.billing.simple.billsoft.dto.NotificationRequest.builder()
                                            .firmId(com.billing.simple.billsoft.entities.Notification.GLOBAL_FIRM_ID)
                                            .eventKey("management:broadcast:" + id)
                                            .category(com.billing.simple.billsoft.entities.NotificationCategory.LICENSING)
                                            .priority(mapNotificationPriority(msg.getEffectivePriority()))
                                            .title(msg.getTitle() != null ? msg.getTitle() : "Announcement")
                                            .body(msg.getBody())
                                            .sender("RupeeCRM Management")
                                            .primaryActionLabel("Open System")
                                            .primaryActionType(com.billing.simple.billsoft.entities.NotificationActionType.NAVIGATE)
                                            .primaryActionTarget("settings")
                                            .build());
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                }
            }

            if (notificationService != null) {
                for (String prevId : previousIds) {
                    if (!activeEligibleIds.contains(prevId)) {
                        try {
                            notificationService.resolveByEventKey(
                                    com.billing.simple.billsoft.entities.Notification.GLOBAL_FIRM_ID,
                                    "management:broadcast:" + prevId,
                                    com.billing.simple.billsoft.entities.NotificationStatus.DISMISSED);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }

            CustomerMessageEnvelope toSave = new CustomerMessageEnvelope(machineId, verifiedMsgs);
            toSave.setSchemaVersion(env.getSchemaVersion());
            toSave.setRevision(env.getRevision());
            toSave.setGeneratedAt(env.getGeneratedAt());
            licenseStorage.saveInboxEnvelope(toSave);

            return new CustomerMessageSyncResult(true, activeCount, null, false);
        } catch (Exception e) {
            return new CustomerMessageSyncResult(false, countActiveCachedMessages(machineId),
                    e.getMessage() != null ? e.getMessage() : "Customer messages sync failed", false);
        }
    }

    public List<CustomerMessage> getActiveInboxMessages() {
        String machineId = machineIdentity.getMachineId();
        CustomerMessageEnvelope env = licenseStorage.loadInboxEnvelope();
        if (env == null || env.getMessages() == null) {
            return new ArrayList<>();
        }
        if (env.getMachineId() != null && !env.getMachineId().isBlank()
                && machineId != null && !env.getMachineId().trim().equalsIgnoreCase(machineId.trim())) {
            return new ArrayList<>();
        }
        Instant now = Instant.now();
        List<CustomerMessage> active = new ArrayList<>();
        for (CustomerMessage msg : env.getMessages()) {
            if (msg != null && msg.isCurrentlyEligible(now)
                    && (machineId == null || licenseVerifier.verifyMessage(machineId, msg))) {
                active.add(msg);
            }
        }
        return active;
    }

    public ClassifiedFetchResult fetchRecoveryEnvelope(String machineId) {
        if (machineId == null || machineId.isBlank()) {
            return null;
        }
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        return fetchWithClassification("recovery/" + machineId.trim().toUpperCase(java.util.Locale.ROOT) + ".json", deadlineNanos);
    }

    private int countActiveCachedMessages(String machineId) {
        return getActiveInboxMessages().size();
    }

    private static com.billing.simple.billsoft.entities.NotificationPriority mapNotificationPriority(String priority) {
        if ("URGENT".equalsIgnoreCase(priority)) {
            return com.billing.simple.billsoft.entities.NotificationPriority.CRITICAL;
        }
        if ("IMPORTANT".equalsIgnoreCase(priority) || "HIGH".equalsIgnoreCase(priority)) {
            return com.billing.simple.billsoft.entities.NotificationPriority.HIGH;
        }
        return com.billing.simple.billsoft.entities.NotificationPriority.NORMAL;
    }
}
