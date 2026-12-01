package com.billing.simple.billsoft.telegram;

import com.billing.simple.billsoft.telegram.client.TelegramApiClient;
import com.billing.simple.billsoft.telegram.service.TelegramConnectionStatusService;
import com.billing.simple.billsoft.telegram.service.TelegramConnectionStatusService.TelegramStatus;
import com.billing.simple.billsoft.telegram.service.TelegramPollerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class TelegramConnectionStatusServiceTest {

    private TelegramPollerService pollerService;
    private TelegramApiClient apiClient;
    private TelegramConnectionStatusService statusService;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        pollerService = mock(TelegramPollerService.class);
        apiClient = mock(TelegramApiClient.class);
        statusService = new TelegramConnectionStatusService(apiClient, pollerService);
        mapper = new ObjectMapper();
    }

    @Test
    void testNotConfiguredWhenNoTokenAvailable() {
        when(pollerService.hasStoredToken()).thenReturn(false);

        Map<String, Object> summary = statusService.getConnectionStatusSummary();

        assertEquals("NOT_CONFIGURED", summary.get("status"));
        assertEquals(false, summary.get("configured"));
        assertEquals(false, summary.get("connected"));
        assertNull(summary.get("botUsername"));
        try {
            verify(apiClient, never()).getMe(any(), any());
        } catch (Exception ignored) {}
    }

    @Test
    void testConnectedWhenGetMeSucceeds() throws Exception {
        String token = "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11";
        when(pollerService.hasStoredToken()).thenReturn(true);
        when(pollerService.resolveRawBotToken()).thenReturn(token);

        ObjectNode root = mapper.createObjectNode();
        root.put("ok", true);
        ObjectNode result = root.putObject("result");
        result.put("id", 123456L);
        result.put("is_bot", true);
        result.put("username", "RupeeCrmBot");

        when(apiClient.getMe(eq(token), any(Duration.class))).thenReturn(root);

        Map<String, Object> summary = statusService.getConnectionStatusSummary();

        assertEquals("CONNECTED", summary.get("status"));
        assertEquals(true, summary.get("configured"));
        assertEquals(true, summary.get("connected"));
        assertEquals("@RupeeCrmBot", summary.get("botUsername"));
        // Confirm token is NEVER returned in response
        assertFalse(summary.containsKey("token"));
        assertFalse(summary.containsValue(token));
        assertFalse(summary.toString().contains(token));
    }

    @Test
    void testInvalidCredentialsOn401Unauthorized() throws Exception {
        String token = "123456:invalidtoken";
        when(pollerService.hasStoredToken()).thenReturn(true);
        when(pollerService.resolveRawBotToken()).thenReturn(token);
        when(apiClient.getMe(eq(token), any(Duration.class)))
                .thenThrow(new IOException("Telegram getMe failed with HTTP 401: Unauthorized"));

        Map<String, Object> summary = statusService.getConnectionStatusSummary();

        assertEquals("INVALID_CREDENTIALS", summary.get("status"));
        assertEquals(true, summary.get("configured"));
        assertEquals(false, summary.get("connected"));
        assertNull(summary.get("botUsername"));
        assertFalse(summary.toString().contains(token));
    }

    @Test
    void testNetworkUnavailableOnConnectionTimeout() throws Exception {
        String token = "123456:validtoken";
        when(pollerService.hasStoredToken()).thenReturn(true);
        when(pollerService.resolveRawBotToken()).thenReturn(token);
        when(apiClient.getMe(eq(token), any(Duration.class)))
                .thenThrow(new IOException("Connection timed out"));

        Map<String, Object> summary = statusService.getConnectionStatusSummary();

        assertEquals("NETWORK_UNAVAILABLE", summary.get("status"));
        assertEquals(true, summary.get("configured"));
        assertEquals(false, summary.get("connected"));
        assertNull(summary.get("botUsername"));
    }

    @Test
    void testInvalidTokenFormatDirectlyFailsFastWithoutNetworkCall() throws Exception {
        when(pollerService.hasStoredToken()).thenReturn(true);
        when(pollerService.resolveRawBotToken()).thenReturn("bad_token_format");

        TelegramStatus status = statusService.getStatus(true);

        assertEquals(TelegramStatus.INVALID_CREDENTIALS, status);
        verify(apiClient, never()).getMe(any(), any());
    }

    @Test
    void testCachingPreventsRedundantNetworkProbes() throws Exception {
        String token = "123456:validtoken";
        when(pollerService.hasStoredToken()).thenReturn(true);
        when(pollerService.resolveRawBotToken()).thenReturn(token);

        ObjectNode root = mapper.createObjectNode();
        root.put("ok", true);
        ObjectNode result = root.putObject("result");
        result.put("username", "CachedBot");
        when(apiClient.getMe(eq(token), any(Duration.class))).thenReturn(root);

        Map<String, Object> first = statusService.getConnectionStatusSummary();
        Map<String, Object> second = statusService.getConnectionStatusSummary();

        assertEquals("CONNECTED", first.get("status"));
        assertEquals("CONNECTED", second.get("status"));
        verify(apiClient, times(1)).getMe(any(), any());
    }
}
