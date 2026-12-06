package com.billing.simple.billsoft.recovery;

import com.billing.simple.billsoft.controllers.FeatureLockController;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.util.PasswordUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class FeatureLockPhase4SecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppConfigRepository appConfigRepo;

    private final ObjectMapper mapper = new ObjectMapper();

    private String loginWithAppPassword(String password) throws Exception {
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword(password)));
        appConfigRepo.save(new AppConfig("auth_enabled", "true"));
        String loginJson = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(loginJson).get("token").asText();
    }

    @Test
    void ordinaryAuthTokenCannotModifyExistingFeatureLockWithoutPinAuthorization() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,invoices"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_TIMEOUT, "5"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));

        // 1. Cannot disable with only X-Auth-Token
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isForbidden());
        assertEquals("true", appConfigRepo.findById(FeatureLockController.KEY_ENABLED).orElseThrow().getConfigValue());

        // 2. Cannot overwrite PIN with only X-Auth-Token
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"pin\":\"9999\"}"))
                .andExpect(status().isForbidden());
        assertTrue(PasswordUtil.verifyPinPbkdf2("4829",
                appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).orElseThrow().getConfigValue()));

        // 3. Cannot modify features or timeout with only X-Auth-Token
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"features\":[\"hr\"],\"timeoutMinutes\":60}"))
                .andExpect(status().isForbidden());
        assertEquals("hr,invoices", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
        assertEquals("5", appConfigRepo.findById(FeatureLockController.KEY_TIMEOUT).orElseThrow().getConfigValue());

        // 4. Wrong currentPin returns 401 and does not partially modify config
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPin\":\"1111\",\"enabled\":false,\"timeoutMinutes\":15}"))
                .andExpect(status().isUnauthorized());
        assertEquals("true", appConfigRepo.findById(FeatureLockController.KEY_ENABLED).orElseThrow().getConfigValue());
        assertEquals("5", appConfigRepo.findById(FeatureLockController.KEY_TIMEOUT).orElseThrow().getConfigValue());
    }

    @Test
    void initialSetupWorksAndDisablingInvalidatesActiveFeatureSessions() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "FEATURE_PIN_REQUIRED"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,firm"));

        // Initial setup without existing PIN succeeds and preserves existing features when omitted
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"pin\":\"4829\",\"timeoutMinutes\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.setupState").value("COMPLETE"));
        assertEquals("hr,firm", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());

        // Verify PIN to obtain active feature token
        String verifyJson = mockMvc.perform(post("/api/security/feature-lock/verify")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"4829\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String featureToken = mapper.readTree(verifyJson).get("featureToken").asText();
        assertTrue(appConfigRepo.findById(FeatureLockController.SESSION_PREFIX + featureToken).isPresent());

        // Invalid partial payload with valid token must not partially mutate state
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"pin\":\"0000\",\"timeoutMinutes\":30}"))
                .andExpect(status().isBadRequest());
        assertEquals("10", appConfigRepo.findById(FeatureLockController.KEY_TIMEOUT).orElseThrow().getConfigValue());

        // Legitimate feature/timeout update with valid X-Feature-Lock-Token succeeds
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"features\":[\"hr\",\"invoices\"],\"timeoutMinutes\":15}"))
                .andExpect(status().isOk());
        assertEquals("hr,invoices", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
        assertEquals("15", appConfigRepo.findById(FeatureLockController.KEY_TIMEOUT).orElseThrow().getConfigValue());

        // Disabling Feature Lock invalidates all active sessions
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        assertTrue(appConfigRepo.findById(FeatureLockController.SESSION_PREFIX + featureToken).isEmpty());

        // Re-enabling with currentPin leaves stale token rejected
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPin\":\"4829\",\"enabled\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/invoices")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void slidingBackendTimeoutExtendsValidTokensAndRejectsExpiredTokens() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,firm"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_TIMEOUT, "10"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));

        String verifyJson = mockMvc.perform(post("/api/security/feature-lock/verify")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"4829\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String featureToken = mapper.readTree(verifyJson).get("featureToken").asText();

        // Set expiry close to now (5 seconds ahead) and hit a protected endpoint; expiry must slide ~10 minutes ahead
        String sessionKey = FeatureLockController.SESSION_PREFIX + featureToken;
        LocalDateTime nearExpiry = LocalDateTime.now().plusSeconds(5);
        appConfigRepo.save(new AppConfig(sessionKey, nearExpiry.toString()));

        mockMvc.perform(get("/api/products").param("firmId", "1")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken))
                .andExpect(status().isOk());

        LocalDateTime extendedExpiry = LocalDateTime.parse(
                appConfigRepo.findById(sessionKey).orElseThrow().getConfigValue());
        assertTrue(extendedExpiry.isAfter(LocalDateTime.now().plusMinutes(9)),
                "Valid request must slide backend session expiry forward by timeoutMinutes");

        // Expired token must be rejected and deleted (not extended)
        appConfigRepo.save(new AppConfig(sessionKey, LocalDateTime.now().minusSeconds(1).toString()));
        mockMvc.perform(get("/api/products").param("firmId", "1")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken))
                .andExpect(status().isForbidden());
        assertTrue(appConfigRepo.findById(sessionKey).isEmpty());

        // Expired token also cannot authorize /update
        appConfigRepo.save(new AppConfig(sessionKey, LocalDateTime.now().minusSeconds(1).toString()));
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", featureToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isForbidden());
        assertTrue(appConfigRepo.findById(sessionKey).isEmpty());
    }

    @Test
    void migrateLocalCannotOverwriteExistingPinEvenWithIncompleteSetupState() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,invoices"));

        // 1. Incomplete/inconsistent setup state with existing PIN -> 409 Conflict, PIN & features untouched
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "EXISTING_NEEDS_MIGRATION"));
        mockMvc.perform(post("/api/security/feature-lock/migrate-local")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"9999\",\"features\":[\"hr\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("FEATURE_PIN_ALREADY_CONFIGURED"));

        assertTrue(PasswordUtil.verifyPinPbkdf2("4829",
                appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).orElseThrow().getConfigValue()));
        assertEquals("hr,invoices", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());

        // 2. COMPLETE setup state -> idempotent response, PIN & features untouched
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        mockMvc.perform(post("/api/security/feature-lock/migrate-local")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"9999\",\"features\":[\"hr\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.setupState").value("COMPLETE"))
                .andExpect(jsonPath("$.alreadyMigrated").value(true));

        assertTrue(PasswordUtil.verifyPinPbkdf2("4829",
                appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).orElseThrow().getConfigValue()));
        assertEquals("hr,invoices", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
    }

    @Test
    void migrateLocalPreservesFeaturesAndSupportsIdempotentFirstTimeMigration() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "EXISTING_NEEDS_MIGRATION"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,firm,inbox"));

        // Migration without local PIN transitions to FEATURE_PIN_REQUIRED while preserving existing features
        mockMvc.perform(post("/api/security/feature-lock/migrate-local")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.setupState").value("FEATURE_PIN_REQUIRED"));
        assertEquals("hr,firm,inbox", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());

        // Replay in FEATURE_PIN_REQUIRED with empty features does not wipe existing features
        mockMvc.perform(post("/api/security/feature-lock/migrate-local")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"features\":[\"hr\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.setupState").value("FEATURE_PIN_REQUIRED"))
                .andExpect(jsonPath("$.alreadyMigrated").value(true));
        assertEquals("hr,firm,inbox", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());

        // Legitimate first-time migration with valid PIN completes setup and preserves features when omitted
        mockMvc.perform(post("/api/security/feature-lock/migrate-local")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"6543\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.setupState").value("COMPLETE"));
        assertTrue(PasswordUtil.verifyPinPbkdf2("6543",
                appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).orElseThrow().getConfigValue()));
        assertEquals("hr,firm,inbox", appConfigRepo.findById(FeatureLockController.KEY_FEATURES).orElseThrow().getConfigValue());
    }

    @Test
    void pinChangeInvalidatesOldTokensEmptyPinPreservesHashAndZeroTimeoutDoesNotExtend() throws Exception {
        String authToken = loginWithAppPassword("AppPass123!");
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_SETUP_STATE, "COMPLETE"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_ENABLED, "true"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_FEATURES, "hr,firm"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_TIMEOUT, "0"));
        appConfigRepo.save(new AppConfig(FeatureLockController.KEY_PIN_HASH, PasswordUtil.hashPinPbkdf2("4829")));

        String verifyJson = mockMvc.perform(post("/api/security/feature-lock/verify")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pin\":\"4829\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String oldToken = mapper.readTree(verifyJson).get("featureToken").asText();
        String sessionKey = FeatureLockController.SESSION_PREFIX + oldToken;
        String initialExpiry = appConfigRepo.findById(sessionKey).orElseThrow().getConfigValue();

        // With timeoutMinutes == 0, valid request succeeds but does not slide expiry
        mockMvc.perform(get("/api/products").param("firmId", "1")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", oldToken))
                .andExpect(status().isOk());
        assertEquals(initialExpiry, appConfigRepo.findById(sessionKey).orElseThrow().getConfigValue());

        // Empty replacement pin with currentPin preserves existing PIN
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPin\":\"4829\",\"enabled\":true,\"pin\":\"\"}"))
                .andExpect(status().isOk());
        assertTrue(PasswordUtil.verifyPinPbkdf2("4829",
                appConfigRepo.findById(FeatureLockController.KEY_PIN_HASH).orElseThrow().getConfigValue()));

        // Changing PIN invalidates previously issued feature token
        mockMvc.perform(post("/api/security/feature-lock/update")
                        .header("X-Auth-Token", authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPin\":\"4829\",\"enabled\":true,\"pin\":\"7391\"}"))
                .andExpect(status().isOk());
        assertTrue(appConfigRepo.findById(sessionKey).isEmpty());
        mockMvc.perform(get("/api/products").param("firmId", "1")
                        .header("X-Auth-Token", authToken)
                        .header("X-Feature-Lock-Token", oldToken))
                .andExpect(status().isForbidden());
    }
}
