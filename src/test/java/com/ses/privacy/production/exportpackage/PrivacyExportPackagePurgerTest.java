package com.ses.privacy.production.exportpackage;

import com.ses.config.UploadProperties;
import com.ses.entity.FileSecurityMetadata;
import com.ses.entity.privacy.PrivacyExportPackage;
import com.ses.entity.privacy.PrivacyRequest;
import com.ses.mapper.FileSecurityMetadataMapper;
import com.ses.mapper.privacy.PrivacyExportPackageMapper;
import com.ses.mapper.privacy.PrivacyRequestMapper;
import com.ses.service.AuditLogService;
import com.ses.service.FileStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 撤去した DSAR の開示 package の後始末（deploy-runbook §4.4 D14）。
 *
 * <p>H2 上に専用 tenant の case と package の行、実 {@link FileStorageService} の metadata と実体を作り（class の transaction で
 * rollback し、作った実体は {@link #removeStoredFiles} で消す）、期限を過ぎた package と終了した case の package だけを PURGED にして
 * 実体を消し監査に記録すること、行を持たない実体を猶予の後に消すことを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PrivacyExportPackagePurgerTest {

    private static final String TENANT = "nf07-dsar-removed-purge";
    /** JST 2026-11-16 10:00。 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T01:00:00Z"), ZoneId.of("Asia/Tokyo"));
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 16, 10, 0);

    @Autowired
    private PrivacyRequestMapper requestMapper;
    @Autowired
    private PrivacyExportPackageMapper packageMapper;
    @Autowired
    private FileSecurityMetadataMapper metadataMapper;
    @Autowired
    private FileStorageService fileStorageService;
    @Autowired
    private UploadProperties uploadProperties;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PrivacyExportPackagePurgeScheduler scheduler;

    private AuditLogService auditLog;
    private final List<String> written = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        auditLog = mock(AuditLogService.class);
        Files.createDirectories(base().resolve("published"));
    }

    @AfterEach
    void removeStoredFiles() throws IOException {
        for (String name : written) {
            Files.deleteIfExists(published(name));
        }
    }

    @Test
    void 期限を過ぎたpackageと終了したcaseのpackageだけを実体ごとPURGEDにし監査に記録する() throws IOException {
        PrivacyExportPackage expiring = pkg(request("DSAR-PURGE-1", "PREVIEWED"), "dsarpurge0000000000000000000001.json",
                NOW.plusDays(30));
        PrivacyExportPackage closed = pkg(request("DSAR-PURGE-2", "CANCELLED"), "dsarpurge0000000000000000000002.json",
                NOW.plusDays(30));
        PrivacyExportPackage live = pkg(request("DSAR-PURGE-3", "APPROVED"), "dsarpurge0000000000000000000003.json",
                NOW.plusDays(60));

        assertThat(purger(CLOCK).purgeDue(NOW)).as("期限内は終了した case の package だけ消す").isEqualTo(1);
        assertThat(packageMapper.selectById(closed.getId()).getStatus()).isEqualTo("PURGED");
        assertThat(packageMapper.selectById(closed.getId()).getPurgedAt()).isEqualTo(NOW);
        assertThat(Files.exists(published(closed.getStoredName()))).isFalse();
        assertThat(packageMapper.selectById(expiring.getId()).getStatus()).isEqualTo("DRAFT");
        assertThat(Files.exists(published(expiring.getStoredName()))).isTrue();

        assertThat(purger(CLOCK).purgeDue(NOW.plusDays(31))).isEqualTo(1);
        assertThat(packageMapper.selectById(expiring.getId()).getStatus()).isEqualTo("PURGED");
        assertThat(Files.exists(published(expiring.getStoredName()))).isFalse();
        assertThat(packageMapper.selectById(live.getId()).getStatus()).isEqualTo("DRAFT");
        assertThat(Files.exists(published(live.getStoredName()))).isTrue();

        verify(auditLog).recordRequired(eq("system"), eq("PRIV_DSAR"),
                eq("/api/privacy/dsar#PACKAGE_PURGED?requestNo=DSAR-PURGE-1"), eq(200), eq("NF07_DSAR_PACKAGE_PURGED"), eq(true));
        verify(auditLog).recordRequired(eq("system"), eq("PRIV_DSAR"),
                eq("/api/privacy/dsar#PACKAGE_PURGED?requestNo=DSAR-PURGE-2"), eq(200), eq("NF07_DSAR_PACKAGE_PURGED"), eq(true));
        verify(auditLog, never()).recordRequired(anyString(), anyString(), contains("DSAR-PURGE-3"), anyInt(), anyString(),
                anyBoolean());

        assertThat(purger(CLOCK).purgeDue(NOW.plusDays(31))).as("PURGED は二度消さない").isZero();
    }

    @Test
    void package行を持たないPRIVACY_EXPORTの実体は猶予の後に削除で消し生きているpackageの実体は残す() throws IOException {
        PrivacyExportPackage live = pkg(request("DSAR-PURGE-ORPHAN", "PREVIEWED"), "dsarpurge0000000000000000000005.json",
                NOW.plusDays(30));
        String orphan = "dsarorphan000000000000000000001.json";
        file(orphan);
        jdbcTemplate.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, "
                + "scan_status, created_at, deleted_flag) VALUES (?, ?, 'PRIVACY_EXPORT', 'PUBLISHED', 'CLEAN', ?, 0)",
                TENANT, orphan, LocalDateTime.of(2000, 1, 1, 0, 0));
        // 生きている package の実体は、metadata が古くても package の行があるため孤児ではない
        jdbcTemplate.update("UPDATE t_file_security_metadata SET created_at = ? WHERE tenant_id = ? AND stored_name = ?",
                LocalDateTime.of(2000, 1, 1, 0, 0), TENANT, live.getStoredName());

        PrivacyExportPackagePurger purger = purger(CLOCK);
        purger.purgeDue(NOW);

        assertThat(Files.exists(published(orphan))).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT deleted_flag FROM t_file_security_metadata WHERE tenant_id = ? "
                + "AND stored_name = ?", Integer.class, TENANT, orphan)).isEqualTo(1);
        assertThat(Files.exists(published(live.getStoredName()))).isTrue();
        assertThat(packageMapper.selectById(live.getId()).getStatus()).isEqualTo("DRAFT");

        // 猶予（1時間）より新しい metadata は消さない
        String fresh = "dsarorphan000000000000000000002.json";
        file(fresh);
        LocalDateTime rowTime = com.ses.config.MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(CLOCK);
        jdbcTemplate.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, "
                + "scan_status, created_at, deleted_flag) VALUES (?, ?, 'PRIVACY_EXPORT', 'PUBLISHED', 'CLEAN', ?, 0)",
                TENANT, fresh, rowTime.minusMinutes(10));
        assertThat(purger.orphanCreatedBefore()).isEqualTo(rowTime.minusHours(1));
        purger.purgeDue(NOW);
        assertThat(Files.exists(published(fresh))).isTrue();
    }

    /**
     * HYG-FINAL P3-A: 孤児の猶予は created_at を書いた時計（{@code AutoFillMetaObjectHandler}、JVM の既定時刻帯）で数え、DB の時計や
     * 業務時刻帯（Asia/Tokyo）では数えない。JVM の時刻帯が UTC でも東京でも、保存した直後の回は消さず、猶予を過ぎた回に消す。
     */
    @Test
    void 孤児の猶予はcreated_atを書いた時計で数えJVMの時刻帯がUTCでも東京でも保存直後の実体を消さない() throws IOException {
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        try {
            int sequence = 0;
            for (String zone : List.of("UTC", "Asia/Tokyo")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone));
                String name = "dsarjvmzone000000000000000000" + (++sequence) + "0.json";
                file(name);
                FileSecurityMetadata row = new FileSecurityMetadata();
                row.setTenantId(TENANT);
                row.setStoredName(name);
                row.setFileKind("PRIVACY_EXPORT");
                row.setStorageState("PUBLISHED");
                row.setScanStatus("CLEAN");
                metadataMapper.insert(row);
                Instant afterWrite = Instant.now();
                ZoneId businessZone = ZoneId.of("Asia/Tokyo");

                purger(Clock.fixed(afterWrite, businessZone)).purgeDue(NOW);
                assertThat(Files.exists(published(name))).as("JVM=%s: 猶予の内は消さない", zone).isTrue();
                assertThat(metadataMapper.selectByStoredName(TENANT, name)).as("JVM=%s", zone).isNotNull();

                purger(Clock.fixed(afterWrite.plus(Duration.ofMinutes(61)), businessZone)).purgeDue(NOW);
                assertThat(Files.exists(published(name))).as("JVM=%s: 猶予を過ぎたら消す", zone).isFalse();
                assertThat(metadataMapper.selectByStoredName(TENANT, name)).as("JVM=%s", zone).isNull();
            }
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }

    @Test
    void 削除のschedulerは機能スイッチに関係なく登録されている() {
        assertThat(scheduler).isNotNull();
    }

    private PrivacyExportPackagePurger purger(Clock clock) {
        return new PrivacyExportPackagePurger(packageMapper, requestMapper, fileStorageService, auditLog,
                new TransactionTemplate(transactionManager), clock);
    }

    private long request(String requestNo, String status) {
        PrivacyRequest row = new PrivacyRequest();
        row.setTenantId(TENANT);
        row.setRequestNo(requestNo);
        row.setRequestType("ACCESS");
        row.setStatus(status);
        row.setChannel("EMAIL");
        row.setReceivedAt(NOW.minusDays(1));
        row.setIntakeTicketRef("T-" + requestNo);
        row.setIdentityState("VERIFIED");
        row.setPreparedBy(1L);
        row.setRowVersion(5L);
        row.setCreatedBy(1L);
        row.setCreatedAt(NOW.minusDays(1));
        row.setUpdatedAt(NOW.minusDays(1));
        requestMapper.insert(row);
        return row.getId();
    }

    private PrivacyExportPackage pkg(long requestId, String storedName, LocalDateTime purgeAfter) throws IOException {
        file(storedName);
        jdbcTemplate.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, "
                + "scan_status, created_at, deleted_flag) VALUES (?, ?, 'PRIVACY_EXPORT', 'PUBLISHED', 'CLEAN', ?, 0)",
                TENANT, storedName, NOW.minusDays(1));
        PrivacyExportPackage row = new PrivacyExportPackage();
        row.setTenantId(TENANT);
        row.setRequestId(requestId);
        row.setStoredName(storedName);
        row.setContentSha256("a".repeat(64));
        row.setSizeBytes(10L);
        row.setStatus("DRAFT");
        row.setPurgeAfter(purgeAfter);
        row.setCreatedBy(1L);
        row.setCreatedAt(NOW.minusDays(1));
        packageMapper.insert(row);
        return row;
    }

    private void file(String name) throws IOException {
        Files.writeString(published(name), "{\"package\":true}");
        written.add(name);
    }

    private Path base() {
        return Paths.get(uploadProperties.getBasePath()).toAbsolutePath().normalize();
    }

    private Path published(String storedName) {
        return base().resolve("published").resolve(storedName);
    }
}
