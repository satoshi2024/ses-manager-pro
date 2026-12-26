package com.ses.service.job;

import com.ses.entity.Contract;
import com.ses.entity.Document;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.service.ContractService;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PR #1486 review 高1・中1: 保存期限jobの既存文書補完が、tenant contextも
 * ログイン利用者も無い状態で実Beanのまま動き、請求書（INVOICE_OUT）と
 * 契約書（CONTRACT）が確定・保存期限ありになること。契約終了日を延ばした
 * ときに確定済み契約書の期限も延びること（早める方向では縮まない）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DocumentRetentionBackfillH2Test {

    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime() % 1_000_000_000L);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DocumentRetentionJob retentionJob;
    @Autowired private DocumentService documentService;
    @Autowired private DocumentMapper documentMapper;
    @Autowired private ContractService contractService;
    @Autowired private ContractMapper contractMapper;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        TestSecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void contextの無いjobで請求書と契約書の下書きが確定し保存期限が付く() {
        String tenant = tenant();
        long contractId = insertContract(tenant, LocalDate.of(2027, 12, 26));
        long invoiceId = insertDocument(tenant, "INVOICE_OUT", "DRAFT", LocalDate.of(2026, 12, 1));
        long contractDocId = insertDocument(tenant, "CONTRACT", "DRAFT", LocalDate.of(2026, 12, 1));
        insertLink(tenant, contractDocId, contractId);

        // jobはログイン利用者もtenant contextも無い状態で動く。
        clearContext();
        retentionJob.processExpiredDocuments();

        assertEquals("CONFIRMED", status(invoiceId));
        assertEquals(LocalDate.of(2036, 12, 1), retentionUntil(invoiceId), "取引日+10年");
        assertEquals("CONFIRMED", status(contractDocId));
        assertEquals(LocalDate.of(2037, 12, 26), retentionUntil(contractDocId), "契約終了日+10年");

        // 契約終了日を延ばすと確定済み契約書の期限も延び、早めても縮まない（中1）。
        // job本体はSchedulerLock（lockAtLeastFor 1分）のため1テストで1回だけ動かす。
        jdbc.update("UPDATE t_contract SET end_date = DATE '2030-12-26' WHERE id = ?", contractId);
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertEquals(LocalDate.of(2040, 12, 26), retentionUntil(contractDocId), "延長に追随する");
        jdbc.update("UPDATE t_contract SET end_date = DATE '2028-12-26' WHERE id = ?", contractId);
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertEquals(LocalDate.of(2040, 12, 26), retentionUntil(contractDocId), "早めても縮まない");
    }

    /** PR #1486 再レビュー 中1: 廃棄済み・取消済みの契約書が紐付く契約でも更新でき、確定済み契約書だけ期限が延びる。 */
    @Test
    void 廃棄済みや取消済みの契約書があっても契約を更新できる() {
        String tenant = "default";
        long contractId = insertContract(tenant, LocalDate.of(2027, 12, 26));
        long disposedDocId = insertDocument(tenant, "CONTRACT", "DISPOSED", LocalDate.of(2016, 3, 31));
        long cancelledDocId = insertDocument(tenant, "CONTRACT", "CANCELLED", LocalDate.of(2020, 3, 31));
        long confirmedDocId = insertDocument(tenant, "CONTRACT", "CONFIRMED", LocalDate.of(2026, 12, 1));
        jdbc.update("UPDATE t_document SET retention_until = DATE '2037-12-26' WHERE id = ?", confirmedDocId);
        insertLink(tenant, disposedDocId, contractId);
        insertLink(tenant, cancelledDocId, contractId);
        insertLink(tenant, confirmedDocId, contractId);

        Contract contract = contractMapper.selectById(contractId);
        contract.setRemarks("備考だけ更新");
        contract.setEndDate(LocalDate.of(2030, 12, 26));
        String adminUsername = "retention-admin-" + SEQUENCE.incrementAndGet();
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', '保存期限管理者', '管理者', 1, ?, 0)", adminUsername, tenant);
        long adminUserId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = ?", Long.class, adminUsername);
        TenantTestSecurity.ensureLegalEntity(jdbc, 1L, adminUserId);
        SecurityContextHolder.getContext().setAuthentication(
                TenantTestSecurity.authentication(adminUserId, adminUsername, tenant, "管理者"));
        AccountingTenantContextHolder.runWithTenant(tenant, () ->
                contractService.updateWithBusinessRules(contract));

        assertEquals("DISPOSED", status(disposedDocId));
        assertEquals("CANCELLED", status(cancelledDocId));
        assertEquals("CONFIRMED", status(confirmedDocId));
        assertEquals(LocalDate.of(2040, 12, 26), retentionUntil(confirmedDocId));
    }

    private String tenant() {
        return "retention-backfill-" + SEQUENCE.incrementAndGet();
    }

    private long insertContract(String tenant, LocalDate endDate) {
        jdbc.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) VALUES (?, 1, '保存期限検証顧客')", tenant);
        long customerId = jdbc.queryForObject(
                "SELECT MAX(id) FROM m_customer WHERE tenant_id = ?", Long.class, tenant);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type) VALUES (?, 1, '保存期限検証要員', '正社員')",
                tenant);
        long engineerId = jdbc.queryForObject(
                "SELECT MAX(id) FROM t_engineer WHERE tenant_id = ?", Long.class, tenant);
        jdbc.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, '保存期限検証案件', ?)", customerId);
        long projectId = jdbc.queryForObject(
                "SELECT MAX(id) FROM t_project WHERE customer_id = ?", Long.class, customerId);
        jdbc.update("INSERT INTO t_contract (tenant_id, legal_entity_id, engineer_id, project_id, customer_id, "
                        + "contract_type, start_date, end_date, status, selling_price, cost_price) "
                        + "VALUES (?, 1, ?, ?, ?, '準委任', DATE '2026-12-01', ?, '稼動中', 100, 50)",
                tenant, engineerId, projectId, customerId, java.sql.Date.valueOf(endDate));
        return jdbc.queryForObject("SELECT MAX(id) FROM t_contract WHERE tenant_id = ?", Long.class, tenant);
    }

    private long insertDocument(String tenant, String type, String status, LocalDate transactionDate) {
        Document document = new Document();
        document.setTenantId(tenant);
        document.setLegalEntityId("1");
        document.setDocumentType(type);
        document.setDirection("OUTGOING");
        document.setStatus(status);
        document.setLegalHoldFlag(0);
        document.setVersion(1L);
        document.setTransactionDate(transactionDate);
        document.setCurrency("JPY");
        document.setTitle("保存期限補完の検証");
        documentMapper.insert(document);
        return document.getId();
    }

    private void insertLink(String tenant, long documentId, long contractId) {
        jdbc.update("INSERT INTO t_document_link (tenant_id, document_id, target_type, target_id) "
                + "VALUES (?, ?, 'CONTRACT', ?)", tenant, documentId, contractId);
    }

    private String status(long documentId) {
        return jdbc.queryForObject("SELECT status FROM t_document WHERE id = ?", String.class, documentId);
    }

    private LocalDate retentionUntil(long documentId) {
        java.sql.Date date = jdbc.queryForObject(
                "SELECT retention_until FROM t_document WHERE id = ?", java.sql.Date.class, documentId);
        return date == null ? null : date.toLocalDate();
    }
}
