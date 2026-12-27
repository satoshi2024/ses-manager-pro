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
 * #1520: 待遇の書類の保存期間を退職の日から5年とする。起算日が決まるまで期限は空で、
 * 作ってから5年たっても派遣が終わっても廃棄の候補に出ない。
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
    void 在職中は作ってから5年たっても候補に出ず退職日から5年の期限が入る() {
        long engineerId = insertEngineer();
        LocalDate created = today.minusYears(6);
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
        assertEquals(resignedAt.plusYears(5), retentionUntil(hiring));
        assertEquals(resignedAt.plusYears(5), retentionUntil(material));

        // 復職したら空に戻す。
        documentService.refreshLaborNoticeRetention(engineerId, null);
        assertNull(retentionUntil(hiring));
        assertNull(retentionUntil(material));
    }

    @Test
    void 退職済みで期限が空の書類はjobが補い今より早い期限にはしない() {
        long engineerId = insertEngineer();
        LocalDate resignedAt = today.minusYears(6);
        jdbc.update("UPDATE t_engineer SET resigned_at = ? WHERE id = ?",
                java.sql.Date.valueOf(resignedAt), engineerId);
        long expired = insertDocument(HIRING, "CONFIRMED", today.minusYears(7), engineerId);
        long later = insertDocument(MATERIAL, "CONFIRMED", today.minusYears(7), engineerId);
        LocalDate keep = today.plusYears(1);
        setRetention(later, keep);
        long disposed = insertDocument(HIRING, "DISPOSED", today.minusYears(7), engineerId);

        runJob();

        assertEquals(resignedAt.plusYears(5), retentionUntil(expired));
        assertEquals(1, disposalRequests(expired), "期限を過ぎたので候補に出る");
        assertEquals(keep, retentionUntil(later));
        documentService.refreshLaborNoticeRetention(engineerId, resignedAt);
        assertEquals(keep, retentionUntil(later), "早くはしない");
        assertNull(retentionUntil(disposed), "廃棄済みは変えない");
    }

    @Test
    void 派遣時の明示書は派遣が終わっても在職中は空で退職日から5年になる() {
        long engineerId = insertEngineer();
        long contractId = insertContract(engineerId, today.minusYears(6));
        long document = insertDocument(DISPATCH, "DRAFT", today.minusYears(7), engineerId);

        runJob();
        assertEquals("CONFIRMED", status(document));
        assertNull(retentionUntil(document), "派遣が終わって5年を過ぎても在職中は空");
        assertEquals(0, disposalRequests(document));
        documentService.extendContractDocumentRetention(tenant, contractId);
        assertNull(retentionUntil(document), "契約の終了日の変更では動かない");

        LocalDate resignedAt = today.minusMonths(2);
        documentService.refreshLaborNoticeRetention(engineerId, resignedAt);
        assertEquals(resignedAt.plusYears(5), retentionUntil(document));
        documentService.refreshLaborNoticeRetention(engineerId, resignedAt.minusMonths(6));
        assertEquals(resignedAt.plusYears(5), retentionUntil(document), "早くはしない");

        // 復職したら空に戻し、もう一度退職したらその日から数える。
        documentService.refreshLaborNoticeRetention(engineerId, null);
        assertNull(retentionUntil(document));
        jdbc.update("UPDATE t_engineer SET resigned_at = ? WHERE id = ?",
                java.sql.Date.valueOf(today.minusDays(1)), engineerId);
        runJob();
        assertEquals(today.minusDays(1).plusYears(5), retentionUntil(document));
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
                        + "VALUES (?, 1, ?, ?, ?, '派遣', ?, ?, '終了', 100, 50)",
                tenant, engineerId, projectId, customerId,
                java.sql.Date.valueOf(today.minusYears(7)), java.sql.Date.valueOf(endDate));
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
