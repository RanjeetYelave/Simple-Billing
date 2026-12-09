package com.billing.simple.billsoft.support;

import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.entities.AppConfig;
import com.billing.simple.billsoft.entities.EmployeeDocument;
import com.billing.simple.billsoft.licensing.LicenseCoordinator;
import com.billing.simple.billsoft.licensing.MachineIdentity;
import com.billing.simple.billsoft.service.BackupService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/**
 * Generates an encrypted, compressed, self-contained Support & Full Recovery Package
 * (<MACHINE_ID>.txt) containing a consistent point-in-time snapshot of business data
 * and documents, excluding all authentication credentials and security secrets.
 */
@Service
public class SupportPackageService {

    public static final String FORMAT_VERSION = "1.0";
    public static final String PACKAGE_TYPE = "RUPEECRM_SUPPORT_RECOVERY_PACKAGE";
    public static final String DEFAULT_SUPPORT_KEY_ID = "support-rsa-oaep-v1";
    private static final String DEFAULT_SUPPORT_PUBLIC_KEY_X509_B64 =
            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA3oqguVd1uPEwCC/5ygDN"
                    + "C4Zd9Mk7AuWRo/muzotx7RcB3V5pRU2HhI4wgzEqiqUrWbSYqCarkqLUV+3pUGVN"
                    + "FTtCSG18NRsp9dP+dP5SRu4sXmHSHW2ltHNDE4PwHCtywS6FLO25HHv3S3kS0Jdk"
                    + "f1zTlWRBuIv/BiSt7ZwA503v882TxnS2tFSCd5Irg+Mfa/kmy27lay5tvCT41yTr"
                    + "ICvGgtijFZDR7I46+bcfyseZaAPWdS1xdKcBRhAwr1ZwcR4rrsCGSLjcwmPGlwEq"
                    + "CdhkhG49nNhuY2Filjn3WwYKNpntHeV/UujNm36UDGoFexG8wsVg3qeAnN2wN9xt"
                    + "LQIDAQAB";

    private final BackupService backupService;
    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired(required = false)
    private LicenseCoordinator licenseCoordinator;

    @Autowired(required = false)
    private MachineIdentity machineIdentity;

    @Value("${app.version:unknown}")
    private String appVersion;

    private String publicKeyOverrideX509B64;
    private String keyIdOverride;

    public SupportPackageService(BackupService backupService, ObjectMapper objectMapper) {
        this.backupService = backupService;
        this.objectMapper = objectMapper;
    }

    public void setPublicKeyForTest(String keyId, String x509Base64) {
        this.keyIdOverride = keyId;
        this.publicKeyOverrideX509B64 = x509Base64;
    }

    public Map<String, Object> getSupportContext() {
        String mid = resolveMachineId();
        String licId = resolveLicenseId();
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("machineId", mid);
        ctx.put("licenseId", licId);
        ctx.put("appVersion", appVersion != null ? appVersion : "unknown");
        ctx.put("osName", System.getProperty("os.name", "unknown"));
        ctx.put("osArch", System.getProperty("os.arch", "unknown"));
        ctx.put("filename", mid + ".txt");
        return ctx;
    }

    @Transactional(readOnly = true)
    public GeneratedSupportPackage generatePackage(String issueCategory, String issueDescription) throws Exception {
        String machineId = resolveMachineId();
        if (machineId == null || machineId.isBlank()) {
            throw new IllegalStateException("Installation Machine ID is unavailable.");
        }
        String licenseId = resolveLicenseId();

        BackupDTO backup = backupService.exportAllData();
        sanitizeBackupForSupport(backup);

        Map<String, Integer> recordCounts = computeRecordCounts(backup);
        long documentBytes = computeDocumentBytes(backup);

        String generatedAt = Instant.now().toString();
        String packageId = UUID.randomUUID().toString();

        Map<String, Object> innerPayload = new LinkedHashMap<>();
        innerPayload.put("formatVersion", FORMAT_VERSION);
        innerPayload.put("packageId", packageId);
        innerPayload.put("machineId", machineId);
        innerPayload.put("licenseId", licenseId);
        innerPayload.put("generatedAt", generatedAt);
        innerPayload.put("appVersion", appVersion != null ? appVersion : "unknown");
        innerPayload.put("osName", System.getProperty("os.name", "unknown"));
        innerPayload.put("osVersion", System.getProperty("os.version", ""));
        innerPayload.put("osArch", System.getProperty("os.arch", "unknown"));
        innerPayload.put("issueCategory", issueCategory != null ? issueCategory.trim() : "General Support");
        innerPayload.put("issueDescription", issueDescription != null ? issueDescription.trim() : "");
        innerPayload.put("recordCounts", recordCounts);
        innerPayload.put("documentStats", Map.of(
                "count", backup.getEmployeeDocuments() != null ? backup.getEmployeeDocuments().size() : 0,
                "totalBytes", documentBytes
        ));
        innerPayload.put("backup", backup);

        byte[] jsonBytes = objectMapper.writeValueAsBytes(innerPayload);
        byte[] compressedBytes = gzip(jsonBytes);
        String compressedSha256 = sha256Hex(compressedBytes);

        // Hybrid encryption: AES-256-GCM + RSA-OAEP-256 key wrap
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256, secureRandom);
        SecretKey aesKey = kg.generateKey();

        byte[] iv = new byte[12];
        secureRandom.nextBytes(iv);

        String aadString = String.join("|", FORMAT_VERSION, packageId, machineId, licenseId, generatedAt);
        Cipher aesCipher = Cipher.getInstance("AES/GCM/NoPadding");
        aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
        aesCipher.updateAAD(aadString.getBytes(StandardCharsets.UTF_8));
        byte[] ciphertext = aesCipher.doFinal(compressedBytes);

        String activeKeyId = (keyIdOverride != null && !keyIdOverride.isBlank()) ? keyIdOverride : DEFAULT_SUPPORT_KEY_ID;
        String activePubB64 = (publicKeyOverrideX509B64 != null && !publicKeyOverrideX509B64.isBlank())
                ? publicKeyOverrideX509B64
                : DEFAULT_SUPPORT_PUBLIC_KEY_X509_B64;

        PublicKey pubKey = KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(activePubB64)));
        Cipher rsaCipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsaCipher.init(Cipher.WRAP_MODE, pubKey);
        byte[] wrappedKey = rsaCipher.wrap(aesKey);

        Map<String, Object> encryptionHeader = new LinkedHashMap<>();
        encryptionHeader.put("keyWrapAlgorithm", "RSA-OAEP-256");
        encryptionHeader.put("cipherAlgorithm", "AES-256-GCM");
        encryptionHeader.put("ivBase64", Base64.getEncoder().encodeToString(iv));
        encryptionHeader.put("wrappedKeyBase64", Base64.getEncoder().encodeToString(wrappedKey));
        encryptionHeader.put("aad", aadString);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("formatVersion", FORMAT_VERSION);
        envelope.put("packageType", PACKAGE_TYPE);
        envelope.put("packageId", packageId);
        envelope.put("keyId", activeKeyId);
        envelope.put("machineId", machineId);
        envelope.put("licenseId", licenseId);
        envelope.put("generatedAt", generatedAt);
        envelope.put("appVersion", appVersion != null ? appVersion : "unknown");
        envelope.put("osName", System.getProperty("os.name", "unknown"));
        envelope.put("osArch", System.getProperty("os.arch", "unknown"));
        envelope.put("compression", "GZIP");
        envelope.put("encryption", encryptionHeader);
        envelope.put("counts", recordCounts);
        envelope.put("documentCount", backup.getEmployeeDocuments() != null ? backup.getEmployeeDocuments().size() : 0);
        envelope.put("documentBytes", documentBytes);
        envelope.put("payloadSha256", compressedSha256);
        envelope.put("ciphertextBase64", Base64.getEncoder().encodeToString(ciphertext));

        byte[] txtBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(envelope);
        String filename = sanitizeFilename(machineId) + ".txt";
        return new GeneratedSupportPackage(filename, machineId, licenseId, packageId, generatedAt, txtBytes);
    }

    private void sanitizeBackupForSupport(BackupDTO backup) {
        if (backup == null || backup.getAppConfigs() == null) return;
        List<AppConfig> safeConfigs = backup.getAppConfigs().stream()
                .filter(Objects::nonNull)
                .filter(c -> !isExcludedSupportConfigKey(c.getConfigKey()))
                .collect(Collectors.toList());
        backup.setAppConfigs(safeConfigs);
    }

    public static boolean isExcludedSupportConfigKey(String key) {
        if (key == null) return true;
        if (BackupService.isSensitiveConfigKey(key)) return true;
        String u = key.trim().toUpperCase(Locale.ROOT);
        return u.contains("TOKEN")
                || u.contains("SECRET")
                || u.contains("PRIVATE")
                || u.contains("PASSWORD")
                || u.contains("PIN")
                || u.contains("OTP")
                || u.contains("LICENSE")
                || u.contains("LICENCE")
                || u.startsWith("SESSION_")
                || u.startsWith("TELEGRAM_");
    }

    private Map<String, Integer> computeRecordCounts(BackupDTO b) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("firms", b.getAllFirms() != null ? b.getAllFirms().size() : 0);
        counts.put("customers", b.getCustomers() != null ? b.getCustomers().size() : 0);
        counts.put("parties", b.getParties() != null ? b.getParties().size() : 0);
        counts.put("products", b.getProducts() != null ? b.getProducts().size() : 0);
        counts.put("stockMovements", b.getStockMovements() != null ? b.getStockMovements().size() : 0);
        counts.put("invoices", b.getInvoices() != null ? b.getInvoices().size() : 0);
        counts.put("invoicePayments", b.getInvoicePayments() != null ? b.getInvoicePayments().size() : 0);
        counts.put("partyPayments", b.getPartyPayments() != null ? b.getPartyPayments().size() : 0);
        counts.put("purchaseOrders", b.getPurchaseOrders() != null ? b.getPurchaseOrders().size() : 0);
        counts.put("purchaseOrderReceipts", b.getPurchaseOrderReceipts() != null ? b.getPurchaseOrderReceipts().size() : 0);
        counts.put("plannerAccounts", b.getPlannerAccounts() != null ? b.getPlannerAccounts().size() : 0);
        counts.put("plannerTransactions", b.getPlannerTransactions() != null ? b.getPlannerTransactions().size() : 0);
        counts.put("salesReturns", b.getSalesReturns() != null ? b.getSalesReturns().size() : 0);
        counts.put("employees", b.getEmployees() != null ? b.getEmployees().size() : 0);
        counts.put("employeeDocuments", b.getEmployeeDocuments() != null ? b.getEmployeeDocuments().size() : 0);
        counts.put("appConfigs", b.getAppConfigs() != null ? b.getAppConfigs().size() : 0);
        return counts;
    }

    private long computeDocumentBytes(BackupDTO b) {
        if (b.getEmployeeDocuments() == null) return 0L;
        long total = 0L;
        for (EmployeeDocument doc : b.getEmployeeDocuments()) {
            if (doc != null && doc.getDataBase64() != null) {
                total += (long) (doc.getDataBase64().length() * 3L / 4L);
            }
        }
        return total;
    }

    private String resolveMachineId() {
        if (licenseCoordinator != null && licenseCoordinator.getMachineId() != null
                && !licenseCoordinator.getMachineId().isBlank()) {
            return licenseCoordinator.getMachineId().trim();
        }
        try {
            if (machineIdentity != null) {
                String mid = machineIdentity.getMachineId();
                if (mid != null && !mid.isBlank()) {
                    return mid.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return "UNKNOWN-MID";
    }

    private String resolveLicenseId() {
        if (licenseCoordinator != null && licenseCoordinator.getLicenseId() != null
                && !licenseCoordinator.getLicenseId().isBlank()) {
            return licenseCoordinator.getLicenseId().trim();
        }
        return "UNLICENSED";
    }

    private static String sanitizeFilename(String mid) {
        return mid.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static byte[] gzip(byte[] raw) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
            gzos.write(raw);
        }
        return baos.toByteArray();
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        byte[] dig = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(dig.length * 2);
        for (byte b : dig) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public record GeneratedSupportPackage(
            String filename,
            String machineId,
            String licenseId,
            String packageId,
            String generatedAt,
            byte[] contentBytes
    ) {}
}
