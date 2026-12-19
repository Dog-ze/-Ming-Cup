package com.example.backend.migration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class AiChatSettlementMigrationTest {

    @Test
    void v11StaysByteEquivalentToTheAlreadyBuiltMigration() throws IOException, NoSuchAlgorithmException {
        String migration = readResource("db/migration/V11__add_ai_chat_request.sql")
                .replace("\r\n", "\n");

        assertThat(migration).doesNotContain("delivery_done_at");
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(migration.getBytes(StandardCharsets.UTF_8))))
                .as("已构建过的 V11 不允许原地修改，后续字段修复必须新增迁移")
                .isEqualTo("741109b92a4db5a497124d1e8c26b7f888dda93f9116360d97f11c24abe6e72b");
    }

    @Test
    void v12AddsTheDeliveryReceiptColumnWithoutRebuildingTheTable() throws IOException {
        String migration = readResource("db/migration/V12__add_ai_chat_delivery_done.sql")
                .replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);

        assertThat(migration).contains(
                "alter table ai_chat_request",
                "add column delivery_done_at datetime(3) null",
                "after delivery_started_at");
    }

    private String readResource(String path) throws IOException {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
