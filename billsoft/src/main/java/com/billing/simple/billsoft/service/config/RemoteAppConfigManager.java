package com.billing.simple.billsoft.service.config;

import com.billing.simple.billsoft.licensing.LicensingConfig;
import com.billing.simple.billsoft.service.scheduler.GitCheckExecutionResult;
import com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.*;

/**
 * Reusable Remote Application Configuration Manager for RupeeCRM.
 * Fetches config/app-config.json via centralized sync, validates schema and typed settings,
 * atomically persists the last known valid configuration, and applies updates dynamically.
 */
@Service
public class RemoteAppConfigManager {

    private static final Logger log = LoggerFactory.getLogger(RemoteAppConfigManager.class);
    public static final String REMOTE_CONFIG_RELATIVE_PATH = "config/app-config.json";
    public static final String LOCAL_FILE_NAME = "remote_app_config.json";

    private final File configFile;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;

    private volatile PersistedConfig activeConfig;

    @Autowired(required = false)
    @Lazy
    private GitCheckSchedulerService schedulerService;

    public RemoteAppConfigManager() {
        this(resolveDefaultConfigFile(), new ObjectMapper());
    }

    public RemoteAppConfigManager(File configFile, ObjectMapper mapper) {
        this.configFile = configFile;
        this.mapper = (mapper != null ? mapper : new ObjectMapper()).copy()
                .enable(SerializationFeature.INDENT_OUTPUT);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        loadFromDisk();
    }

    private static File resolveDefaultConfigFile() {
        File storageDir = LicensingConfig.getStorageDirectory();
        File baseDir = (storageDir != null && storageDir.getParentFile() != null)
                ? storageDir.getParentFile()
                : storageDir;
        return new File(baseDir, LOCAL_FILE_NAME);
    }

    @PostConstruct
    public void init() {
        loadFromDisk();
    }

    public void setSchedulerService(GitCheckSchedulerService schedulerService) {
        this.schedulerService = schedulerService;
    }

    public synchronized void loadFromDisk() {
        if (configFile == null || !configFile.exists() || !configFile.isFile()) {
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(configFile.toPath());
            PersistedConfig parsed = parseAndValidate(bytes);
            if (parsed != null) {
                this.activeConfig = parsed;
            }
        } catch (Exception e) {
            log.warn("Could not load persisted remote app config from {}: {}", configFile.getAbsolutePath(), e.getMessage());
        }
    }

    /**
     * Retrieves config/app-config.json from license-registry (Raw URL with GitHub API fallback).
     * Invoked exclusively by GitCheckSchedulerService during centralized synchronization.
     */
    public GitCheckExecutionResult syncFromRemote(String currentEtag) {
        try {
            FetchResult fetch = fetchRemoteDocument(currentEtag);
            if (fetch.notModified) {
                return GitCheckExecutionResult.notModified(fetch.etag);
            }
            if (fetch.statusCode == 403 || fetch.statusCode == 429) {
                return GitCheckExecutionResult.rateLimited("GitHub API rate limited",
                        java.time.Instant.now().plus(Duration.ofHours(1)));
            }
            if (fetch.statusCode == 404) {
                // Remote config not yet published: keep existing defaults/persisted config without failing sync
                return GitCheckExecutionResult.success(fetch.etag);
            }
            if (!fetch.success || fetch.body == null) {
                return GitCheckExecutionResult.networkError(fetch.error != null ? fetch.error : "HTTP " + fetch.statusCode);
            }

            boolean applied = applyRawDocument(fetch.body);
            if (!applied) {
                // Invalid or unsupported remote document: preserve last valid config, do not crash sync
                return GitCheckExecutionResult.success(fetch.etag);
            }
            return GitCheckExecutionResult.success(fetch.etag);
        } catch (Exception e) {
            log.warn("Remote app config sync failed (retaining last valid config): {}", e.getMessage());
            return GitCheckExecutionResult.networkError(e.getMessage());
        }
    }

    /**
     * Validates and applies a raw JSON document. Returns true if valid and accepted,
     * false if malformed, unsupported schemaVersion, or invalid setting value (last valid config preserved).
     */
    public synchronized boolean applyRawDocument(byte[] jsonBytes) {
        PersistedConfig candidate = parseAndValidate(jsonBytes);
        if (candidate == null) {
            return false;
        }
        this.activeConfig = candidate;
        persistToDisk(candidate);
        Integer hours = candidate.pollingIntervalHours;
        if (hours != null && schedulerService != null) {
            schedulerService.applyRemotePollingIntervalHours(hours);
        }
        return true;
    }

    private PersistedConfig parseAndValidate(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length == 0) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(jsonBytes);
            if (root == null || !root.isObject()) {
                log.warn("Rejected remote app config: root must be a JSON object.");
                return null;
            }
            if (!root.has("schemaVersion") || !root.get("schemaVersion").isIntegralNumber()) {
                log.warn("Rejected remote app config: missing or invalid schemaVersion.");
                return null;
            }
            int schemaVersion = root.get("schemaVersion").asInt();
            if (schemaVersion != RemoteSettingDefinition.SUPPORTED_SCHEMA_VERSION) {
                log.warn("Rejected remote app config: unsupported schemaVersion={}", schemaVersion);
                return null;
            }
            long configVersion = root.path("configVersion").asLong(0L);
            if (configVersion < 1L) {
                log.warn("Rejected remote app config: invalid configVersion={}", configVersion);
                return null;
            }
            String updatedAt = root.hasNonNull("updatedAt") ? root.get("updatedAt").asText() : null;
            JsonNode settingsNode = root.get("settings");
            if (settingsNode == null || !settingsNode.isObject()) {
                log.warn("Rejected remote app config: missing settings object.");
                return null;
            }

            Integer pollingHours = null;
            if (settingsNode.has(RemoteSettingDefinition.KEY_POLLING_INTERVAL_HOURS)) {
                JsonNode valNode = settingsNode.get(RemoteSettingDefinition.KEY_POLLING_INTERVAL_HOURS);
                Object rawVal = valNode.isNumber() ? valNode.numberValue()
                        : (valNode.isTextual() ? valNode.asText() : (valNode.isBoolean() ? valNode.asBoolean() : null));
                pollingHours = RemoteSettingDefinition.validatePollingIntervalHours(rawVal);
                if (pollingHours == null) {
                    log.warn("Rejected remote app config: invalid {} value; retaining previous valid config.",
                            RemoteSettingDefinition.KEY_POLLING_INTERVAL_HOURS);
                    return null;
                }
            }

            // Preserve only validated/known settings cleanly; unknown optional keys are ignored safely
            Map<String, Object> validSettings = new LinkedHashMap<>();
            if (pollingHours != null) {
                validSettings.put(RemoteSettingDefinition.KEY_POLLING_INTERVAL_HOURS, pollingHours);
            }
            return new PersistedConfig(schemaVersion, configVersion, updatedAt, validSettings, pollingHours);
        } catch (Exception e) {
            log.warn("Rejected malformed remote app config: {}", e.getMessage());
            return null;
        }
    }

    private void persistToDisk(PersistedConfig cfg) {
        if (configFile == null || cfg == null) return;
        try {
            File parent = configFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("schemaVersion", cfg.schemaVersion);
            doc.put("configVersion", cfg.configVersion);
            doc.put("updatedAt", cfg.updatedAt);
            doc.put("settings", cfg.settings);

            File tmp = new File(configFile.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), (mapper.writeValueAsString(doc) + "\n").getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), configFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) {
                Files.move(tmp.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("Failed to persist remote app config to {}: {}", configFile.getAbsolutePath(), e.getMessage());
        }
    }

    public Integer getPollingIntervalHours() {
        PersistedConfig cfg = this.activeConfig;
        return cfg != null ? cfg.pollingIntervalHours : null;
    }

    public Long getConfigVersion() {
        PersistedConfig cfg = this.activeConfig;
        return cfg != null ? cfg.configVersion : null;
    }

    public String getUpdatedAt() {
        PersistedConfig cfg = this.activeConfig;
        return cfg != null ? cfg.updatedAt : null;
    }

    public Map<String, Object> getStatusSnapshot() {
        PersistedConfig cfg = this.activeConfig;
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("hasRemoteConfig", cfg != null);
        snap.put("schemaVersion", cfg != null ? cfg.schemaVersion : null);
        snap.put("configVersion", cfg != null ? cfg.configVersion : null);
        snap.put("updatedAt", cfg != null ? cfg.updatedAt : null);
        snap.put("pollingIntervalHours", cfg != null ? cfg.pollingIntervalHours : null);
        return snap;
    }

    protected FetchResult fetchRemoteDocument(String currentEtag) throws Exception {
        String rawUrl = LicensingConfig.getRegistryBaseUrl() + "/" + REMOTE_CONFIG_RELATIVE_PATH;
        FetchResult rawRes = executeGet(rawUrl, currentEtag, false);
        if (rawRes.success || rawRes.notModified) {
            return rawRes;
        }
        String apiUrl = LicensingConfig.getApiBaseUrl() + "/" + REMOTE_CONFIG_RELATIVE_PATH
                + "?ref=" + LicensingConfig.getBranch();
        FetchResult apiRes = executeGet(apiUrl, currentEtag, true);
        if (apiRes.success && apiRes.body != null) {
            try {
                JsonNode node = mapper.readTree(apiRes.body);
                if (node != null && node.hasNonNull("content")) {
                    String b64 = node.get("content").asText().replaceAll("\\s+", "");
                    byte[] decoded = Base64.getDecoder().decode(b64);
                    return new FetchResult(true, false, 200, apiRes.etag, decoded, null);
                }
            } catch (Exception ignored) {}
        }
        return apiRes;
    }

    private FetchResult executeGet(String url, String etag, boolean apiMode) {
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .GET();
            if (apiMode) {
                req.header("Accept", "application/vnd.github+json");
            }
            if (etag != null && !etag.isBlank()) {
                req.header("If-None-Match", etag);
            }
            String token = LicensingConfig.getLicenseAuthToken();
            if (token != null && !token.isBlank()) {
                req.header("Authorization", "Bearer " + token);
            }
            HttpResponse<byte[]> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            String respEtag = resp.headers().firstValue("ETag").orElse(etag);
            if (code == 304) {
                return new FetchResult(true, true, 304, respEtag, null, null);
            }
            if (code >= 200 && code < 300) {
                return new FetchResult(true, false, code, respEtag, resp.body(), null);
            }
            return new FetchResult(false, false, code, respEtag, null, "HTTP " + code);
        } catch (Exception e) {
            return new FetchResult(false, false, 0, etag, null, e.getMessage());
        }
    }

    public static final class FetchResult {
        public final boolean success;
        public final boolean notModified;
        public final int statusCode;
        public final String etag;
        public final byte[] body;
        public final String error;

        public FetchResult(boolean success, boolean notModified, int statusCode, String etag, byte[] body, String error) {
            this.success = success;
            this.notModified = notModified;
            this.statusCode = statusCode;
            this.etag = etag;
            this.body = body;
            this.error = error;
        }
    }

    private record PersistedConfig(
            int schemaVersion,
            long configVersion,
            String updatedAt,
            Map<String, Object> settings,
            Integer pollingIntervalHours
    ) {}
}
