package com.billing.simple.billsoft.security;

import com.billing.simple.billsoft.controllers.AuthController;
import com.billing.simple.billsoft.controllers.DeveloperAccessController;
import com.billing.simple.billsoft.demo.DemoModeService;
import com.billing.simple.billsoft.demo.EnvironmentModeContext;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DisplayName("Developer Access & Demo Mode Separation Security Tests")
public class DeveloperAccessAndDemoSeparationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AuthController authController;

    @Autowired
    private AppConfigRepository appConfigRepo;

    @Autowired
    private FirmDetailsRepository firmRepo;

    @Autowired
    private DemoModeService demoModeService;

    @BeforeEach
    void setUp() {
        appConfigRepo.deleteAll();
        firmRepo.deleteAll();

        FirmDetails firm = new FirmDetails();
        firm.setFirmName("Security Test Firm");
        firmRepo.save(firm);

        Map<String, String> enableReq = new HashMap<>();
        enableReq.put("password", "Test@1234");
        authController.enableAuth(enableReq);
    }

    @AfterEach
    void tearDown() {
        try {
            if (EnvironmentModeContext.isDemoMode()) {
                demoModeService.exitDemoMode();
            }
        } catch (Exception ignored) {
        }
        try {
            mockMvc.perform(post("/api/system/developer-access/lock")
                    .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }));
        } catch (Exception ignored) {
        }
        authController.invalidateAllSessions();
        appConfigRepo.deleteAll();
        firmRepo.deleteAll();
    }

    @Test
    @DisplayName("Developer Access starts locked on fresh instance, unlocks with 9999, and locks again without exposing PIN")
    void developerAccessLifecycleAndPinHiding() throws Exception {
        DeveloperAccessController freshController = new DeveloperAccessController();
        MockHttpServletRequest localReq = new MockHttpServletRequest();
        localReq.setRemoteAddr("127.0.0.1");
        assertFalse(Boolean.TRUE.equals(freshController.getStatus(localReq).getBody().get("unlocked")));

        MvcResult initialStatus = mockMvc.perform(get("/api/system/developer-access/status")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(false))
                .andReturn();
        assertFalse(initialStatus.getResponse().getContentAsString().contains("9999"));

        MvcResult wrongPin = mockMvc.perform(post("/api/system/developer-access/verify")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"1234\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.unlocked").value(false))
                .andReturn();
        assertFalse(wrongPin.getResponse().getContentAsString().contains("9999"));

        MvcResult rightPin = mockMvc.perform(post("/api/system/developer-access/verify")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"9999\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(true))
                .andReturn();
        assertFalse(rightPin.getResponse().getContentAsString().contains("9999"));

        mockMvc.perform(get("/api/system/developer-access/status")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(true));

        mockMvc.perform(post("/api/system/developer-access/lock")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(false));
    }

    @Test
    @DisplayName("Diagnostics, Dev Logs, Heartbeat, Storage & Developer Access work on localhost without X-Auth-Token and block non-loopback")
    void localhostBypassAndRemoteRejectionWithAuthEnabled() throws Exception {
        String[] localhostEndpoints = {
                "/api/diagnostics/api-suite",
                "/api/diagnostics/tenant-integrity-audit",
                "/api/system/dev-logs",
                "/api/system/dev-logs/export",
                "/api/system/heartbeat",
                "/api/statistics/storage",
                "/api/system/developer-access/status"
        };

        for (String endpoint : localhostEndpoints) {
            MvcResult localRes = mockMvc.perform(get(endpoint)
                            .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                    .andReturn();
            int localStatus = localRes.getResponse().getStatus();
            assertNotEquals(401, localStatus, "Localhost must not return 401 for " + endpoint);
            assertNotEquals(403, localStatus, "Localhost must not return 403 for " + endpoint);

            mockMvc.perform(get(endpoint)
                            .with(req -> { req.setRemoteAddr("198.51.100.10"); return req; }))
                    .andExpect(status().isForbidden());
        }

        mockMvc.perform(post("/api/system/developer-access/verify")
                        .with(req -> { req.setRemoteAddr("198.51.100.10"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"9999\"}"))
                .andExpect(status().isForbidden());

        // Business endpoints remain strictly protected without X-Auth-Token
        String[] protectedEndpoints = {
                "/api/invoices",
                "/api/customers",
                "/api/backup/status"
        };
        for (String endpoint : protectedEndpoints) {
            mockMvc.perform(get(endpoint)
                            .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("Demo Mode error never exposes 0000 and enters/resets/exits independently of Developer Access")
    void demoModeIndependentFromDeveloperAccessAndHidesPin() throws Exception {
        // Confirm Developer Access is locked
        mockMvc.perform(get("/api/system/developer-access/status")
                        .with(req -> { req.setRemoteAddr("127.0.0.1"); return req; }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(false));

        IllegalArgumentException err = assertThrows(IllegalArgumentException.class,
                () -> demoModeService.enterDemoMode("1111"));
        assertFalse(err.getMessage().contains("0000"), "Demo Mode error must never reveal PIN 0000");

        demoModeService.enterDemoMode("0000");
        assertTrue(EnvironmentModeContext.isDemoMode());

        demoModeService.resetDemoDatabase();
        assertTrue(EnvironmentModeContext.isDemoMode());

        demoModeService.exitDemoMode();
        assertFalse(EnvironmentModeContext.isDemoMode());
        assertEquals(1, firmRepo.count(), "Exiting Demo Mode must preserve normal firm DB");
    }
}
