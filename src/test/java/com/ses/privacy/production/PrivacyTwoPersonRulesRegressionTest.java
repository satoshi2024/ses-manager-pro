package com.ses.privacy.production;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 業務の中の二人の確認の DB の CHECK を固定する。保存期間の規則の登録者と有効化者は 2026-12-17 の利用者決定（#696）で
 * 同じ人を認める（V226。有効化者と有効化日時は CURRENT で必須のまま）。本人請求の準備者と承認者・開示 package の作成者と
 * 承認者は変えない。NF01 の二者確認の表（V195）も変えない。
 */
class PrivacyTwoPersonRulesRegressionTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource h2 = new DriverManagerDataSource(
                "jdbc:h2:mem:ent_fe_c3_two_person;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(false, false, StandardCharsets.UTF_8.name(),
                new ClassPathResource("sql/schema-privacy-f1-h2.sql")).execute(h2);
        jdbc = new JdbcTemplate(h2);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("DROP ALL OBJECTS");
    }

    @Test
    void 保存期間の規則は登録者と同じ人が有効にした行をDBが認め有効化者の無いCURRENTは拒む() {
        policy("P-1", "CURRENT", 1L, 1L);
        assertThatThrownBy(() -> policy("P-2", "CURRENT", 1L, null)).isInstanceOf(DataIntegrityViolationException.class);
        policy("P-3", "CURRENT", 1L, 2L);
        policy("P-4", "CANDIDATE", 1L, null);
        assertThat(jdbc.update("UPDATE m_retention_policy SET status = 'CURRENT', "
                + "activated_by = registered_by, activated_at = CURRENT_TIMESTAMP(6), target_provider = 'other' "
                + "WHERE policy_id = 'P-4'")).isEqualTo(1);
    }

    @Test
    void 本人請求は準備者と同じ人が承認した行をDBが拒む() {
        request("R-1", 1L);
        Long requestId = requestId("R-1");
        exportPackage(requestId, "r1.json", 1L, 2L);
        Long packageId = jdbc.queryForObject("SELECT id FROM t_privacy_export_package WHERE stored_name = 'r1.json'",
                Long.class);
        // 承認の束縛（package・内容のhash・日時）は揃え、準備者と同じ人の承認だけを拒むことを確かめる
        assertThatThrownBy(() -> approve(requestId, packageId, 1L)).isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(e -> assertThat(e.getMessage()).containsIgnoringCase("chk_privacy_request_sod"));
        assertThat(approve(requestId, packageId, 2L)).isEqualTo(1);

        request("R-2", null);
        Long unprepared = requestId("R-2");
        exportPackage(unprepared, "r2.json", 1L, 2L);
        Long otherPackage = jdbc.queryForObject("SELECT id FROM t_privacy_export_package WHERE stored_name = 'r2.json'",
                Long.class);
        assertThatThrownBy(() -> approve(unprepared, otherPackage, 2L))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 開示packageは作成者と同じ人が承認した行をDBが拒む() {
        request("R-4", 1L);
        Long requestId = requestId("R-4");
        assertThatThrownBy(() -> exportPackage(requestId, "a.json", 1L, 1L))
                .isInstanceOf(DataIntegrityViolationException.class);
        exportPackage(requestId, "b.json", 1L, 2L);
    }

    @Test
    void 本人請求の二人の確認のCHECKは外されず保存期間の規則のCHECKはV226だけが作り直す() throws IOException {
        List<String> guarded = List.of("chk_privacy_request_sod",
                "chk_privacy_request_approval_binding", "chk_privacy_export_package_sod",
                "chk_privacy_export_package_approval");
        List<String> dropped = new ArrayList<>();
        List<String> retentionRecreated = new ArrayList<>();
        StringBuilder v190 = new StringBuilder();
        StringBuilder v195 = new StringBuilder();
        StringBuilder v226 = new StringBuilder();
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".sql")).toList()) {
                String sql = Files.readString(file, StandardCharsets.UTF_8);
                String name = file.getFileName().toString();
                if (name.startsWith("V190__")) {
                    v190.append(sql.replaceAll("\\s+", " "));
                }
                if (name.startsWith("V195__")) {
                    v195.append(sql);
                }
                if (name.startsWith("V226__")) {
                    v226.append(sql.replaceAll("\\s+", " "));
                }
                if (Pattern.compile("(?i)DROP\\s+(CONSTRAINT|CHECK)\\s+`?chk_retention_policy_activation")
                        .matcher(sql).find()) {
                    retentionRecreated.add(name);
                }
                for (String constraint : guarded) {
                    if (Pattern.compile("(?i)DROP\\s+(CONSTRAINT|CHECK)\\s+`?" + constraint).matcher(sql).find()
                            || Pattern.compile("(?i)ALTER\\s+(CONSTRAINT|CHECK)\\s+`?" + constraint).matcher(sql).find()) {
                        dropped.add(name + ":" + constraint);
                    }
                }
            }
        }
        assertThat(dropped).isEmpty();
        assertThat(retentionRecreated).containsExactly(
                "V226__privacy_policy_activation_single_administrator.sql");
        assertThat(v226.toString())
                .contains("ADD CONSTRAINT chk_retention_policy_activation CHECK (status <> 'CURRENT' OR "
                        + "(activated_by IS NOT NULL AND activated_at IS NOT NULL));");
        assertThat(v190.toString())
                .contains("CONSTRAINT chk_retention_policy_activation CHECK (status <> 'CURRENT' OR (activated_by IS NOT NULL "
                        + "AND activated_at IS NOT NULL AND activated_by <> registered_by))")
                .contains("CONSTRAINT chk_privacy_request_sod CHECK (approved_by IS NULL OR (prepared_by IS NOT NULL "
                        + "AND approved_by <> prepared_by))")
                .contains("CONSTRAINT chk_privacy_export_package_sod CHECK (approved_by IS NULL OR approved_by <> created_by)");
        // NF01 の二者確認（提出者と確認者）の表は触らない
        assertThat(v195.toString()).contains("t_lifecycle_dual_confirmation");
    }

    private void policy(String id, String status, long registeredBy, Long activatedBy) {
        jdbc.update("INSERT INTO m_retention_policy (tenant_id, policy_id, policy_revision, module_code, data_element_id, "
                        + "target_action, target_provider, status, envelope_schema_version, envelope_canonical, "
                        + "envelope_signature, envelope_digest, authority_id, key_id, registered_by, registered_at, "
                        + "activated_by, activated_at) VALUES ('default', ?, '1', 'HR', ?, 'DISPOSE', 'p', ?, 1, ?, ?, ?, "
                        + "'a', 'k', ?, CURRENT_TIMESTAMP(6), ?, " + (activatedBy == null ? "NULL" : "CURRENT_TIMESTAMP(6)")
                        + ")", id, "E-" + id, status, new byte[]{1}, new byte[]{2}, "a".repeat(64), registeredBy, activatedBy);
    }

    private void request(String no, Long preparedBy) {
        jdbc.update("INSERT INTO t_privacy_request (tenant_id, request_no, request_type, status, channel, received_at, "
                + "intake_ticket_ref, prepared_by, created_by) VALUES ('default', ?, 'ACCESS', 'PREVIEWED', 'EMAIL', "
                + "CURRENT_TIMESTAMP(6), 'T-1', ?, 1)", no, preparedBy);
    }

    private Long requestId(String no) {
        return jdbc.queryForObject("SELECT id FROM t_privacy_request WHERE request_no = ?", Long.class, no);
    }

    private int approve(Long requestId, Long packageId, long approvedBy) {
        return jdbc.update("UPDATE t_privacy_request SET approved_by = ?, approved_at = CURRENT_TIMESTAMP(6), "
                + "approved_package_id = ?, approved_content_sha256 = ? WHERE id = ?", approvedBy, packageId,
                "c".repeat(64), requestId);
    }

    private void exportPackage(Long requestId, String storedName, long createdBy, Long approvedBy) {
        jdbc.update("INSERT INTO t_privacy_export_package (tenant_id, request_id, stored_name, content_sha256, size_bytes, "
                        + "status, purge_after, created_by, approved_by, approved_at) VALUES ('default', ?, ?, ?, 1, "
                        + "'DRAFT', CURRENT_TIMESTAMP(6), ?, ?, " + (approvedBy == null ? "NULL" : "CURRENT_TIMESTAMP(6)")
                        + ")", requestId, storedName, "c".repeat(64), createdBy, approvedBy);
    }
}
