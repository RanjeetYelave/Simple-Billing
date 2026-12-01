package com.billing.simple.billsoft.controllers;

import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.BusinessStatisticsService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

/**
 * Aggregated Business Statistics, UoW Run Rate, and Storage Diagnostics endpoints.
 */
@RestController
@RequestMapping("/api/statistics")
@CrossOrigin(origins = "*")
public class BusinessStatisticsController {

    private final BusinessStatisticsService statisticsService;

    public BusinessStatisticsController(BusinessStatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    @GetMapping("/uow-run-rate")
    public ResponseEntity<Map<String, Object>> getUowRunRate(
            @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
            @RequestParam(value = "firmId", required = false) Long firmIdParam,
            @RequestParam(value = "allFirms", required = false, defaultValue = "false") boolean allFirms) {
        Long targetFirmId = allFirms ? null : resolveFirmId(firmIdHeader, firmIdParam);
        return ResponseEntity.ok(statisticsService.getUowRunRate(targetFirmId));
    }

    @GetMapping("/business")
    public ResponseEntity<Map<String, Object>> getBusinessStatistics(
            @RequestParam(value = "period", required = false, defaultValue = "MONTH") String period,
            @RequestHeader(value = "X-Firm-Id", required = false) Long firmIdHeader,
            @RequestParam(value = "firmId", required = false) Long firmIdParam,
            @RequestParam(value = "allFirms", required = false, defaultValue = "false") boolean allFirms,
            @RequestParam(value = "employeeId", required = false) Long employeeId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Long targetFirmId = allFirms ? null : resolveFirmId(firmIdHeader, firmIdParam);
        return ResponseEntity.ok(statisticsService.getBusinessStatistics(period, targetFirmId, employeeId, from, to));
    }

    @GetMapping("/storage")
    public ResponseEntity<Map<String, Object>> getStorageDiagnostics() {
        return ResponseEntity.ok(statisticsService.getStorageDiagnostics());
    }

    private Long resolveFirmId(Long firmIdHeader, Long firmIdParam) {
        Long authFirmId = TenantContext.getCurrentFirmId();
        if (authFirmId != null) {
            return authFirmId;
        }
        return firmIdHeader != null ? firmIdHeader : firmIdParam;
    }
}
