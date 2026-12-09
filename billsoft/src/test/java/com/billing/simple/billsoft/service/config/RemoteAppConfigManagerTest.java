package com.billing.simple.billsoft.service.config;

import com.billing.simple.billsoft.service.scheduler.CheckType;
import com.billing.simple.billsoft.service.scheduler.GitCheckExecutionResult;
import com.billing.simple.billsoft.service.scheduler.GitCheckSchedulerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RemoteAppConfigManagerTest {

    @TempDir
    Path tempDir;

    private GitCheckSchedulerService scheduler;
    private GitCheckSchedulerService scheduler2;

    @AfterEach
    void tearDown() {
        if (scheduler != null) scheduler.stop();
        if (scheduler2 != null) scheduler2.stop();
    }

    @Test
    void validatesPersistsReloadsAcrossRestartAndAppliesDynamicInterval() {
        File cfgFile = tempDir.resolve("remote_app_config.json").toFile();
        File stateFile = tempDir.resolve("git_scheduler_state.json").toFile();
        File lockFile = tempDir.resolve("git_scheduler.lock").toFile();
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneId.of("UTC"));

        RemoteAppConfigManager mgr = new RemoteAppConfigManager(cfgFile, new ObjectMapper());
        scheduler = new GitCheckSchedulerService(clock, stateFile, lockFile);
        mgr.setSchedulerService(scheduler);

        // Before any valid remote config, existing default intervals remain intact
        assertNull(mgr.getPollingIntervalHours());
        assertNull(scheduler.getRemotePollingIntervalHours());
        assertEquals(Duration.ofHours(24), scheduler.calculateInterval(CheckType.ANNOUNCEMENTS));

        // Apply valid published config with unknown future key (must be ignored safely)
        String validJson = "{\"schemaVersion\":1,\"configVersion\":2,\"updatedAt\":\"2026-12-09T10:00:00Z\",\"settings\":{\"polling.intervalHours\":48,\"future.unknownSwitch\":true}}";
        assertTrue(mgr.applyRawDocument(validJson.getBytes(StandardCharsets.UTF_8)));
        assertEquals(48, mgr.getPollingIntervalHours());
        assertEquals(2L, mgr.getConfigVersion());
        assertEquals(48, scheduler.getRemotePollingIntervalHours());
        assertEquals(Duration.ofHours(48), scheduler.calculateInterval(CheckType.ANNOUNCEMENTS));
        assertEquals(Duration.ofHours(48), scheduler.calculateInterval(CheckType.RECOVERY));
        assertTrue(cfgFile.exists());

        // Reject unsupported schemaVersion and invalid polling values without overwriting valid 48h config
        assertFalse(mgr.applyRawDocument("{\"schemaVersion\":99,\"configVersion\":3,\"settings\":{\"polling.intervalHours\":6}}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(mgr.applyRawDocument("{\"schemaVersion\":1,\"configVersion\":3,\"settings\":{\"polling.intervalHours\":0}}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(mgr.applyRawDocument("{\"schemaVersion\":1,\"configVersion\":3,\"settings\":{\"polling.intervalHours\":12.5}}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(mgr.applyRawDocument("{\"schemaVersion\":1,\"configVersion\":3,\"settings\":{\"polling.intervalHours\":999}}".getBytes(StandardCharsets.UTF_8)));
        assertFalse(mgr.applyRawDocument("{not-json".getBytes(StandardCharsets.UTF_8)));

        assertEquals(48, mgr.getPollingIntervalHours());
        assertEquals(48, scheduler.getRemotePollingIntervalHours());

        // Restart: new manager & scheduler load persisted 48h before starting polling
        RemoteAppConfigManager restartedMgr = new RemoteAppConfigManager(cfgFile, new ObjectMapper());
        assertEquals(48, restartedMgr.getPollingIntervalHours());
        assertEquals(2L, restartedMgr.getConfigVersion());

        // Dynamic reduction from 48h -> 6h without restart
        String updatedJson = "{\"schemaVersion\":1,\"configVersion\":3,\"updatedAt\":\"2026-12-09T11:00:00Z\",\"settings\":{\"polling.intervalHours\":6}}";
        assertTrue(mgr.applyRawDocument(updatedJson.getBytes(StandardCharsets.UTF_8)));
        assertEquals(6, scheduler.getRemotePollingIntervalHours());
        assertEquals(Duration.ofHours(6), scheduler.calculateInterval(CheckType.LICENSE));

        // Manual Refresh works immediately regardless of interval
        AtomicInteger manualCalls = new AtomicInteger(0);
        scheduler.registerHandler(CheckType.APP_CONFIG, (t, e) -> {
            manualCalls.incrementAndGet();
            return GitCheckExecutionResult.success("etag-1");
        });
        assertEquals(true, scheduler.syncAll(true).get("allSucceeded"));
        assertEquals(1, manualCalls.get());
    }

    @Test
    void multipleIndependentInstallationsApplySameGlobalPublishedConfig() {
        String published = "{\"schemaVersion\":1,\"configVersion\":4,\"updatedAt\":\"2026-12-09T12:00:00Z\",\"settings\":{\"polling.intervalHours\":36}}";
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T12:05:00Z"), ZoneId.of("UTC"));

        RemoteAppConfigManager install1 = new RemoteAppConfigManager(tempDir.resolve("inst1.json").toFile(), new ObjectMapper());
        scheduler = new GitCheckSchedulerService(clock, tempDir.resolve("s1.json").toFile(), tempDir.resolve("l1.lock").toFile());
        install1.setSchedulerService(scheduler);

        RemoteAppConfigManager install2 = new RemoteAppConfigManager(tempDir.resolve("inst2.json").toFile(), new ObjectMapper());
        scheduler2 = new GitCheckSchedulerService(clock, tempDir.resolve("s2.json").toFile(), tempDir.resolve("l2.lock").toFile());
        install2.setSchedulerService(scheduler2);

        assertTrue(install1.applyRawDocument(published.getBytes(StandardCharsets.UTF_8)));
        assertTrue(install2.applyRawDocument(published.getBytes(StandardCharsets.UTF_8)));

        assertEquals(36, scheduler.getRemotePollingIntervalHours());
        assertEquals(36, scheduler2.getRemotePollingIntervalHours());
    }
}
