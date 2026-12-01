package com.billing.simple.billsoft.telegram.service;

import com.billing.simple.billsoft.telegram.client.TelegramApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dedicated service for non-message-sending Telegram bot connectivity checks.
 * Provides instantaneous, cached status to RupeeCRM PIN screen and diagnostic endpoints
 * without blocking login or leaking the bot token to frontend JavaScript.
 */
@Service
public class TelegramConnectionStatusService {

    private static final Logger log = LoggerFactory.getLogger(TelegramConnectionStatusService.class);
    private static final long CACHE_TTL_MS = 60_000L; // 60 seconds TTL
    private static final Duration PROBE_TIMEOUT = Duration.ofMillis(2500); // 2.5 seconds timeout

    public enum TelegramStatus {
        CONNECTED,
        NOT_CONFIGURED,
        INVALID_CREDENTIALS,
        NETWORK_UNAVAILABLE
    }

    private final TelegramApiClient apiClient;
    private final TelegramPollerService pollerService;
    private final ExecutorService asyncRefresher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "telegram-status-probe");
        t.setDaemon(true);
        return t;
    });

    private volatile TelegramStatus cachedStatus = null;
    private volatile String cachedBotUsername = null;
    private volatile long lastCheckTimestamp = 0L;
    private final AtomicBoolean isRefreshing = new AtomicBoolean(false);

    @Autowired
    public TelegramConnectionStatusService(TelegramApiClient apiClient, TelegramPollerService pollerService) {
        this.apiClient = apiClient;
        this.pollerService = pollerService;
    }

    public TelegramStatus getStatus() {
        return getStatus(false);
    }

    public TelegramStatus getStatus(boolean forceRefresh) {
        ensureStatus(forceRefresh);
        return cachedStatus != null ? cachedStatus : TelegramStatus.NOT_CONFIGURED;
    }

    public String getBotUsername() {
        ensureStatus(false);
        return cachedBotUsername;
    }

    public Map<String, Object> getConnectionStatusSummary() {
        ensureStatus(false);
        Map<String, Object> summary = new LinkedHashMap<>();
        TelegramStatus status = cachedStatus != null ? cachedStatus : TelegramStatus.NOT_CONFIGURED;
        summary.put("status", status.name());
        summary.put("configured", status != TelegramStatus.NOT_CONFIGURED);
        summary.put("connected", status == TelegramStatus.CONNECTED);
        if (cachedBotUsername != null && !cachedBotUsername.isBlank()) {
            summary.put("botUsername", cachedBotUsername);
        }
        summary.put("lastChecked", lastCheckTimestamp);
        return summary;
    }

    public void triggerAsyncRefresh() {
        if (isRefreshing.compareAndSet(false, true)) {
            asyncRefresher.submit(() -> {
                try {
                    performProbe();
                } finally {
                    isRefreshing.set(false);
                }
            });
        }
    }

    private void ensureStatus(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        boolean stale = (now - lastCheckTimestamp > CACHE_TTL_MS) || cachedStatus == null;

        if (forceRefresh || cachedStatus == null) {
            // Initial load or explicit refresh: execute synchronously within 2.5s budget
            performProbe();
        } else if (stale) {
            // Stale: return immediately using last known status and refresh in background
            triggerAsyncRefresh();
        }
    }

    public synchronized void performProbe() {
        if (pollerService == null || !pollerService.hasStoredToken()) {
            cachedStatus = TelegramStatus.NOT_CONFIGURED;
            cachedBotUsername = null;
            lastCheckTimestamp = System.currentTimeMillis();
            return;
        }

        String token = pollerService.resolveRawBotToken();
        if (token == null || !token.matches("^[0-9]+:[a-zA-Z0-9_-]+$")) {
            cachedStatus = TelegramStatus.INVALID_CREDENTIALS;
            cachedBotUsername = null;
            lastCheckTimestamp = System.currentTimeMillis();
            return;
        }

        try {
            JsonNode me = apiClient.getMe(token, PROBE_TIMEOUT);
            if (me != null && me.has("ok") && me.get("ok").asBoolean()) {
                JsonNode result = me.get("result");
                String username = (result != null && result.has("username")) ? result.get("username").asText() : "";
                cachedStatus = TelegramStatus.CONNECTED;
                cachedBotUsername = username.isBlank() ? "RupeeAssistant" : "@" + username.replace("@", "");
            } else {
                cachedStatus = TelegramStatus.INVALID_CREDENTIALS;
                cachedBotUsername = null;
            }
        } catch (IOException e) {
            String msg = e.getMessage() != null ? e.getMessage().toLowerCase() : "";
            if (msg.contains("401") || msg.contains("404") || msg.contains("unauthorized")) {
                cachedStatus = TelegramStatus.INVALID_CREDENTIALS;
            } else {
                // Connection refused, timeout, DNS failure, etc.
                cachedStatus = TelegramStatus.NETWORK_UNAVAILABLE;
            }
            cachedBotUsername = null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cachedStatus = TelegramStatus.NETWORK_UNAVAILABLE;
            cachedBotUsername = null;
        } catch (Exception e) {
            cachedStatus = TelegramStatus.NETWORK_UNAVAILABLE;
            cachedBotUsername = null;
        } finally {
            lastCheckTimestamp = System.currentTimeMillis();
        }
    }

    // Testing helper
    public void setStatusForTesting(TelegramStatus status, String botUsername) {
        this.cachedStatus = status;
        this.cachedBotUsername = botUsername;
        this.lastCheckTimestamp = System.currentTimeMillis();
    }
}
