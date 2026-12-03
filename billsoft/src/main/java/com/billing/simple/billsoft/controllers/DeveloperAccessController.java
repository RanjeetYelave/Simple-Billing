package com.billing.simple.billsoft.controllers;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Localhost-only session gate for Settings -> Developer Access.
 * Unlocked state lives strictly in memory for the current application run
 * and automatically locks again after application restart.
 */
@RestController
@RequestMapping("/api/system/developer-access")
public class DeveloperAccessController {

    // SHA-256 of the Developer Access PIN (never returned or logged)
    private static final String DEVELOPER_PIN_HASH = "888df25ae35772424a560c7152a1de794440e0ea5cfee62828333a456a506e05";

    private final AtomicBoolean unlocked = new AtomicBoolean(false);

    public boolean isUnlocked() {
        return unlocked.get();
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus(HttpServletRequest request) {
        if (!isLoopback(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden: Localhost access only"));
        }
        return ResponseEntity.ok(Map.of("unlocked", unlocked.get()));
    }

    @PostMapping("/verify")
    public ResponseEntity<Map<String, Object>> verifyPin(@RequestBody(required = false) Map<String, String> payload,
                                                         HttpServletRequest request) {
        if (!isLoopback(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden: Localhost access only"));
        }
        String pin = payload != null ? payload.get("pin") : null;
        if (pin != null && constantTimeMatches(pin.trim())) {
            unlocked.set(true);
            return ResponseEntity.ok(Map.of("unlocked", true));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("unlocked", false, "error", "Invalid Developer Access PIN."));
    }

    @PostMapping("/lock")
    public ResponseEntity<Map<String, Object>> lock(HttpServletRequest request) {
        if (!isLoopback(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden: Localhost access only"));
        }
        unlocked.set(false);
        return ResponseEntity.ok(Map.of("unlocked", false));
    }

    private boolean constantTimeMatches(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] inputHash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            byte[] expectedHash = hexToBytes(DEVELOPER_PIN_HASH);
            return MessageDigest.isEqual(inputHash, expectedHash);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isLoopback(HttpServletRequest request) {
        if (request == null) return false;
        String addr = request.getRemoteAddr();
        return "127.0.0.1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "::1".equals(addr);
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4) + Character.digit(hex.charAt(i + 1), 16));
        }
        return out;
    }
}
