package com.billing.simple.billsoft.config;

import com.billing.simple.billsoft.licensing.LicenseAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Centralised backend licence enforcement filter.
 * Blocks all protected business API routes with HTTP 403 when licence/trial access
 * is not permitted, while preserving strictly scoped support, recovery, auth,
 * health, licensing, and read-only backup export endpoints.
 */
@Component
@Order(2)
public class LicenseEnforcementFilter implements Filter {

    private static final Set<String> EXACT_EXEMPT_URIS = Set.of(
            "/api/auth/status",
            "/api/auth/login",
            "/api/auth/logout",
            "/api/auth/verify",
            "/api/auth/recovery-info",
            "/api/auth/sync-status",
            "/api/auth/sync-refresh",
            "/api/system/version-info",
            "/api/system/runtime-identity",
            "/api/system/support-context",
            "/api/system/update-status",
            "/api/system/release-notes",
            "/api/system/update-diagnostics",
            "/api/system/update-progress-ticket",
            "/api/system/update-progress",
            "/api/system/check-update-complete",
            "/api/system/apply-update",
            "/api/system/install-update",
            "/api/system/pause-update",
            "/api/system/resume-update",
            "/api/system/retry-update",
            "/api/system/cancel-update",
            "/api/system/heartbeat",
            "/api/system/shutdown",
            "/api/shutdown",
            "/api/backup/export",
            "/api/backup/export/all",
            "/api/backup/auto/status",
            "/api/backup/auto/download"
    );

    private final LicenseAccessService licenseAccessService;
    private final ObjectMapper mapper = new ObjectMapper();

    public LicenseEnforcementFilter(LicenseAccessService licenseAccessService) {
        this.licenseAccessService = licenseAccessService;
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) res;

        String uri = request.getRequestURI();
        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || !uri.startsWith("/api/") || isExempt(uri)) {
            chain.doFilter(req, res);
            return;
        }

        LicenseAccessService.LicenseAccessResult access = licenseAccessService.evaluate();
        if (access.businessAccessPermitted()) {
            chain.doFilter(req, res);
            return;
        }

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", access.customerMessage());
        body.put("message", access.customerMessage());
        body.put("reasonCode", access.reasonCode());
        body.put("accessState", access.accessState().name());
        body.put("licenseStatus", access.licenseStatus());
        body.put("actionHint", access.actionHint());
        body.put("businessAccessPermitted", false);
        body.put("supportAccessPermitted", access.supportAccessPermitted());
        body.put("recoveryAccessPermitted", access.recoveryAccessPermitted());
        body.put("supportEmail", "rupeecrm@gmail.com");
        body.put("supportWhatsapp", "https://wa.me/918806390220");

        response.getWriter().write(mapper.writeValueAsString(body));
    }

    private boolean isExempt(String uri) {
        if (EXACT_EXEMPT_URIS.contains(uri)) {
            return true;
        }
        return uri.startsWith("/api/licensing/")
                || uri.equals("/api/licensing")
                || uri.startsWith("/api/license/")
                || uri.equals("/api/license")
                || uri.startsWith("/api/health")
                || uri.startsWith("/api/recovery/")
                || uri.startsWith("/api/scheduler/git-checks")
                || uri.startsWith("/api/announcements")
                || uri.startsWith("/api/diagnostics/");
    }
}
