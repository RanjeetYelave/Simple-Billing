package com.billing.simple.billsoft.config;

import com.billing.simple.billsoft.activity.ActivityContext;
import com.billing.simple.billsoft.activity.ActivityEvent;
import com.billing.simple.billsoft.activity.ActivityRecorderService;
import com.billing.simple.billsoft.activity.ActivitySanitizer;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;

@ControllerAdvice
public class GlobalExceptionHandler {

    @Autowired(required = false)
    private ActivityRecorderService activityRecorder;

    private void recordException(Throwable exc, HttpStatus status) {
        if (activityRecorder == null || exc == null) return;
        try {
            ActivityEvent evt = new ActivityEvent();
            evt.setEventId(ActivityContext.newEventId());
            evt.setTraceId(ActivityContext.currentTraceId());
            evt.setParentEventId(ActivityContext.currentParentEventId());
            evt.setSource("BACKEND");
            evt.setCategory("EXCEPTION");
            evt.setComponent("GlobalExceptionHandler");
            evt.setOperation(exc.getClass().getSimpleName());
            evt.setStatus(status.is5xxServerError() ? "FAILURE" : "WARNING");
            evt.setHttpStatus(status.value());
            evt.setExceptionClass(exc.getClass().getName());
            evt.setErrorMessage(ActivitySanitizer.sanitizeText(exc.getMessage()));
            Throwable root = exc;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            if (root != exc) {
                evt.setRootCause(root.getClass().getName() + ": " + ActivitySanitizer.sanitizeText(root.getMessage()));
            }
            StringWriter sw = new StringWriter();
            exc.printStackTrace(new PrintWriter(sw));
            evt.setStackTrace(ActivitySanitizer.truncateAndSanitizeStack(sw.toString()));
            activityRecorder.record(evt);
        } catch (Throwable ignored) {
        }
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> handleMaxSizeException(MaxUploadSizeExceededException exc) {
        Map<String, String> response = new HashMap<>();
        response.put("error", "The uploaded file exceeds the allowed maximum size limit (100MB).");
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(response);
    }

    @ExceptionHandler(com.billing.simple.billsoft.exception.InsufficientStockException.class)
    public ResponseEntity<Map<String, Object>> handleInsufficientStockException(com.billing.simple.billsoft.exception.InsufficientStockException exc) {
        recordException(exc, HttpStatus.BAD_REQUEST);
        Map<String, Object> response = new HashMap<>();
        response.put("error", exc.getMessage());
        if (exc.getProductId() != null) response.put("productId", exc.getProductId());
        if (exc.getProductName() != null) response.put("productName", exc.getProductName());
        if (exc.getAvailableStock() != null) response.put("availableStock", exc.getAvailableStock());
        if (exc.getRequestedQuantity() != null) response.put("requestedQuantity", exc.getRequestedQuantity());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(TenantSecurityException.class)
    public ResponseEntity<Map<String, String>> handleTenantSecurityException(TenantSecurityException exc) {
        Map<String, String> response = new HashMap<>();
        response.put("error", exc.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(com.billing.simple.billsoft.security.AdminAuthorizationException.class)
    public ResponseEntity<Map<String, String>> handleAdminAuthorizationException(com.billing.simple.billsoft.security.AdminAuthorizationException exc) {
        Map<String, String> response = new HashMap<>();
        response.put("error", exc.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(response);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgumentException(IllegalArgumentException exc) {
        recordException(exc, HttpStatus.BAD_REQUEST);
        Map<String, String> response = new HashMap<>();
        response.put("error", exc.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> handleIllegalStateException(IllegalStateException exc) {
        recordException(exc, HttpStatus.BAD_REQUEST);
        Map<String, String> response = new HashMap<>();
        response.put("error", exc.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler({
            org.springframework.orm.ObjectOptimisticLockingFailureException.class,
            jakarta.persistence.OptimisticLockException.class
    })
    public ResponseEntity<Map<String, String>> handleOptimisticLockException(Exception exc) {
        Map<String, String> response = new HashMap<>();
        response.put("error", "Record was modified by another operation. Please reload and try again.");
        return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
    }

    @ExceptionHandler(com.billing.simple.billsoft.exception.RestoreConflictException.class)
    public ResponseEntity<Map<String, Object>> handleRestoreConflictException(
            com.billing.simple.billsoft.exception.RestoreConflictException exc) {
        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("status", "conflict");
        response.put("error", exc.getMessage());
        if (exc.getEntityType() != null) response.put("entityType", exc.getEntityType());
        if (exc.getConflictKey() != null) response.put("conflictKey", exc.getConflictKey());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleDataIntegrityViolation(
            org.springframework.dao.DataIntegrityViolationException exc) {
        recordException(exc, HttpStatus.CONFLICT);
        Map<String, String> response = new HashMap<>();
        response.put("error", "Database constraint violation: duplicate record or conflicting counterparty link already exists");
        return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, String>> handleMethodArgumentTypeMismatch(
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException exc) {
        recordException(exc, HttpStatus.BAD_REQUEST);
        Map<String, String> response = new HashMap<>();
        String name = exc.getName();
        Object value = exc.getValue();
        response.put("error", "Invalid value '" + value + "' for parameter '" + name + "'");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }
}

