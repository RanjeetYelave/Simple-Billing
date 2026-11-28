package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.dto.BackupDTO;
import com.billing.simple.billsoft.repo.AppConfigRepository;
import com.billing.simple.billsoft.repo.FirmDetailsRepository;
import com.billing.simple.billsoft.telegram.entities.TelegramAuthorizedUser;
import com.billing.simple.billsoft.telegram.repo.TelegramAuthorizedUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("Telegram Backup Authorization and Security Restoration Test")
public class TelegramBackupAuthorizationRestoreTest {

    @Mock
    private TelegramAuthorizedUserRepository telegramUserRepo;

    @Mock
    private AppConfigRepository appConfigRepo;

    @Mock
    private FirmDetailsRepository firmDetailsRepo;

    @Mock
    private BackupValidationService backupValidationService;

    @InjectMocks
    private BackupService backupService;

    @BeforeEach
    void setUp() {
        backupService.setTelegramUserRepo(telegramUserRepo);
    }

    @Test
    @DisplayName("Locally REVOKED Telegram account remains REVOKED when restoring backup with AUTHORIZED status")
    void testLocallyRevokedAccountRemainsRevoked() {
        TelegramAuthorizedUser localRevoked = new TelegramAuthorizedUser();
        localRevoked.setUserId(111222L);
        localRevoked.setUsername("operator_revoked");
        localRevoked.setStatus("REVOKED");
        when(telegramUserRepo.findById(111222L)).thenReturn(Optional.of(localRevoked));

        BackupDTO backup = new BackupDTO();
        backup.setMetadata(new HashMap<>(Map.of("version", "2.0", "type", "FULL_SYSTEM_BACKUP")));
        TelegramAuthorizedUser backupUser = new TelegramAuthorizedUser();
        backupUser.setUserId(111222L);
        backupUser.setUsername("operator_revoked");
        backupUser.setStatus("AUTHORIZED");
        backup.setTelegramAuthorizedUsers(Collections.singletonList(backupUser));

        backupService.importData(backup, 1L, true);

        verify(telegramUserRepo, atLeastOnce()).save(argThat(saved -> 
            saved.getUserId().equals(111222L) && "REVOKED".equalsIgnoreCase(saved.getStatus())
        ));
    }

    @Test
    @DisplayName("Previously unknown account from an old backup must NOT become AUTHORIZED automatically")
    void testUnknownAccountInBackupCannotGainAuthorizedAccess() {
        when(telegramUserRepo.findById(333444L)).thenReturn(Optional.empty());

        BackupDTO backup = new BackupDTO();
        backup.setMetadata(new HashMap<>(Map.of("version", "2.0", "type", "FULL_SYSTEM_BACKUP")));
        TelegramAuthorizedUser unknownBackupUser = new TelegramAuthorizedUser();
        unknownBackupUser.setUserId(333444L);
        unknownBackupUser.setUsername("untrusted_restored_user");
        unknownBackupUser.setStatus("AUTHORIZED");
        backup.setTelegramAuthorizedUsers(Collections.singletonList(unknownBackupUser));

        backupService.importData(backup, 1L, true);

        // Verify the account is saved as REVOKED (not AUTHORIZED) so it requires explicit owner authorization
        verify(telegramUserRepo, atLeastOnce()).save(argThat(saved ->
            saved.getUserId().equals(333444L) && !"AUTHORIZED".equalsIgnoreCase(saved.getStatus())
        ));
    }
}
