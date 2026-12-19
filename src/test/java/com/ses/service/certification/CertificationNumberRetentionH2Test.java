package com.ses.service.certification;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 資格番号の保存期限の破棄と証憑の5年化（#698・V225）の H2 結合試験。
 * 起算日は CANCELLED・SUPERSEDED になった日、有効期限を過ぎた日、退社日
 * （t_engineer.resigned_at）と完了した退社案件の完了日の最も早い日で、5年で4列だけを消す。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class CertificationNumberRetentionH2Test {

    private static final String TENANT = "default";
    private static final LocalDate AS_OF = LocalDate.of(2026, 12, 17);
    private static final long BASE = 698_000L;

    @Autowired
    private CertificationNumberRetentionService service;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;

    private long engineer(long id, LocalDate resignedAt) {
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status, resigned_at, "
                + "deleted_flag, version) VALUES (?, ?, ?, '正社員', 'Bench', ?, 0, 0)",
                id, TENANT, "要員" + id, resignedAt);
        return id;
    }

    private long certificationMaster(long id) {
        jdbc.update("INSERT INTO m_certification (id, tenant_id, issuer_key, name_key, identity_key, display_name) "
                + "VALUES (?, ?, 'issuer', ?, ?, ?)", id, TENANT, "name" + id, "identity" + id, "資格" + id);
        return id;
    }

    private long record(long id, long engineerId, long certificationId, String state,
                        LocalDate expiresOn, boolean withNumber) {
        jdbc.update("INSERT INTO t_certification_continuity_group "
                        + "(tenant_id, engineer_id, certification_id, continuity_group_id) VALUES (?, ?, ?, ?)",
                TENANT, engineerId, certificationId, id);
        jdbc.update("INSERT INTO t_engineer_certification (id, tenant_id, engineer_id, certification_id, "
                        + "continuity_group_id, acquired_on, expires_on, certificate_number_encrypted, "
                        + "certificate_number_key_version, certificate_number_cipher_format, "
                        + "certificate_number_masked, record_state, current_flag, current_holder_key, "
                        + "revision, version, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, ?, DATE '2019-04-01', ?, ?, ?, ?, ?, ?, ?, ?, 1, 0, 0)",
                id, TENANT, engineerId, certificationId, id, expiresOn,
                withNumber ? new byte[]{1, 2, 3} : null,
                withNumber ? "v1" : null,
                withNumber ? "CNF1" : null,
                withNumber ? "****1234" : null,
                state,
                "ACTIVE".equals(state) ? 1 : 0,
                "ACTIVE".equals(state) ? id : null);
        return id;
    }

    private void event(long recordId, String state, LocalDate occurredOn) {
        jdbc.update("INSERT INTO t_certification_event (tenant_id, certification_record_id, event_type, "
                        + "occurred_at, effective_record_state, idempotency_key, created_at) "
                        + "VALUES (?, ?, 'CANCEL', ?, ?, ?, CURRENT_TIMESTAMP)",
                TENANT, recordId, occurredOn.atTime(10, 0), state,
                TENANT + ":" + recordId + ":" + state + ":" + occurredOn);
    }

    private void lifecycleCase(long id, long engineerId, String type, String status, LocalDate completedOn) {
        jdbc.update("INSERT INTO t_lifecycle_case (id, tenant_id, case_no, lifecycle_type, engineer_id, "
                        + "template_id, template_version, anchor_date, status, title, applicant_user_id, "
                        + "engineer_snapshot_json, completed_at, version, deleted_flag) "
                        + "VALUES (?, ?, ?, ?, ?, 1, 1, ?, ?, '案件', 1, '{}', ?, 0, 0)",
                id, TENANT, "LC-698-" + id, type, engineerId,
                completedOn == null ? AS_OF : completedOn, status,
                completedOn == null ? null : completedOn.atTime(15, 0));
    }

    private Map<String, Object> numberColumns(long recordId) {
        return jdbc.queryForMap("SELECT certificate_number_encrypted, certificate_number_key_version, "
                + "certificate_number_cipher_format, certificate_number_masked, record_state, acquired_on "
                + "FROM t_engineer_certification WHERE id = ?", recordId);
    }

    private void assertNumberPurged(long recordId) {
        Map<String, Object> row = numberColumns(recordId);
        assertThat(row.get("certificate_number_encrypted")).isNull();
        assertThat(row.get("certificate_number_key_version")).isNull();
        assertThat(row.get("certificate_number_cipher_format")).isNull();
        assertThat(row.get("certificate_number_masked")).isNull();
        // 資格の記録そのものは残る
        assertThat(row.get("acquired_on")).isNotNull();
    }

    private void assertNumberKept(long recordId) {
        Map<String, Object> row = numberColumns(recordId);
        assertThat(row.get("certificate_number_encrypted")).isNotNull();
        assertThat(row.get("certificate_number_masked")).isEqualTo("****1234");
    }

    @Test
    void 起算日から5年を過ぎた番号の4列だけを消し記録とeventは残す() {
        long cert = certificationMaster(BASE + 1);
        // CANCELLED: 2021-12-17 に取消（当日が境界）
        long cancelled = record(BASE + 11, engineer(BASE + 101, null), cert, "CANCELLED", null, true);
        event(cancelled, "CANCELLED", LocalDate.of(2021, 12, 17));
        // SUPERSEDED: 2020-01-01 に更新で置換
        long superseded = record(BASE + 12, engineer(BASE + 102, null), cert, "SUPERSEDED", null, true);
        event(superseded, "SUPERSEDED", LocalDate.of(2020, 1, 1));
        // 有効期限切れ: 2021-12-16 期限 → 翌日 2021-12-17 起算（境界当日）
        long expired = record(BASE + 13, engineer(BASE + 103, null), cert, "ACTIVE",
                LocalDate.of(2021, 12, 16), true);
        // 退社日（resigned_at）: 2021-01-01
        long resigned = record(BASE + 14, engineer(BASE + 104, LocalDate.of(2021, 1, 1)), cert, "ACTIVE",
                null, true);
        // 退社案件の完了日だけ（resigned_at 無し）: 2021-06-30 完了
        long resignedByCaseEngineer = engineer(BASE + 105, null);
        long resignedByCase = record(BASE + 15, resignedByCaseEngineer, cert, "ACTIVE", null, true);
        lifecycleCase(BASE + 201, resignedByCaseEngineer, "RESIGNATION", "COMPLETED", LocalDate.of(2021, 6, 30));
        // 5年未満: 2022-01-01 取消
        long notDue = record(BASE + 16, engineer(BASE + 106, null), cert, "CANCELLED", null, true);
        event(notDue, "CANCELLED", LocalDate.of(2022, 1, 1));
        // 在籍・有効期限内
        long active = record(BASE + 17, engineer(BASE + 107, null), cert, "ACTIVE",
                LocalDate.of(2030, 1, 1), true);
        // 退社後に復職した要員は旧退社案件で消さない
        long reinstatedEngineer = engineer(BASE + 108, null);
        long reinstated = record(BASE + 18, reinstatedEngineer, cert, "ACTIVE", null, true);
        lifecycleCase(BASE + 202, reinstatedEngineer, "RESIGNATION", "COMPLETED", LocalDate.of(2020, 1, 1));
        lifecycleCase(BASE + 203, reinstatedEngineer, "REINSTATEMENT", "COMPLETED", LocalDate.of(2021, 1, 1));

        int purged = service.purgeTenant(TENANT, AS_OF);

        assertThat(purged).isEqualTo(5);
        assertNumberPurged(cancelled);
        assertNumberPurged(superseded);
        assertNumberPurged(expired);
        assertNumberPurged(resigned);
        assertNumberPurged(resignedByCase);
        assertNumberKept(notDue);
        assertNumberKept(active);
        assertNumberKept(reinstated);
        // event の履歴は残る
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_certification_event "
                + "WHERE certification_record_id IN (?, ?)", Long.class, cancelled, superseded)).isEqualTo(2L);
        // 件数の監査が1件残り、番号の値は入らない
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log "
                + "WHERE application_code = 'CERTIFICATION_NUMBER_PURGED' AND after_state = 'purgedCount=5'",
                Long.class)).isEqualTo(1L);
        // 再実行しても二重に消さない・監査を増やさない
        assertThat(service.purgeTenant(TENANT, AS_OF)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log "
                + "WHERE application_code = 'CERTIFICATION_NUMBER_PURGED'", Long.class)).isEqualTo(1L);
    }

    @Test
    void 証憑の保存年数は5年で既存の期限は算出し直されhold中と処分済みは変わらない() throws Exception {
        assertThat(jdbc.queryForObject("SELECT retention_years FROM m_document_type "
                + "WHERE code = 'CERTIFICATION_EVIDENCE'", Integer.class)).isEqualTo(5);

        // V225 適用前の状態（7年で算出した期限）を再現して migration を流し直す
        insertEvidence(BASE + 301, "CONFIRMED", 0, LocalDate.of(2020, 4, 1), LocalDate.of(2027, 4, 1));
        insertEvidence(BASE + 302, "CONFIRMED", 1, LocalDate.of(2020, 4, 1), LocalDate.of(2027, 4, 1));
        insertEvidence(BASE + 303, "DISPOSED", 0, LocalDate.of(2020, 4, 1), LocalDate.of(2027, 4, 1));
        insertEvidence(BASE + 304, "DRAFT", 0, LocalDate.of(2020, 4, 1), null);

        Connection connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        try {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(
                    "db/migration/V225__certification_number_and_evidence_retention_5_years.sql"));
        } finally {
            org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, dataSource);
        }

        assertThat(retentionUntil(BASE + 301)).isEqualTo(LocalDate.of(2025, 4, 1));
        assertThat(retentionUntil(BASE + 302)).isEqualTo(LocalDate.of(2027, 4, 1));
        assertThat(retentionUntil(BASE + 303)).isEqualTo(LocalDate.of(2027, 4, 1));
        assertThat(retentionUntil(BASE + 304)).isNull();
    }

    @Autowired
    private EngineerCertificationService certificationService;

    /**
     * #759: 資格の確認（verify）で証憑文書が確定され、transaction_date から5年の
     * retention_until が入る。手動確定済みの証憑でも確認は失敗しない。
     */
    @Test
    void 資格の確認で証憑文書が確定され保存期限が5年で入る() {
        long engineerId = engineer(BASE + 401, null);
        long cert = certificationMaster(BASE + 402);
        long recordId = record(BASE + 403, engineerId, cert, "SUBMITTED", null, false);
        insertEvidence(BASE + 404, "DRAFT", 0, LocalDate.of(2026, 12, 19), null);
        insertEvidenceVersionAndLink(BASE + 405, BASE + 404, recordId);

        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(TENANT);
        try {
            certificationService.verify(recordId, 0, 7L, BASE + 404, BASE + 405, "abc123");
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }

        assertThat(jdbc.queryForObject("SELECT record_state FROM t_engineer_certification WHERE id = ?",
                String.class, recordId)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?",
                String.class, BASE + 404)).isEqualTo("CONFIRMED");
        assertThat(retentionUntil(BASE + 404)).isEqualTo(LocalDate.of(2031, 12, 19));
    }

    @Test
    void 手動確定済みの証憑でも資格の確認は失敗せず保存期限が補われる() {
        long engineerId = engineer(BASE + 411, null);
        long cert = certificationMaster(BASE + 412);
        long recordId = record(BASE + 413, engineerId, cert, "SUBMITTED", null, false);
        // 手動確定済みだが保存期限が欠けている状態
        insertEvidence(BASE + 414, "CONFIRMED", 0, LocalDate.of(2026, 12, 19), null);
        insertEvidenceVersionAndLink(BASE + 415, BASE + 414, recordId);

        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId(TENANT);
        try {
            certificationService.verify(recordId, 0, 7L, BASE + 414, BASE + 415, "abc123");
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }

        assertThat(jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?",
                String.class, BASE + 414)).isEqualTo("CONFIRMED");
        assertThat(retentionUntil(BASE + 414)).isEqualTo(LocalDate.of(2031, 12, 19));
    }

    /**
     * #759 / V228: 既に承認済み（VERIFY event あり）の DRAFT 証憑だけを確定して
     * 保存期限を回填し、未承認の証憑と legal hold 中の文書は変えない。
     */
    @Test
    void V228は承認済み証憑だけを確定して保存期限を回填する() throws Exception {
        long engineerId = engineer(BASE + 421, null);
        long cert = certificationMaster(BASE + 422);
        long verifiedRecord = record(BASE + 423, engineerId, cert, "ACTIVE", null, false);
        long pendingRecord = record(BASE + 424, engineerId, cert, "SUBMITTED", null, false);

        insertEvidence(BASE + 431, "DRAFT", 0, LocalDate.of(2026, 12, 19), null);
        insertVerifyEvent(verifiedRecord, BASE + 431);
        insertEvidence(BASE + 432, "DRAFT", 0, LocalDate.of(2026, 12, 19), null);
        insertEvidence(BASE + 433, "DRAFT", 1, LocalDate.of(2026, 12, 19), null);
        insertVerifyEvent(verifiedRecord, BASE + 433);
        insertEvidence(BASE + 434, "CONFIRMED", 0, LocalDate.of(2026, 12, 19), null);
        insertVerifyEvent(verifiedRecord, BASE + 434);
        // 未承認の証憑（linkだけある）
        insertEvidenceVersionAndLink(BASE + 435, BASE + 432, pendingRecord);

        Connection connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        try {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(
                    "db/migration/V228__confirm_verified_certification_evidence.sql"));
        } finally {
            org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, dataSource);
        }

        assertThat(jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?",
                String.class, BASE + 431)).isEqualTo("CONFIRMED");
        assertThat(retentionUntil(BASE + 431)).isEqualTo(LocalDate.of(2031, 12, 19));
        assertThat(jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?",
                String.class, BASE + 432)).isEqualTo("DRAFT");
        assertThat(retentionUntil(BASE + 432)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?",
                String.class, BASE + 433)).isEqualTo("DRAFT");
        assertThat(retentionUntil(BASE + 433)).isNull();
        assertThat(retentionUntil(BASE + 434)).isEqualTo(LocalDate.of(2031, 12, 19));
    }

    private void insertEvidenceVersionAndLink(long versionId, long documentId, long recordId) {
        jdbc.update("INSERT INTO t_document_version (id, tenant_id, document_id, version_no, storage_key, "
                        + "original_name, sha256, source_type, business_key, version_discriminator, scan_status, "
                        + "created_by, deleted_flag) VALUES (?, ?, ?, 1, ?, 'evidence.png', 'abc123', 'RECEIVED', ?, "
                        + "'v1', 'CLEAN', 7, 0)",
                versionId, TENANT, documentId, "evidence-" + versionId, "CERTIFICATION_EVIDENCE:test:" + documentId);
        jdbc.update("INSERT INTO t_document_link (tenant_id, document_id, target_type, target_id, deleted_flag) "
                        + "VALUES (?, ?, 'CERTIFICATION_RECORD', ?, 0)",
                TENANT, documentId, recordId);
    }

    private void insertVerifyEvent(long recordId, long documentId) {
        jdbc.update("INSERT INTO t_certification_event (tenant_id, certification_record_id, event_type, "
                        + "occurred_at, effective_record_state, evidence_document_id, idempotency_key, created_at) "
                        + "VALUES (?, ?, 'VERIFY', CURRENT_TIMESTAMP, 'ACTIVE', ?, ?, CURRENT_TIMESTAMP)",
                TENANT, recordId, documentId, TENANT + ":" + recordId + ":VERIFY:" + documentId);
    }

    private void insertEvidence(long id, String status, int legalHold,
                                LocalDate transactionDate, LocalDate retentionUntil) {
        jdbc.update("INSERT INTO t_document (id, tenant_id, document_type, direction, status, "
                        + "transaction_date, retention_until, legal_hold_flag, deleted_flag) "
                        + "VALUES (?, ?, 'CERTIFICATION_EVIDENCE', 'INCOMING', ?, ?, ?, ?, 0)",
                id, TENANT, status, transactionDate, retentionUntil, legalHold);
    }

    private LocalDate retentionUntil(long id) {
        return jdbc.queryForObject("SELECT retention_until FROM t_document WHERE id = ?",
                LocalDate.class, id);
    }
}
