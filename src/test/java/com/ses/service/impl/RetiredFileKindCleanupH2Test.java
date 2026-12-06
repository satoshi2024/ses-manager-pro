package com.ses.service.impl;

import com.ses.config.UploadProperties;
import com.ses.service.FileReferenceProvider;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C4: 機能の開放の署名の基盤を撤去した後に、署名の文書の metadata の行（{@code file_kind='FEATURE_SIGN_OFF'}）と実体だけが残る DB で、
 * 孤児の清掃が例外で止まらないことを、登録済みの全ての {@link FileReferenceProvider} と H2 で確かめる。有効な metadata の行のある実体は
 * 飛ばし（{@code FileSecurityMetadataReferenceProvider} が参照に数える）、行を論理削除した後は、猶予を過ぎたものから消える。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RetiredFileKindCleanupH2Test {

    private static final String OLD = "featuresignoff000000000000000011.pdf";
    private static final String RECENT = "featuresignoff000000000000000012.pdf";

    @Autowired
    private List<FileReferenceProvider> providers;
    @Autowired
    private TenantAwareBatchRunner batchRunner;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 撤去した種別のmetadataの行が残っても孤児の清掃は止まらず行のある実体を飛ばす(@TempDir Path root) throws Exception {
        Path published = Files.createDirectories(root.resolve("published"));
        Path quarantine = Files.createDirectories(root.resolve("quarantine"));
        for (String name : List.of(OLD, RECENT)) {
            jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status, "
                    + "deleted_flag) VALUES ('default', ?, 'FEATURE_SIGN_OFF', 'PUBLISHED', 'CLEAN', 0)", name);
        }
        Path old = write(published.resolve(OLD), 48);
        Path oldQuarantined = write(quarantine.resolve(OLD), 48);
        Path recent = write(published.resolve(RECENT), 1);
        UploadProperties properties = new UploadProperties();
        properties.setBasePath(root.toString());
        properties.setCleanupSafetyHours(24);

        assertThat(providers).extracting(provider -> provider.getClass().getSimpleName())
                .noneMatch(name -> name.startsWith("FeatureSignOff"));
        FileCleanupServiceImpl cleanup = new FileCleanupServiceImpl(properties, providers, batchRunner);

        assertThat(cleanup.cleanupOrphanFiles()).as("有効な行のある実体は飛ばす").isZero();
        assertThat(old).exists();
        assertThat(oldQuarantined).exists();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_file_security_metadata WHERE file_kind = 'FEATURE_SIGN_OFF' "
                + "AND deleted_flag = 0", Long.class)).as("行に触れない").isEqualTo(2L);

        jdbc.update("UPDATE t_file_security_metadata SET deleted_flag = 1 WHERE file_kind = 'FEATURE_SIGN_OFF'");
        assertThat(cleanup.cleanupOrphanFiles()).as("行を論理削除した後は、猶予を過ぎた実体だけを消す").isEqualTo(2);
        assertThat(old).doesNotExist();
        assertThat(oldQuarantined).doesNotExist();
        assertThat(recent).exists();
    }

    private static Path write(Path path, int ageHours) throws Exception {
        Files.writeString(path, "%PDF-1.7\n%%EOF\n");
        Files.setLastModifiedTime(path, FileTime.from(Instant.now().minus(ageHours, ChronoUnit.HOURS)));
        return path;
    }
}
