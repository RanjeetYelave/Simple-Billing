package com.billing.simple.billsoft.support;

import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.repo.*;
import com.billing.simple.billsoft.repositories.PartyRepository;
import com.billing.simple.billsoft.service.BackupArchiveService;
import com.billing.simple.billsoft.service.BackupService;
import com.billing.simple.billsoft.util.PasswordUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SupportPackageAndRecoveryIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private SupportPackageService supportPackageService;
    @Autowired private BackupArchiveService backupArchiveService;
    @Autowired private BackupService backupService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AppConfigRepository appConfigRepo;
    @Autowired private FirmDetailsRepository firmRepo;
    @Autowired private CustomerRepository customerRepo;
    @Autowired private PartyRepository partyRepo;
    @Autowired private ProductRepository productRepo;
    @Autowired private PlannerAccountRepository plannerAccountRepo;
    @Autowired private PlannerTransactionRepository plannerTxnRepo;
    @Autowired private EmployeeRepository employeeRepo;
    @Autowired private EmployeeDocumentRepository employeeDocRepo;

    @Test
    @SuppressWarnings("unchecked")
    void lockScreenSupportRequiresConsentExcludesSecretsAndProducesRestorableBackup() throws Exception {
        // Lock the app and seed sensitive config + Telegram token that must NEVER be exported
        appConfigRepo.save(new AppConfig("global_password", PasswordUtil.hashPassword("TopSecret99!")));
        appConfigRepo.save(new AppConfig("auth_enabled", "true"));
        appConfigRepo.save(new AppConfig("feature_lock_pin_hash", "pbkdf2:100000:salt:hash"));
        appConfigRepo.save(new AppConfig("telegram_bot_token", "123456:ABC-SECRET-BOT-TOKEN"));

        // Seed multi-firm business data + document bytes
        FirmDetails firm1 = new FirmDetails();
        firm1.setFirmName("Alpha Hardware");
        firm1.setGstin("27AAAAA1111A1Z5");
        firm1 = firmRepo.save(firm1);

        FirmDetails firm2 = new FirmDetails();
        firm2.setFirmName("Beta Plumbing");
        firm2 = firmRepo.save(firm2);

        Customer cust = new Customer();
        cust.setFirmId(firm1.getId());
        cust.setName("Vikram Builders");
        cust.setPhone("9876543210");
        customerRepo.save(cust);

        Party party = new Party();
        party.setFirmId(firm1.getId());
        party.setName("National Steel Suppliers");
        partyRepo.save(party);

        Product prod = new Product();
        prod.setFirmId(firm1.getId());
        prod.setName("Brass Valve 1-inch");
        prod.setPrice(new BigDecimal("450.00"));
        prod.setStockQuantity(new BigDecimal("25"));
        productRepo.save(prod);

        PlannerAccount acc = plannerAccountRepo.save(PlannerAccount.builder()
                .firmId(firm1.getId()).name("Cash").accountType("CASH")
                .openingBalance(new BigDecimal("5000.00")).calculatedBalance(new BigDecimal("5000.00")).build());
        PlannerTransaction txn = PlannerTransaction.builder()
                .firmId(firm1.getId()).type("EXPENSE").title("Transport")
                .amount(new BigDecimal("1200.00")).transactionDate(LocalDate.now())
                .accountId(acc.getId()).build();
        plannerTxnRepo.save(txn);

        Employee emp = new Employee();
        emp.setFirmId(firm1.getId());
        emp.setName("Suresh Kumar");
        emp = employeeRepo.save(emp);

        EmployeeDocument doc = new EmployeeDocument();
        doc.setEmployee(emp);
        doc.setType("AADHAR");
        doc.setFileName("aadhaar_scan.txt");
        doc.setDataBase64(Base64.getEncoder().encodeToString("ACTUAL-DOCUMENT-CONTENT-123".getBytes(StandardCharsets.UTF_8)));
        employeeDocRepo.save(doc);

        // 1. Lock-screen context endpoint works without auth & exposes no business data
        String ctxJson = mockMvc.perform(get("/api/support/context"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertFalse(ctxJson.contains("Alpha Hardware"));
        assertFalse(ctxJson.contains("Vikram Builders"));
        assertFalse(ctxJson.contains("TopSecret99!"));

        // 2. Consent enforcement: rejected without explicit consent=true
        mockMvc.perform(post("/api/support/package")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"consent\":false,\"issueCategory\":\"Backup or data recovery\"}"))
                .andExpect(status().isBadRequest());

        // 3. Configure test RSA keypair for round-trip decryption verification
        KeyPair kp = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        supportPackageService.setPublicKeyForTest("test-support-v1",
                Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));

        MvcResult res = mockMvc.perform(post("/api/support/package")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"consent\":true,\"issueCategory\":\"Backup or data recovery\",\"issueDescription\":\"Need help restoring\"}"))
                .andExpect(status().isOk())
                .andReturn();

        String filename = res.getResponse().getHeader("X-Support-Filename");
        String mid = res.getResponse().getHeader("X-Support-Machine-Id");
        assertNotNull(filename);
        assertTrue(filename.endsWith(".txt"));
        assertEquals(mid + ".txt", filename);

        String txtBody = res.getResponse().getContentAsString();
        assertFalse(txtBody.contains("Alpha Hardware"), "Plaintext business data must not appear in encrypted .txt");
        assertFalse(txtBody.contains("TopSecret99!"));
        assertFalse(txtBody.contains("ABC-SECRET-BOT-TOKEN"));

        // 4. Decrypt using private key (simulating SMT Decrypt Payload)
        Map<String, Object> env = objectMapper.readValue(txtBody, Map.class);
        Map<String, Object> enc = (Map<String, Object>) env.get("encryption");

        Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        rsa.init(Cipher.UNWRAP_MODE, kp.getPrivate());
        SecretKey aesKey = (SecretKey) rsa.unwrap(
                Base64.getDecoder().decode((String) enc.get("wrappedKeyBase64")), "AES", Cipher.SECRET_KEY);

        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(128,
                Base64.getDecoder().decode((String) enc.get("ivBase64"))));
        aes.updateAAD(((String) enc.get("aad")).getBytes(StandardCharsets.UTF_8));
        byte[] compressed = aes.doFinal(Base64.getDecoder().decode((String) env.get("ciphertextBase64")));

        byte[] innerJson;
        try (GZIPInputStream gzis = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            innerJson = gzis.readAllBytes();
        }
        String innerStr = new String(innerJson, StandardCharsets.UTF_8);
        assertFalse(innerStr.contains("TopSecret99!"));
        assertFalse(innerStr.contains("pbkdf2:100000:salt:hash"));
        assertFalse(innerStr.contains("ABC-SECRET-BOT-TOKEN"));
        assertTrue(innerStr.contains("Alpha Hardware"));
        assertTrue(innerStr.contains("Beta Plumbing"));
        assertTrue(innerStr.contains("QUNUVUFMLURPQ1VNRU5ULUNPTlRFTlQtMTIz")); // Base64 of document bytes

        // 5. Build native RupeeCRM ZIP backup and verify it passes BackupArchiveService.extractAndValidateBackup
        Map<String, Object> innerMap = objectMapper.readValue(innerJson, Map.class);
        byte[] backupJsonBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(innerMap.get("backup"));
        byte[] dig = MessageDigest.getInstance("SHA-256").digest(backupJsonBytes);
        StringBuilder sha = new StringBuilder();
        for (byte b : dig) sha.append(String.format("%02x", b));
        Map<String, Object> manifest = Map.of(
                "formatVersion", "2.0",
                "archiveType", "RUPEECRM_FULL_BACKUP_ZIP",
                "backupJsonSha256", sha.toString(),
                "backupJsonSizeBytes", backupJsonBytes.length
        );
        ByteArrayOutputStream zipBaos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(zipBaos)) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(objectMapper.writeValueAsBytes(manifest));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("backup.json"));
            zos.write(backupJsonBytes);
            zos.closeEntry();
        }

        BackupDTO validatedDto = backupArchiveService.extractAndValidateBackup(
                new ByteArrayInputStream(zipBaos.toByteArray()), mid + "-restore-backup.zip");
        assertNotNull(validatedDto);
        assertTrue(validatedDto.getAllFirms().stream().anyMatch(f -> "Alpha Hardware".equals(f.getFirmName())));
        assertTrue(validatedDto.getAllFirms().stream().anyMatch(f -> "Beta Plumbing".equals(f.getFirmName())));
        assertEquals(1, validatedDto.getEmployeeDocuments().size());
        assertEquals("aadhaar_scan.txt", validatedDto.getEmployeeDocuments().get(0).getFileName());

        // 6. Verify native restore into clean firm state preserves firms, records, and document bytes
        Set<Long> firmIds = validatedDto.getAllFirms().stream()
                .filter(f -> "Alpha Hardware".equals(f.getFirmName()) || "Beta Plumbing".equals(f.getFirmName()))
                .map(FirmDetails::getId)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(2, firmIds.size());
        List<FirmDetails> restoredFirms = backupService.importSelectiveData(validatedDto, firmIds, "clone", null);
        assertEquals(2, restoredFirms.size());
        assertTrue(employeeDocRepo.findAll().stream()
                .anyMatch(d -> "aadhaar_scan.txt".equals(d.getFileName())
                        && "ACTUAL-DOCUMENT-CONTENT-123".equals(new String(Base64.getDecoder().decode(d.getDataBase64()), StandardCharsets.UTF_8))));
    }
}
