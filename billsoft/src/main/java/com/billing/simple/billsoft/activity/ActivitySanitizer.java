package com.billing.simple.billsoft.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Redacts credentials, secrets, licence keys, tokens, and binary payloads BEFORE persistence
 * and again during diagnostic export (defence-in-depth).
 */
public final class ActivitySanitizer {

    public static final int MAX_PAYLOAD_CHARS = 4096;
    public static final int MAX_STACK_TRACE_CHARS = 6144;
    private static final String REDACTED = "***REDACTED***";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "pwd", "pass", "pin", "otp", "secret", "token", "apikey", "api_key",
            "authorization", "auth", "cookie", "set-cookie", "x-auth-token", "x-employee-pin",
            "x-master-password", "x-diagnostic-key", "licensekey", "licencekey", "license_key",
            "licence_key", "pat", "githubpat", "github_pat", "privatekey", "private_key",
            "signingkey", "signing_key", "masterkey", "master_key", "masterpassword",
            "master_password", "diagnostickey", "clearancekey", "bottoken", "bot_token",
            "telegramtoken", "telegram_token", "cardnumber", "cvv", "upipin", "bankaccount",
            "accountnumber", "sessionid", "jsessionid", "credential", "credentials"
    );

    private static final Set<String> SAFE_HEADER_NAMES = Set.of(
            "content-type", "accept", "user-agent", "x-firm-id", "x-request-id", "origin", "referer"
    );

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)[a-zA-Z0-9._\\-]+");
    private static final Pattern JWT_PATTERN = Pattern.compile("\\beyJ[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]+\\b");
    private static final Pattern TELEGRAM_TOKEN_PATTERN = Pattern.compile("\\b\\d{7,12}:[A-Za-z0-9_•*-]{8,}\\b");
    private static final Pattern GITHUB_PAT_PATTERN = Pattern.compile("\\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{10,}\\b");
    private static final Pattern KV_SECRET_PATTERN = Pattern.compile(
            "(?i)(\"?)(password|pwd|secret|pin|otp|masterKey|masterPassword|diagnosticKey|clearanceKey|token|apiKey|authorization|licenseKey|licenceKey|botToken|pat|privateKey|signingKey)(\"?)\\s*[:=]\\s*\"?([^\"\\s,;}{&]+)\"?"
    );
    private static final Pattern CARD_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,16}\\b");
    private static final Pattern MASTER_KEY_PATTERN = Pattern.compile("(?i)Saidarshan\\*1");

    private ActivitySanitizer() {
    }

    public static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String lower = key.trim().toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEYS.contains(lower)) return true;
        return lower.contains("password") || lower.contains("secret") || lower.contains("token")
                || lower.contains("apikey") || lower.contains("api_key") || lower.contains("privatekey")
                || lower.contains("signingkey") || lower.contains("licensekey") || lower.contains("licencekey")
                || lower.endsWith("pin") || lower.endsWith("otp");
    }

    public static String sanitizeText(String text) {
        if (text == null || text.isEmpty()) return text;
        String clean = text;
        clean = MASTER_KEY_PATTERN.matcher(clean).replaceAll(REDACTED);
        clean = BEARER_PATTERN.matcher(clean).replaceAll("$1" + REDACTED);
        clean = JWT_PATTERN.matcher(clean).replaceAll(REDACTED);
        clean = TELEGRAM_TOKEN_PATTERN.matcher(clean).replaceAll(REDACTED);
        clean = GITHUB_PAT_PATTERN.matcher(clean).replaceAll(REDACTED);
        clean = KV_SECRET_PATTERN.matcher(clean).replaceAll("$1$2$3=" + REDACTED);
        clean = CARD_PATTERN.matcher(clean).replaceAll("***CARD_REDACTED***");
        return clean;
    }

    public static Map<String, String> sanitizeHeaders(Map<String, String> rawHeaders) {
        if (rawHeaders == null || rawHeaders.isEmpty()) return null;
        Map<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawHeaders.entrySet()) {
            if (entry.getKey() == null) continue;
            String lower = entry.getKey().toLowerCase(Locale.ROOT);
            if (SAFE_HEADER_NAMES.contains(lower)) {
                safe.put(entry.getKey(), sanitizeText(entry.getValue()));
            } else if (isSensitiveKey(lower)) {
                safe.put(entry.getKey(), REDACTED);
            }
        }
        return safe.isEmpty() ? null : safe;
    }

    public static boolean isPayloadCaptureAllowed(String endpoint, String contentType) {
        if (endpoint != null) {
            String lower = endpoint.toLowerCase(Locale.ROOT);
            if (lower.startsWith("/api/auth/")
                    || lower.startsWith("/api/system/developer-access")
                    || lower.startsWith("/api/backup/")
                    || lower.startsWith("/api/telegram/")
                    || lower.startsWith("/api/internal/telegram/")
                    || lower.startsWith("/api/licensing/activate")
                    || lower.contains("/pdf")
                    || lower.contains("/export")
                    || lower.contains("/upload")
                    || lower.contains("/restore")) {
                return false;
            }
        }
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("multipart/form-data")
                    || ct.contains("application/octet-stream")
                    || ct.contains("application/pdf")
                    || ct.contains("application/zip")
                    || ct.startsWith("image/")) {
                return false;
            }
        }
        return true;
    }

    public static SanitizedPayload sanitizePayload(String rawBody, String endpoint, String contentType) {
        if (rawBody == null || rawBody.isBlank()) {
            return new SanitizedPayload(null, false);
        }
        if (!isPayloadCaptureAllowed(endpoint, contentType)) {
            return new SanitizedPayload("[payload-omitted-by-security-policy]", false);
        }
        String trimmed = rawBody.trim();
        boolean truncated = false;
        if (trimmed.length() > MAX_PAYLOAD_CHARS) {
            trimmed = trimmed.substring(0, MAX_PAYLOAD_CHARS);
            truncated = true;
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                JsonNode root = MAPPER.readTree(trimmed);
                JsonNode redacted = redactJsonNode(root, 0);
                String serialized = MAPPER.writeValueAsString(redacted);
                if (serialized.length() > MAX_PAYLOAD_CHARS) {
                    return new SanitizedPayload(serialized.substring(0, MAX_PAYLOAD_CHARS) + "...[truncated]", true);
                }
                return new SanitizedPayload(MAPPER.convertValue(redacted, Object.class), truncated);
            } catch (Exception malformed) {
                return new SanitizedPayload("[malformed-json] " + sanitizeText(trimmed), truncated);
            }
        }
        return new SanitizedPayload(sanitizeText(trimmed), truncated);
    }

    public static ActivityEvent sanitizeEventCopy(ActivityEvent src) {
        if (src == null) return null;
        try {
            String json = MAPPER.writeValueAsString(src);
            JsonNode tree = MAPPER.readTree(json);
            JsonNode redacted = redactJsonNode(tree, 0);
            ActivityEvent copy = MAPPER.treeToValue(redacted, ActivityEvent.class);
            copy.setErrorMessage(sanitizeText(copy.getErrorMessage()));
            copy.setRootCause(sanitizeText(copy.getRootCause()));
            copy.setStackTrace(truncateAndSanitizeStack(copy.getStackTrace()));
            copy.setHeaders(sanitizeHeaders(copy.getHeaders()));
            return copy;
        } catch (Exception e) {
            return src;
        }
    }

    public static String truncateAndSanitizeStack(String stack) {
        if (stack == null) return null;
        String clean = sanitizeText(stack);
        if (clean.length() > MAX_STACK_TRACE_CHARS) {
            return clean.substring(0, MAX_STACK_TRACE_CHARS) + "\n...[stack-truncated]";
        }
        return clean;
    }

    private static JsonNode redactJsonNode(JsonNode node, int depth) {
        if (node == null || depth > 12) return TextNode.valueOf("[depth-limit]");
        if (node.isObject()) {
            ObjectNode out = MAPPER.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> f = fields.next();
                String key = f.getKey();
                if (isSensitiveKey(key)) {
                    out.put(key, REDACTED);
                } else {
                    out.set(key, redactJsonNode(f.getValue(), depth + 1));
                }
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode arr = MAPPER.createArrayNode();
            int count = 0;
            for (JsonNode item : node) {
                if (count++ >= 50) {
                    arr.add("...[array-truncated]");
                    break;
                }
                arr.add(redactJsonNode(item, depth + 1));
            }
            return arr;
        }
        if (node.isTextual()) {
            String text = sanitizeText(node.asText());
            if (text.length() > 1024) {
                text = text.substring(0, 1024) + "...[truncated]";
            }
            return TextNode.valueOf(text);
        }
        return node;
    }

    public record SanitizedPayload(Object payload, boolean truncated) {}
}
