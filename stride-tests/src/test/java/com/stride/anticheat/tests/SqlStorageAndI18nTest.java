package com.stride.anticheat.tests;

import com.stride.anticheat.core.i18n.MessageService;
import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.violations.ViolationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SqlStorageAndI18nTest {
    @TempDir
    Path tempDir;

    @Test
    void testSqliteStoragePersistenceAndPagination() {
        var dbCfg = new StrideSettingsSnapshot.DatabaseConfig(
                StrideSettingsSnapshot.StorageBackend.SQLITE,
                "test-stride.db",
                "127.0.0.1", 3306, "stride", "stride", "", 2
        );
        UUID playerId = UUID.randomUUID();
        try (SqlStorageService storage = new SqlStorageService(tempDir, dbCfg)) {
            storage.saveViolationSync(new ViolationRecord(
                    0L, 1000L, "lobby-1", playerId, "Cheater", "world", "badpackets", "badpackets.invalid_pitch", 2.0, 120L, "pitch=95"
            ));
            storage.saveViolationSync(new ViolationRecord(
                    0L, 2000L, "lobby-1", playerId, "Cheater", "world", "badpackets", "badpackets.nan_position", 3.0, 125L, "NaN y"
            ));

            List<ViolationRecord> page1 = storage.queryViolationsSync(playerId, 1, 0);
            assertEquals(1, page1.size());
            assertEquals("badpackets.nan_position", page1.getFirst().checkId());

            List<ViolationRecord> page2 = storage.queryViolationsSync(playerId, 1, 1);
            assertEquals(1, page2.size());
            assertEquals("badpackets.invalid_pitch", page2.getFirst().checkId());

            storage.saveAuditEntrySync("lobby-1", new SettingsAuditEntry(
                    2L, 3000L, "Admin", "COMMAND", "module.antixray", null, "true", "false", StrideSettingsSnapshot.defaults()
            ));
        }
    }

    @Test
    void testRussianAndEnglishLocalization() {
        MessageService messages = new MessageService(tempDir);
        messages.load("ru");
        String ru = messages.format("toggle-success", Map.of("target", "movement", "value", "off", "revision", "4"));
        assertTrue(ru.contains("movement"));
        assertTrue(ru.contains("off"));

        messages.load("en");
        String en = messages.format("toggle-success", Map.of("target", "movement", "value", "off", "revision", "4"));
        assertTrue(en.contains("Updated"));
    }
}
