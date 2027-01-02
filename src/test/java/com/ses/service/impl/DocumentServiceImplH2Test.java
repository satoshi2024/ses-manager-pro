package com.ses.service.impl;

import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H2インメモリDBを用いた実SQL往復・UNIQUE制約・CRUD統合テスト。
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:document-service-impl-h2-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@ActiveProfiles("test")
@Sql("/sql/schema-document-archive-h2.sql")
// 種別の補充はcommitする（テストのtransactionで流すとrollbackで消え、後続テストへ欠けたまま残る。#1543）
@Sql(scripts = "/sql/document-type-reseed-h2.sql",
        config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Transactional
@com.ses.test.EnableDefaultTenantTestContext
class DocumentServiceImplH2Test {

    @Autowired DocumentService documentService;
    @Autowired DocumentMapper documentMapper;
    @Autowired DocumentVersionMapper documentVersionMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired javax.sql.DataSource dataSource;

    @BeforeTransaction
    void prepareLegalEntityContext() {
        com.ses.test.TenantTestSecurity.ensureLegalEntity(jdbcTemplate, 1L);
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        var principal = User.withUsername("1").password("").authorities("ROLE_管理者").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void H2DB_registerAndIdempotentCheck_persistsAndReuses() {
        var req = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .sourceType("GENERATED")
                .businessKey("INV:2026-001")
                .versionDiscriminator("v1")
                .title("テスト請求書")
                .direction("OUTGOING")
                .originalName("invoice_001.pdf")
                .build();

        // 1回目の登録
        Document doc1 = documentService.registerGenerated(req, new ByteArrayInputStream("PDF_BYTES".getBytes()));
        assertNotNull(doc1.getId());

        // H2 DBへの実挿入アサート
        Document dbDoc = documentMapper.selectById(doc1.getId());
        assertNotNull(dbDoc);
        assertEquals("DRAFT", dbDoc.getStatus());
        assertEquals("default", dbDoc.getTenantId());

        // 2回目の同一キー登録（冪等性）
        Document doc2 = documentService.registerGenerated(req, new ByteArrayInputStream("PDF_BYTES".getBytes()));
        assertEquals(doc1.getId(), doc2.getId(), "同一冪等キーの場合は同一のDocumentが返されるべき");

        // 版が重複挿入されていないこと
        Long count = documentVersionMapper.selectCount(null);
        assertEquals(1L, count, "冪等制御により1件のみ登録されること");

        DocumentVersion version = documentVersionMapper.findLatestByDocumentId(doc1.getId());
        assertNotNull(version);
        assertEquals("default", version.getTenantId());
        assertEquals("CLEAN", version.getScanStatus());
    }

    /** #986: 夜間ジョブの申請は「システム」、自分の申請は本人の印を付け、状態と申請IDで絞り込める。 */
    @Test
    void H2DB_廃棄申請の一覧は申請者と状態を返し管理者以外は403() {
        Document doc = documentService.registerGenerated(DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT").legalEntityId(1L).sourceType("GENERATED")
                .businessKey("INV:DISPOSAL").versionDiscriminator("v1").title("廃棄対象")
                .direction("OUTGOING").build(), new ByteArrayInputStream("PDF_BYTES".getBytes()));
        jdbcTemplate.update("INSERT INTO t_document_disposal_request (document_id, requested_by, status, reason) "
                + "VALUES (?, -1, 'PENDING', '保存期限経過')", doc.getId());
        jdbcTemplate.update("INSERT INTO t_document_disposal_request (document_id, requested_by, status, reason) "
                + "VALUES (?, 99887766, 'REJECTED', '誤り')", doc.getId());

        var pending = documentService.searchDisposalRequests("PENDING", null, 1L, 20L);
        assertEquals(1L, pending.getTotal());
        var row = pending.getRecords().get(0);
        assertTrue(row.isSystemRequest());
        assertFalse(row.isRequestedByMe());
        assertEquals("廃棄対象", row.getDocumentTitle());

        assertEquals(2L, documentService.searchDisposalRequests("", null, 1L, 20L).getTotal());
        assertEquals("PENDING", documentService.searchDisposalRequests(null, row.getId(), 1L, 20L)
                .getRecords().get(0).getStatus());
        assertEquals("REJECTED", documentService.getDocumentDetail(doc.getId()).getDisposalRequestStatus());

        // 別tenantの文書の申請は見えない
        jdbcTemplate.update("UPDATE t_document SET tenant_id = 'other' WHERE id = ?", doc.getId());
        assertEquals(0L, documentService.searchDisposalRequests(null, null, 1L, 20L).getTotal());

        var sales = User.withUsername("2").password("").authorities("ROLE_営業").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(sales, null, sales.getAuthorities()));
        assertEquals(403, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> documentService.searchDisposalRequests(null, null, 1L, 20L)).getCode());
    }

    @Test
    void H2DB_confirm_updatesStatusAndVersion() {
        var req = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .sourceType("GENERATED")
                .businessKey("INV:2026-002")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .build();

        Document doc = documentService.registerGenerated(req, new ByteArrayInputStream("PDF_BYTES".getBytes()));

        documentService.confirm(doc.getId());

        Document updated = documentMapper.selectById(doc.getId());
        assertEquals("CONFIRMED", updated.getStatus());
        assertEquals(2L, updated.getVersion());
    }

    @Test
    void H2DB_confirmは取引日から10年の保存期限を永続化する() {
        LocalDate transactionDate = LocalDate.of(2026, 8, 1);
        var req = DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT")
                .legalEntityId(1L)
                .sourceType("GENERATED")
                .businessKey("INV-RETENTION-001")
                .versionDiscriminator("v1")
                .direction("OUTGOING")
                .transactionDate(transactionDate)
                .build();

        Document doc = documentService.registerGenerated(req,
                new ByteArrayInputStream("PDF_BYTES".getBytes()));
        documentService.confirm(doc.getId());

        Document updated = documentMapper.selectById(doc.getId());
        assertEquals("INVOICE_OUT", updated.getDocumentType());
        assertEquals(transactionDate.plusYears(10), updated.getRetentionUntil());
        assertNotNull(documentVersionMapper.findLatestByDocumentId(doc.getId()));
    }

    /**
     * V197: 履歴・スキルシート取込（RESUME_INGESTION）と取込センターCSV（IMPORT）は、実際の DocumentService の
     * {@code validateDocumentType} を通って受領として登録できる。H2 seed の同じ2行を消してから V197 を実行し、
     * V197 の行だけで成立することを示す（以前はどの migration も2種別を作らず 400 になっていた）。
     */
    @Test
    void H2DB_V197の文書種別で履歴取込と取込センターの原本をregisterReceivedで登録できる() throws Exception {
        jdbcTemplate.update("DELETE FROM m_document_type WHERE code IN ('RESUME_INGESTION', 'IMPORT')");
        // V197 の catalog 行の投入も H2 で実際に通す（V196 が H2 seed の IMPORT から作った行を消しておく。P3-10）
        jdbcTemplate.update("DELETE FROM m_pii_data_element WHERE data_element_id = 'DOCUMENT:IMPORT'");
        java.sql.Connection connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(dataSource);
        try {
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,
                    new org.springframework.core.io.support.EncodedResource(
                            new org.springframework.core.io.ClassPathResource(
                                    "db/migration/V197__resume_ingestion_and_import_document_types.sql"),
                            java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, dataSource);
        }
        assertEquals(java.util.List.of("IMPORT:INCOMING", "RESUME_INGESTION:INCOMING"), jdbcTemplate.queryForList(
                "SELECT CONCAT(code, ':', direction) FROM m_document_type WHERE code IN ('RESUME_INGESTION', 'IMPORT') "
                        + "AND deleted_flag = 0 ORDER BY code", String.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (SELECT DISTINCT tenant_id FROM sys_user "
                + "WHERE tenant_id IS NOT NULL AND tenant_id <> '') t WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e "
                + "WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCUMENT:IMPORT' "
                + "AND e.subject_attribution = 'NOT_ATTRIBUTABLE' AND e.provider_id = 'document-file')", Integer.class),
                "V197 が各 tenant に DOCUMENT:IMPORT を NOT_ATTRIBUTABLE で入れる");

        // ResumeIngestionServiceImpl と同じ要求（方向は RECEIVED から INCOMING）
        Document resume = documentService.registerReceived(DocumentRegisterRequest.builder()
                .tenantId("default")
                .documentType("RESUME_INGESTION")
                .title("resume.pdf")
                .sourceType("RECEIVED")
                .businessKey("RESUME_INGESTION:970001")
                .versionDiscriminator("original")
                .originalName("resume.pdf")
                .contentType("application/pdf")
                .targetType("RESUME_INGESTION")
                .targetId(970001L)
                .build(), new ByteArrayInputStream("RESUME_BYTES".getBytes()));
        assertNotNull(resume.getId());
        Document storedResume = documentMapper.selectById(resume.getId());
        assertEquals("RESUME_INGESTION", storedResume.getDocumentType());
        assertEquals("INCOMING", storedResume.getDirection());
        assertNull(storedResume.getRetentionUntil(), "取引日が無いため保存期限は未確定（処分候補にならない）");

        // 取込センター（ImportCsvIngestionService と同じく方向を明示する受領）も種別の検査を通る
        Document imported = documentService.registerReceived(DocumentRegisterRequest.builder()
                .tenantId("default")
                .documentType("IMPORT")
                .title("CSV import")
                .direction("INCOMING")
                .sourceType("RECEIVED")
                .businessKey("IMPORT:970002")
                .versionDiscriminator("v1")
                .originalName("upload.csv")
                .contentType("text/csv")
                .build(), new ByteArrayInputStream("a,b\n1,2\n".getBytes()));
        assertNotNull(imported.getId());
        assertEquals("IMPORT", documentMapper.selectById(imported.getId()).getDocumentType());
    }

    @Test
    void H2DB_内容が変わった生成文書は新しい版になり同じ内容では増えない() {
        Document first = documentService.registerGeneratedRevision(revision("800000"), "quo-a", pdf("A"));
        Document same = documentService.registerGeneratedRevision(revision("800000"), "quo-a", pdf("A2"));
        assertEquals(first.getId(), same.getId());
        assertEquals(1, versionsOf(first.getId()));

        Document changed = documentService.registerGeneratedRevision(revision("880000"), "quo-b", pdf("B"));
        assertEquals(first.getId(), changed.getId());
        assertEquals(2, versionsOf(first.getId()));
        assertEquals(0, new java.math.BigDecimal("880000").compareTo(documentMapper.selectById(first.getId()).getAmount()));

        // 元の内容へ戻した場合も最新の版として残す
        documentService.registerGeneratedRevision(revision("800000"), "quo-a", pdf("A"));
        documentService.registerGeneratedRevision(revision("800000"), "quo-a", pdf("A"));
        assertEquals(3, versionsOf(first.getId()));
        assertEquals(0, new java.math.BigDecimal("800000").compareTo(documentMapper.selectById(first.getId()).getAmount()));
    }

    /** #1879: 固定の識別子で残っていた版は、送付より後に作られたものだけをそのまま使う。 */
    @Test
    void H2DB_送付の前に作られた以前の版は新しい版に置き換わり送付の後の版は増えない() {
        DocumentRegisterRequest before = revision("800000");
        before.setVersionDiscriminator("inv-1");
        Document first = documentService.registerGenerated(before, pdf("A"));

        DocumentRegisterRequest sentEarlier = revision("800000");
        sentEarlier.setVersionDiscriminator("inv-1");
        sentEarlier.setLegacyVersionValidSince(java.time.LocalDateTime.now().minusDays(1));
        documentService.registerGeneratedRevision(sentEarlier, "inv-a", pdf("A"));
        assertEquals(1, versionsOf(first.getId()), "送付の後に作られた版は内容が同じなので増やさない");

        DocumentRegisterRequest sentLater = revision("1000000");
        sentLater.setVersionDiscriminator("inv-1");
        sentLater.setLegacyVersionValidSince(java.time.LocalDateTime.now().plusDays(1));
        documentService.registerGeneratedRevision(sentLater, "inv-b", pdf("B"));
        assertEquals(2, versionsOf(first.getId()), "送付の前に作られた版は送付した内容ではない");
        assertEquals(0, new java.math.BigDecimal("1000000").compareTo(documentMapper.selectById(first.getId()).getAmount()));
    }

    private DocumentRegisterRequest revision(String amount) {
        return DocumentRegisterRequest.builder()
                .documentType("INVOICE_OUT").legalEntityId(1L).sourceType("GENERATED")
                .businessKey("REV:" + "1").title("改版対象").direction("OUTGOING")
                .originalName("rev.pdf").amount(new java.math.BigDecimal(amount)).build();
    }

    private static ByteArrayInputStream pdf(String body) {
        return new ByteArrayInputStream(("PDF_" + body).getBytes());
    }

    private long versionsOf(Long documentId) {
        return documentVersionMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<DocumentVersion>()
                        .eq(DocumentVersion::getDocumentId, documentId));
    }
}
