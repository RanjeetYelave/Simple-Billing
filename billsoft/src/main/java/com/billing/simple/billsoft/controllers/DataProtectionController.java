package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.dataprotection.DataProtectionService;
import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.dto.BackupInspectionDTO;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.BackupService;
import com.billing.simple.billsoft.util.PasswordUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * REST API for Data Protection operations (Status, Manual Sync, Cloud Restore).
 * Enforces authentication and gates destructive cloud restore behind master password authorization.
 */
@RestController
@RequestMapping("/api/dataprotection")
@CrossOrigin
public class DataProtectionController {

    private final DataProtectionService dataProtectionService;
    private final BackupService backupService;
    private final com.billing.simple.billsoft.service.AutoBackupService autoBackupService;
    private final AuthController authController;
    private final AppConfigRepository appConfigRepo;
    private final ObjectMapper mapper;

    public DataProtectionController(DataProtectionService dataProtectionService,
                                  BackupService backupService,
                                  com.billing.simple.billsoft.service.AutoBackupService autoBackupService,
                                  AuthController authController,
                                  AppConfigRepository appConfigRepo) {
        this.dataProtectionService = dataProtectionService;
        this.backupService = backupService;
        this.autoBackupService = autoBackupService;
        this.authController = authController;
        this.appConfigRepo = appConfigRepo;
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        if (this.dataProtectionService != null && this.autoBackupService != null) {
            this.dataProtectionService.setAutoBackupService(this.autoBackupService);
        }
    }

    private boolean isMasterAuthorized(String masterPassword) {
        if (!authController.isAuthEnabled()) {
            return true;
        }
        if (masterPassword == null || masterPassword.isBlank()) {
            return false;
        }
        String globalPassword = appConfigRepo.findById("global_password")
                .map(AppConfig::getConfigValue)
                .orElse("");
        return (PasswordUtil.checkPassword(masterPassword, globalPassword))
                || authController.verifyMasterPassword(masterPassword);
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus() {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "DATA_PROTECTION_RETIRED",
                "message", "Data Protection feature has been retired operationally."
        ));
    }

    @PostMapping("/backup-now")
    public ResponseEntity<Map<String, Object>> runBackupNow(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "DATA_PROTECTION_RETIRED",
                "message", "Data Protection feature has been retired operationally."
        ));
    }

    @RequestMapping(value = "/inspect-cloud", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<?> inspectCloudBackup(
            HttpServletRequest request,
            @RequestBody(required = false) Map<String, String> body,
            @RequestParam(value = "machineId", required = false) String paramMachineId,
            @RequestParam(value = "licenseId", required = false) String paramLicenseId) {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "DATA_PROTECTION_RETIRED",
                "message", "Data Protection feature has been retired operationally."
        ));
    }

    @PostMapping("/restore-cloud")
    public ResponseEntity<Map<String, Object>> restoreCloudBackup(
            HttpServletRequest request,
            @RequestParam(value = "machineId", required = false) String machineId,
            @RequestParam(value = "licenseId", required = false) String licenseId,
            @RequestParam(value = "firmIds", required = false) List<Long> firmIds,
            @RequestParam(value = "mode", defaultValue = "clone") String mode,
            @RequestParam(value = "targetFirmId", required = false) Long targetFirmId) {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "DATA_PROTECTION_RETIRED",
                "message", "Data Protection feature has been retired operationally."
        ));
    }
}
