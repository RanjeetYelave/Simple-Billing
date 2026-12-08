package com.billing.simple.billsoft.support;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Customer-facing Support Centre endpoints, accessible both inside the app
 * and from the lock screen without unlocking or exposing business data.
 */
@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportPackageService supportPackageService;

    public SupportController(SupportPackageService supportPackageService) {
        this.supportPackageService = supportPackageService;
    }

    @GetMapping("/context")
    public ResponseEntity<Map<String, Object>> getContext() {
        return ResponseEntity.ok(supportPackageService.getSupportContext());
    }

    @PostMapping("/package")
    public ResponseEntity<?> generatePackage(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null || !Boolean.TRUE.equals(body.get("consent"))) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Explicit customer consent is required before generating the support package."));
        }
        String issueCategory = body.get("issueCategory") != null ? String.valueOf(body.get("issueCategory")) : "";
        String issueDescription = body.get("issueDescription") != null ? String.valueOf(body.get("issueDescription")) : "";
        if (issueCategory.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Please select an issue category."));
        }

        try {
            SupportPackageService.GeneratedSupportPackage pkg =
                    supportPackageService.generatePackage(issueCategory, issueDescription);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(new MediaType("text", "plain", StandardCharsets.UTF_8));
            headers.setContentDisposition(ContentDisposition.attachment().filename(pkg.filename()).build());
            headers.add("X-Support-Filename", pkg.filename());
            headers.add("X-Support-Machine-Id", pkg.machineId());
            headers.add("X-Support-License-Id", pkg.licenseId());
            headers.add("X-Support-Package-Id", pkg.packageId());
            headers.setContentLength(pkg.contentBytes().length);
            return new ResponseEntity<>(pkg.contentBytes(), headers, HttpStatus.OK);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                    "success", false,
                    "error", "Could not generate support package: " + e.getMessage()));
        }
    }
}
