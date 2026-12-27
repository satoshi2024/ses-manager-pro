package com.ses.service.job;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Document;
import com.ses.mapper.DocumentMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.document.DocumentEligibilityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #1520: 待遇の書類の保存期間を退職・派遣の終わりから数える。起算日が決まるまで期限は空で、
 * 作ってから3年たっても廃棄の候補に出ない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TreatmentDocumentRetention1520H2Test {

    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime() % 1_000_000_000L);
    private static final String HIRING = "HIRING_TREATMENT_STATEMENT";
    private static final String DISPATCH = "DISPATCH_TREATMENT_STATEMENT";
    private static final String MATERIAL = "TREATMENT_EXPLANATION_MATERIAL";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DocumentRetentionJob retentionJob;
    @Autowired private DocumentService documentService;
    @Autowired private DocumentEligibilityService eligibilityService;
    @Autowired private DocumentMapper documentMapper;

    private final String tenant = "treatment-retention-" + SEQUENCE.incrementAndGet();
    private final LocalDate today = LocalDate.now();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 在職中は作ってから3年たっても候補に出ず退職日から3年の期限が入る() {
        long engineerId = insertEngineer();
        LocalDate created = today.minusYears(4);
        long hiring = insertDocument(HIRING, "DRAFT", created, engineerId);
        long material = insertDocument(MATERIAL, "DRAFT", created, engineerId);
        long agreement = insertDocument("LABOR_AGREEMENT", "DRAFT", created, engineerId);

        runJob();

        for (long id : new long[]{hiring, material}) {
            assertEquals("CONFIRMED", status(id));
            assertNull(retentionUntil(id));
            assertEquals(0, disposalRequests(id));
            BusinessException refused = assertThrows(BusinessException.class,
                    () -> eligibilityService.requestDisposal(tenant, id, 1L, "期限前の申請"));
            assertEquals("error.document.retentionUndetermined", refused.getMessage());
        }
        // 対象外の種別は変わらない。
        assertEquals("DRAFT", status(agreement));

        LocalDate resignedAt = today.minusMonths(1);
        documentService.refreshLaborNoticeRetention(engineerId, resignedAt);
        assertEquals(resignedAt.plusYears(3), retentionUntil(hiring));
        assertEquals(resignedAt.plusYears(3), retentionUntil(material));

        // 復職したら空に戻す。
        documentService.refreshLaborNoticeRetention(engineerId, null);
        assertNull(retentionUntil(hiring));
        assertNull(retentionUntil(material));
    }

    @Test
    void 退職済みで期限が空の書類はjobが補い今より早い期限にはしない() {
        long engineerId = insertEngineer();
        LocalDate resignedAt = today.minusYears(4);
        jdbc.update("UPDATE t_engineer SET resigned_at = ? WHERE id = ?",
                java.sql.Date.valueOf(resignedAt), engineerId);
        long expired = insertDocument(HIRING, "CONFIRMED", today.minusYears(5), engineerId);
        long later = insertDocument(MATERIAL, "CONFIRMED", today.minusYears(5), engineerId);
        LocalDate keep = today.plusYears(1);
        setRetention(later, keep);
        long disposed = insertDocument(HIRING, "DISPOSED", today.minusYears(5), engineerId);

        runJob();

        assertEquals(resignedAt.plusYears(3), retentionUntil(expired));
        assertEquals(1, disposalRequests(expired), "期限を過ぎたので候補に出る");
        assertEquals(keep, retentionUntil(later));
        documentService.refreshLaborNoticeRetention(engineerId, resignedAt);
        assertEquals(keep, retentionUntil(later), "早くはしない");
        assertNull(retentionUntil(disposed), "廃棄済みは変えない");
    }

    @Test
    void 派遣時の明示書は派遣中は空で終わると終了日から3年になり延長に追随する() {
        long engineerId = insertEngineer();
        long contractId = insertContract(engineerId, today.plusMonths(3));
        long document = insertDocument(DISPATCH, "DRAFT", today.minusYears(4), engineerId);
        insertRendition(document, contractId, "FULL");

        runJob();
        assertEquals("CONFIRMED", status(document));
        assertNull(retentionUntil(document), "終了予定日が決まっていても派遣中は空");
        assertEquals(0, disposalRequests(document));

        LocalDate ended = today.minusDays(1);
        endContract(contractId, ended);
        runJob();
        assertEquals(ended.plusYears(3), retentionUntil(document));

        // 終わった契約を延ばして派遣中へ戻すと空に戻る。
        endContract(contractId, today);
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertNull(retentionUntil(document), "終了日の当日までは派遣中");

        endContract(contractId, today.minusMonths(6));
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertEquals(today.minusMonths(6).plusYears(3), retentionUntil(document));
        endContract(contractId, today.minusMonths(2));
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertEquals(today.minusMonths(2).plusYears(3), retentionUntil(document), "後ろへ動く");
        endContract(contractId, today.minusMonths(8));
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertEquals(today.minusMonths(2).plusYears(3), retentionUntil(document), "早くはしない");

        // 本人の退職では動かない（起算は派遣の終わり）。
        documentService.refreshLaborNoticeRetention(engineerId, null);
        assertEquals(today.minusMonths(2).plusYears(3), retentionUntil(document));
    }

    /** SchedulerLock（lockAtLeastFor 1分）で2回目が飛ばされないよう、proxyの中身を呼ぶ。 */
    private void runJob() {
        clearContext();
        DocumentRetentionJob target = AopTestUtils.getTargetObject(retentionJob);
        target.processExpiredDocuments();
    }

    private long insertEngineer() {
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type) "
                + "VALUES (?, 1, '保存期限検証要員', '正社員')", tenant);
        return jdbc.queryForObject("SELECT MAX(id) FROM t_engineer WHERE tenant_id = ?", Long.class, tenant);
    }

    private long insertContract(long engineerId, LocalDate endDate) {
        jdbc.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES (?, 1, '保存期限検証顧客')", tenant);
        long customerId = jdbc.queryForObject(
                "SELECT MAX(id) FROM m_customer WHERE tenant_id = ?", Long.class, tenant);
        jdbc.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, '保存期限検証案件', ?)", customerId);
        long projectId = jdbc.queryForObject(
                "SELECT MAX(id) FROM t_project WHERE customer_id = ?", Long.class, customerId);
        jdbc.update("INSERT INTO t_contract (tenant_id, legal_entity_id, engineer_id, project_id, customer_id, "
                        + "contract_type, start_date, end_date, status, selling_price, cost_price) "
                        + "VALUES (?, 1, ?, ?, ?, '派遣', ?, ?, '稼動中', 100, 50)",
                tenant, engineerId, projectId, customerId,
                java.sql.Date.valueOf(today.minusYears(4)), java.sql.Date.valueOf(endDate));
        return jdbc.queryForObject("SELECT MAX(id) FROM t_contract WHERE tenant_id = ?", Long.class, tenant);
    }

    private long insertDocument(String type, String status, LocalDate transactionDate, long engineerId) {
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
        document.setTitle("待遇の書類の保存期限の検証");
        documentMapper.insert(document);
        jdbc.update("INSERT INTO t_document_link (tenant_id, document_id, target_type, target_id) "
                + "VALUES (?, ?, 'ENGINEER', ?)", tenant, document.getId(), engineerId);
        return document.getId();
    }

    private void insertRendition(long documentId, long contractId, String level) {
        jdbc.update("INSERT INTO t_document_version (tenant_id, document_id, version_no, storage_key, "
                        + "original_name, sha256, source_type, business_key, version_discriminator, created_by) "
                        + "VALUES (?, ?, 1, ?, 'x.pdf', ?, 'COMPLIANCE_DELIVERY_RENDITION', ?, 'v1', 1)",
                tenant, documentId, "test/" + documentId, "0".repeat(64),
                "COMPLIANCE:" + contractId + ":" + DISPATCH + ":" + level);
    }

    private void endContract(long contractId, LocalDate endDate) {
        jdbc.update("UPDATE t_contract SET end_date = ? WHERE id = ?",
                java.sql.Date.valueOf(endDate), contractId);
    }

    private void setRetention(long documentId, LocalDate date) {
        jdbc.update("UPDATE t_document SET retention_until = ? WHERE id = ?",
                java.sql.Date.valueOf(date), documentId);
    }

    private int disposalRequests(long documentId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_document_disposal_request WHERE document_id = ?",
                Integer.class, documentId);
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
