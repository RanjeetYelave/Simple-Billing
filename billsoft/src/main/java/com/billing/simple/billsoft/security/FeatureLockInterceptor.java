package com.billing.simple.billsoft.security;

import com.billing.simple.billsoft.controllers.FeatureLockController;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class FeatureLockInterceptor implements HandlerInterceptor {

    private final AppConfigRepository appConfigRepo;
    private final FirmDetailsRepository firmDetailsRepo;

    public FeatureLockInterceptor(AppConfigRepository appConfigRepo, FirmDetailsRepository firmDetailsRepo) {
        this.appConfigRepo = appConfigRepo;
        this.firmDetailsRepo = firmDetailsRepo;
    }

    private String getConfig(String key, String def) {
        return appConfigRepo.findById(key).map(AppConfig::getConfigValue).orElse(def);
    }

    private String resolveFeatureForUri(String uri) {
        if (uri == null) return null;
        if (uri.startsWith("/api/employees")) return "hr";
        if (uri.startsWith("/api/notifications")) return "inbox";
        if (uri.startsWith("/api/invoices")) return "invoices";
        if (uri.startsWith("/api/firm")) return "firm";
        return null;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        String feature = resolveFeatureForUri(uri);
        if (feature == null) {
            return true;
        }

        // Bootstrap exception: allow GET /api/firm when no firm exists yet
        if ("firm".equals(feature) && "GET".equalsIgnoreCase(request.getMethod()) && firmDetailsRepo.count() == 0) {
            return true;
        }

        String setupState = appConfigRepo.findById(FeatureLockController.KEY_SETUP_STATE)
                .map(AppConfig::getConfigValue)
                .orElse(null);

        // If security_setup_state has not been initialized (e.g. legacy/test context), do not block
        if (setupState == null || setupState.isBlank()) {
            return true;
        }

        if (!"COMPLETE".equals(setupState)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"FEATURE_LOCK_SETUP_REQUIRED\",\"setupState\":\"" + setupState + "\"}");
            return false;
        }

        boolean enabled = Boolean.parseBoolean(getConfig(FeatureLockController.KEY_ENABLED, "true"));
        if (!enabled) {
            return true;
        }

        String featuresRaw = getConfig(FeatureLockController.KEY_FEATURES, "hr");
        Set<String> lockedFeatures = Arrays.stream(featuresRaw.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        lockedFeatures.add("hr"); // HR is always mandatory

        if (!lockedFeatures.contains(feature)) {
            return true;
        }

        String token = request.getHeader("X-Feature-Lock-Token");
        if (token == null || token.isBlank()) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"FEATURE_LOCK_REQUIRED\",\"feature\":\"" + feature + "\"}");
            return false;
        }

        String sessionKey = FeatureLockController.SESSION_PREFIX + token.trim();
        String expiryStr = appConfigRepo.findById(sessionKey).map(AppConfig::getConfigValue).orElse(null);
        if (expiryStr == null) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"FEATURE_LOCK_EXPIRED\",\"feature\":\"" + feature + "\"}");
            return false;
        }

        try {
            if (LocalDateTime.parse(expiryStr).isBefore(LocalDateTime.now())) {
                appConfigRepo.deleteById(sessionKey);
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"FEATURE_LOCK_EXPIRED\",\"feature\":\"" + feature + "\"}");
                return false;
            }
        } catch (Exception e) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"FEATURE_LOCK_EXPIRED\",\"feature\":\"" + feature + "\"}");
            return false;
        }

        return true;
    }
}
