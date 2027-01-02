package com.ses.controller.api;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.service.storage.DocumentStorage;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.sql.Timestamp;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T064 B1: 法定帳票の生成・交付・受領確認・ダウンロードAPI（L2〜L3）。
 *  - 生成: snapshot作成→PDF→document archive登録→t_document_delivery記録
 *  - 冪等: 同じ(contract, document_type, template_version, snapshot_hash)の再生成で2件目を作らない
 *  - template version切替（m_system_config）で版が進む
 *  - profile変更→新snapshot→新hash→新交付記録（版差分）
 *  - 受領確認（confirmedAt）、PDFダウンロード（%PDF）
 *  - 営業は403（生成・一覧・ダウンロード不可）
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@WithMockUser(username = "1", roles = "管理者")
class ComplianceDocumentApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private com.ses.service.SystemConfigService systemConfigService;

    @Autowired
    private DocumentStorage documentStorage;

    @Autowired
    private com.ses.service.compliance.ComplianceRuleEngine complianceRuleEngine;

    @Autowired
    private com.ses.service.compliance.ComplianceMappingCanonicalizer canonicalizer;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
        systemConfigService.put("compliance.template.DISPATCH_LEDGER.version", "1", "test");
        // 雇用主の名称（派遣元）が空だと台帳・通知書の本番生成は止まる（#1021）。
        systemConfigService.put("company.name", "SES株式会社", "test");
        systemConfigService.put("company.address", "東京都千代田区1-1-1", "test");
        systemConfigService.put("company.representative", "代表取締役 山田", "test");
        // engineer-schema-h2.sql はG2 gate表（m_compliance_mapping_version / t_compliance_responsible_assignment 等）を
        // DROPしないため、前テストのseed行がm_workplaceのIDリセットと衝突して残る（shared H2 DB）。各テストの先頭で
        // G2 gate seedを掃除して他テストの行を参照しないこと（AGENTS.md: 自分でinsertした行以外を読まない）。
        clearGateSeed();
        clearComplianceRenditions();
    }

    /**
     * 帳票のrendition（t_document・t_document_version・t_document_link）は engineer-schema-h2.sql の外にあり残るが、
     * 契約IDは毎回1から振り直される。前のテストが同じ契約ID・同じsnapshot hashで作ったrenditionが冪等の鍵
     * （business_key・version_discriminator）で再利用されると、後のテストのarchiveが前のテストのPDFになり、
     * t_document の件数も前のテストの行を数える。Spring Boot 4.2 の surefire 3.6.1 は runOrder=random で class の中の
     * method の順も乱数にするため、順に依っていたこの共有が表に出た（ENT-BOOT42）。各テストの先頭と後で消す（後の class にも残さない）。
     */
    private void clearComplianceRenditions() {
        String renditionDocuments = "SELECT document_id FROM t_document_version WHERE source_type='COMPLIANCE_DELIVERY_RENDITION'";
        jdbcTemplate.update("DELETE FROM t_document_link WHERE document_id IN (" + renditionDocuments + ")");
        jdbcTemplate.update("DELETE FROM t_document WHERE id IN (" + renditionDocuments + ")");
        jdbcTemplate.update("DELETE FROM t_document_version WHERE source_type='COMPLIANCE_DELIVERY_RENDITION'");
    }

    private void clearGateSeed() {
        com.ses.test.ComplianceAdoptionFixture.clear(jdbcTemplate);
        jdbcTemplate.update("DELETE FROM t_compliance_external_review_event");
        jdbcTemplate.update("DELETE FROM t_compliance_mapping_status_event");
        jdbcTemplate.update("DELETE FROM t_compliance_mapping_approval_event");
        jdbcTemplate.update("DELETE FROM t_compliance_operation_ledger");
        jdbcTemplate.update("DELETE FROM t_compliance_responsible_assignment");
        jdbcTemplate.update("DELETE FROM m_compliance_mapping_review_requirement_type");
        jdbcTemplate.update("DELETE FROM m_compliance_mapping_review_requirement_group");
        jdbcTemplate.update("DELETE FROM m_compliance_mapping_source");
        jdbcTemplate.update("DELETE FROM m_compliance_mapping_version");
        jdbcTemplate.update("DELETE FROM m_compliance_external_reviewer_type");
    }

    @org.junit.jupiter.api.AfterEach
    void cleanupFixtures() {
        jdbcTemplate.update("DELETE FROM m_system_config WHERE config_key='company.name'");
        clearGateSeed();
        clearComplianceRenditions();
    }

    @Test
    void 生成するとsnapshotとdocumentとdeliveryが作成され同じ内容の再生成は増えない() throws Exception {
        long contractId = insertContractWithProfile();
        systemConfigService.put("company.name", "SES株式会社", "test");
        systemConfigService.put("company.address", "東京都千代田区", "test");
        systemConfigService.put("company.representative", "代表取締役 山田", "test");

        // 1回目: 生成
        long firstId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "EMAIL");

        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId),
                "snapshotが1件作成される");
        assertEquals(3, queryInt("SELECT COUNT(*) FROM t_document WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT'"),
                "FULL/MASK/LIMITED の3レンディションがdocument archiveへ登録される");

        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId),
                "交付記録が1件");
        String snapshotHash = jdbcTemplate.queryForObject(
                "SELECT snapshot_hash FROM t_document_delivery WHERE id=" + firstId, String.class);
        assertThat(snapshotHash).isNotBlank();
        // 当事者（派遣元=自社）がcompany系configからsnapshot化される（R15-P1-02）
        String partyName = jdbcTemplate.queryForObject(
                "SELECT party_name FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId, String.class);
        assertThat(partyName).isEqualTo("SES株式会社");
        String partyAddress = jdbcTemplate.queryForObject(
                "SELECT party_address FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId, String.class);
        assertThat(partyAddress).isEqualTo("東京都千代田区");

        // 2回目（同じ内容の再生成）: 同じdeliveryを返し2件目を作らない（Demo: 版が増えない）
        long secondId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "EMAIL");
        assertEquals(firstId, secondId, "同一snapshotからの再生成は同一delivery");
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId),
                "再生成ではsnapshotも増えない");
    }

    @Test
    void downloadはviewerRoleで再maskされマネージャーはFULLPDFを取得できない() throws Exception {
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "EMAIL");

        // 管理者（FULL）のdownload
        byte[] adminPdf = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        // マネージャー（MASK）のdownload: FULLと異なるバイト列（再maskされたPDF）
        byte[] managerPdf = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download")
                        .with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(adminPdf, java.nio.charset.StandardCharsets.ISO_8859_1)).startsWith("%PDF");
        assertThat(new String(managerPdf, java.nio.charset.StandardCharsets.ISO_8859_1)).startsWith("%PDF");
        assertThat(managerPdf).isNotEqualTo(adminPdf);

        // 営業（LIMITED）のdownloadも可能（masked）
        byte[] salesPdf = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download")
                        .with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(salesPdf).isNotEqualTo(adminPdf);
    }

    @Test
    void 版IDが欠けた既存交付記録でも伏せ字版だけが渡り特定できなければ止まる() throws Exception {
        // #1106: 初回生成で版IDがNULLになった既存行の再現。sha256が残っていれば
        // 版を特定して直し、特定できなければ全項目版を渡さずに403で止める。
        // #1100: 交付した帳票の3つの版は確定し、タイトルで版を見分けられる。
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "EMAIL");
        String download = "/api/contracts/" + contractId
                + "/compliance-documents/" + deliveryId + "/download";

        assertEquals(3, queryInt("SELECT COUNT(*) FROM t_document "
                + "WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT' AND status='CONFIRMED'"),
                "交付した帳票の3つの版が確定する");
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_document "
                + "WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT' AND title LIKE '%（全項目）'"));
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_document "
                + "WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT' AND title LIKE '%（伏せ字）'"));
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_document "
                + "WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT' AND title LIKE '%（限定）'"));
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE id=" + deliveryId
                + " AND (full_document_version_id IS NULL OR mask_document_version_id IS NULL"
                + " OR limited_document_version_id IS NULL)"),
                "生成直後から3つの版IDが入る");

        byte[] adminPdf = mockMvc.perform(get(download))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        // 版IDだけが欠けた既存行: sha256から直して伏せ字版・限定版を渡す
        jdbcTemplate.update("UPDATE t_document_delivery SET full_document_version_id=NULL,"
                + " mask_document_version_id=NULL, limited_document_version_id=NULL WHERE id=?",
                deliveryId);
        byte[] managerPdf = mockMvc.perform(get(download)
                        .with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(managerPdf).isNotEqualTo(adminPdf);
        byte[] salesPdf = mockMvc.perform(get(download)
                        .with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(salesPdf).isNotEqualTo(adminPdf);
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE id=" + deliveryId
                + " AND (full_document_version_id IS NULL OR mask_document_version_id IS NULL"
                + " OR limited_document_version_id IS NULL)"),
                "欠けていた版IDが直る");

        // sha256も無く版を特定できない行: 伏せ字対象者には全項目版を渡さない
        jdbcTemplate.update("UPDATE t_document_delivery SET mask_document_version_id=NULL,"
                + " mask_document_sha256=NULL, limited_document_version_id=NULL,"
                + " limited_document_sha256=NULL WHERE id=?", deliveryId);
        mockMvc.perform(get(download).with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(download).with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(download)).andExpect(status().isOk());
    }

    @Test
    void 待遇明示書は契約画面から営業とマネージャーが一覧もダウンロードもできない() throws Exception {
        // #1106追加指摘: 派遣時の待遇明示書は管理者・HRと本人だけ（#1026）。
        // 区分版（伏せ字・限定）でも営業・マネージャーには渡さず、一覧にも出さない。
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "EMAIL");
        // 生成済み交付行を派遣時の待遇明示書として扱う（版・PDFはそのまま使う）。
        jdbcTemplate.update("UPDATE t_document_delivery SET document_type='DISPATCH_TREATMENT_STATEMENT'"
                + " WHERE id=?", deliveryId);
        String list = "/api/contracts/" + contractId + "/compliance-documents";
        String download = list + "/" + deliveryId + "/download";

        // 管理者・HRは一覧・ダウンロード可
        mockMvc.perform(get(list)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(get(list).with(tenantAuthentication(4L, "HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(get(download)).andExpect(status().isOk());
        mockMvc.perform(get(download).with(tenantAuthentication(4L, "HR")))
                .andExpect(status().isOk());

        // マネージャー・営業は一覧に出ず、直接URLでも403
        mockMvc.perform(get(list).with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(list).with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get(download).with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(download).with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isForbidden());
        // 未知のroleも403（fail-closed。全項目版へ落とさない）
        mockMvc.perform(get(download).with(tenantAuthentication(5L, "監査")))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "1", roles = "営業")
    void 営業は一覧とmaskedDownloadができ生成は403() throws Exception {
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "DISPATCH_NOTICE", "EMAIL",
                tenantAuthentication(1L, "管理者"));

        // 一覧は可能
        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1));
        // masked downloadは可能
        byte[] pdf = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1)).startsWith("%PDF");
        // 生成は403
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_NOTICE\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void profile変更後は新snapshotとなり新しい交付記録が作られる() throws Exception {
        long contractId = insertContractWithProfile();
        long firstId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        String firstHash = jdbcTemplate.queryForObject(
                "SELECT snapshot_hash FROM t_document_delivery WHERE id=" + firstId, String.class);

        // profileの業務内容を変更して再生成 → 新snapshot（v2）・新hash・新delivery
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET work_description='更新後業務' WHERE contract_id=" + contractId);
        long secondId = generate(contractId, "DISPATCH_NOTICE", "PAPER");

        assertThat(secondId).isNotEqualTo(firstId);
        assertEquals(2, queryInt("SELECT COUNT(*) FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId));
        assertEquals(2, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
        String secondHash = jdbcTemplate.queryForObject(
                "SELECT snapshot_hash FROM t_document_delivery WHERE id=" + secondId, String.class);
        assertThat(secondHash).isNotEqualTo(firstHash);
    }

    @Test
    void templateVersion切替で版が進み同じ内容の再生成はその版で冪等である() throws Exception {
        long contractId = insertContractWithProfile();
        long firstId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        Integer v1 = jdbcTemplate.queryForObject(
                "SELECT template_version FROM t_document_delivery WHERE id=" + firstId, Integer.class);
        assertEquals(1, v1);

        // m_system_configでtemplate versionを2へ（cacheも更新されるputを使用）
        systemConfigService.put("compliance.template.DISPATCH_LEDGER.version", "2", "test");
        long secondId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        Integer v2 = jdbcTemplate.queryForObject(
                "SELECT template_version FROM t_document_delivery WHERE id=" + secondId, Integer.class);
        assertEquals(2, v2);
        assertThat(secondId).isNotEqualTo(firstId);

        // 同じ版・同じsnapshotの再生成は冪等
        long thirdId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        assertEquals(secondId, thirdId);
        assertEquals(2, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
    }

    @Test
    void 生成は現在値のworkerSnapshotを使い未来とNULLの旧行を選ばずtemplate切替後もmaskされる() throws Exception {
        long contractId = insertContractWithProfile();
        // #1021: 生成時に現在値から worker snapshot を作る（通知書の生成で v1 ができる）。
        generate(contractId, "DISPATCH_NOTICE", "EMAIL");
        Long workerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId), "worker snapshotが1件できる");
        // 交付時刻より後の行と snapshot_at が NULL の旧行は選ばれない。
        LocalDateTime at = LocalDateTime.now().withNano(0);
        insertWorkerSnapshot(contractId, workerId, 90, at.plusMinutes(5), "AFTER_VERSION");
        insertWorkerSnapshot(contractId, workerId, 91, null, "NULL_VERSION");

        long firstId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        String archiveText = archiveText(firstId);
        byte[] fullDownload = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String fullDownloadText = extractPdfText(fullDownload);

        // 台帳に無期／有期と雇用契約期間が出て、未来・NULLの旧行の値は出ない。
        assertThat(archiveText).contains("有期", "2025年4月1日", "2027年3月31日")
                .doesNotContain("AFTER_VERSION", "NULL_VERSION");
        assertThat(fullDownloadText).contains("有期")
                .doesNotContain("AFTER_VERSION", "NULL_VERSION");
        LocalDateTime deliveredAt = jdbcTemplate.queryForObject(
                "SELECT delivered_at FROM t_document_delivery WHERE id=?", LocalDateTime.class, firstId);
        assertThat(deliveredAt).isNotNull();
        // 内容が変わらない再生成では worker snapshot は増えない（旧版再利用）。
        assertEquals(3, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId));

        // template versionを進めても同じ worker snapshot を使い、同じ版の再生成は冪等にする。
        systemConfigService.put("compliance.template.DISPATCH_LEDGER.version", "2", "test");
        long secondId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT template_version FROM t_document_delivery WHERE id=?", String.class, secondId))
                .isEqualTo("2");
        assertThat(archiveText(secondId)).contains("有期");
        assertThat(generate(contractId, "DISPATCH_LEDGER", "EMAIL")).isEqualTo(secondId);
        assertEquals(2, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId
                + " AND document_type='DISPATCH_LEDGER'"));
        assertEquals(3, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId), "再生成でworker snapshotは増えない");

        byte[] managerPdf = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + secondId + "/download")
                        .with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        // 営業は台帳自体を取得できない（#1023）
        mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + secondId + "/download")
                        .with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isForbidden());
        assertThat(extractPdfText(managerPdf)).doesNotContain("doc engineer", "AFTER_VERSION", "NULL_VERSION");
    }

    @Test
    void 受領確認でconfirmedAtが記録されダウンロードでPDFが返る() throws Exception {
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "INDIVIDUAL_CONTRACT", "EMAIL");

        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/confirm")
                        .with(csrf()).param("note", "受領しました"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.confirmedAt").exists());

        byte[] pdf = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1))
                .startsWith("%PDF");
        assertThat(pdf.length).isGreaterThan(500);
    }

    @Test
    void 不正な帳票種別と交付方法は400() throws Exception {
        long contractId = insertContractWithProfile();
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"UNKNOWN\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_NOTICE\",\"deliveryMethod\":\"PIGEON\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void profile未作成の契約は400() throws Exception {
        long contractId = insertContract();
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_NOTICE\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void previewAPIはDBレコードを永続化せず透かし付きPDFとプレビューヘッダーを返却する() throws Exception {
        long contractId = insertContractWithProfile();
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "DISPATCH_NOTICE");
        body.put("deliveryMethod", "EMAIL");
        String json = objectMapper.writeValueAsString(body);

        int deliveryBefore = queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId);
        int docBefore = queryInt("SELECT COUNT(*) FROM t_document");

        byte[] pdf = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/preview")
                        .with(csrf()).contentType("application/json").content(json))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Compliance-Preview", "true"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", org.hamcrest.Matchers.containsString("inline")))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1)).startsWith("%PDF");

        assertEquals(deliveryBefore, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
        assertEquals(docBefore, queryInt("SELECT COUNT(*) FROM t_document"));
    }

    @Test
    void 承認イベントなしのworkplaceでのgenerateは409を返し交付を行わない() throws Exception {
        long contractId = insertContract();
        jdbcTemplate.update("INSERT INTO m_workplace (customer_id, name, organization_unit) "
                + "VALUES ((SELECT customer_id FROM t_contract WHERE id=?), 'unapproved workplace', '営業部')", contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='unapproved workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                + "(tenant_id, contract_id, workplace_id, work_description, dispatch_period_start, dispatch_period_end) "
                + "VALUES ('default', ?, ?, 'システム開発', '2026-01-01', '2026-12-31')",
                contractId, workplaceId);

        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "DISPATCH_NOTICE");
        body.put("deliveryMethod", "EMAIL");
        String json = objectMapper.writeValueAsString(body);

        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json").content(json))
                .andExpect(status().isConflict());
    }

    @Test
    void downloadは保存済みDocumentVersionの不変PDFバイト列を返す() throws Exception {
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "DISPATCH_NOTICE", "EMAIL");

        byte[] pdfBefore = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        // profileやエンジニア名を変更
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET command_person_name='変更後担当者' WHERE contract_id=?", contractId);

        byte[] pdfAfter = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        // downloadはmaster/profileの動的変更を受けず保存済みimmutable bytesを維持
        assertThat(pdfAfter).isEqualTo(pdfBefore);
    }

    @Test
    void download時にDocumentVersionのsha256が改竄不一致の場合は500エラーで拒否する() throws Exception {
        long contractId = insertContractWithProfile();
        long deliveryId = generate(contractId, "DISPATCH_NOTICE", "EMAIL");

        // DBのfull_document_sha256を改竄値に変更
        jdbcTemplate.update("UPDATE t_document_delivery SET full_document_sha256='tampered_sha256' WHERE id=?", deliveryId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void deliveryBusinessKeyが異なる場合はlegacyIdempotencyKeyが同じであっても新deliveryを作成する() throws Exception {
        long contractId = insertContractWithProfile();
        long firstDeliveryId = generate(contractId, "DISPATCH_NOTICE", "EMAIL");

        // DBに異なるbusinessKeyを持つ既存 delivery があっても、ビジネスキーが異なれば新規生成
        // （新規deliveryのidempotency_keyはbusinessKeyのため、こちらも合わせて変更しないとUNIQUEが衝突する）
        jdbcTemplate.update("UPDATE t_document_delivery SET delivery_business_key='OLD_BIZ_KEY', idempotency_key='OLD_BIZ_KEY' WHERE id=?", firstDeliveryId);

        // 新規 delivery 生成を要求（businessKey は現在入力から新しく計算される）
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "DISPATCH_NOTICE");
        body.put("deliveryMethod", "EMAIL");
        String json = objectMapper.writeValueAsString(body);

        String response = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json").content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();

        long secondDeliveryId = objectMapper.readTree(response).path("data").path("id").asLong();
        assertThat(secondDeliveryId).isNotEqualTo(firstDeliveryId);
    }

    @Test
    void 外部確認の採用が無い時は本番用を作らず409で理由を返す() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("DELETE FROM t_compliance_external_review_adoption_event");
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_NOTICE\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("外部確認の採用")));
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
    }

    // ===== データ準備 =====

    private long generate(long contractId, String documentType, String deliveryMethod) throws Exception {
        return generate(contractId, documentType, deliveryMethod, null);
    }

    private long generate(long contractId, String documentType, String deliveryMethod,
                          org.springframework.test.web.servlet.request.RequestPostProcessor user) throws Exception {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", documentType);
        body.put("deliveryMethod", deliveryMethod);
        body.put("recipientContactId", null);
        body.put("recipientWishConfirmed", true);
        body.put("recipientWishConfirmedDate", java.time.LocalDate.now().toString());
        String json = objectMapper.writeValueAsString(body);
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder =
                post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json").content(json);
        if (user != null) {
            builder.with(user);
        }
        String response = mockMvc.perform(builder)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("data").path("id").asLong();
    }

    private long insertContractWithProfile() {
        long contractId = insertContract();
        jdbcTemplate.update("INSERT INTO m_workplace (customer_id, name, address, phone, organization_unit) "
                + "VALUES ((SELECT customer_id FROM t_contract WHERE id=?), 'doc workplace', "
                + "'神奈川県横浜市2-2-2', '045-000-0000', '開発部')", contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='doc workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace_unit (workplace_id, name, head_title, phone) "
                + "VALUES (?, '開発部第一課', '課長', '045-000-0009')", workplaceId);
        Long workplaceUnitId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace_unit WHERE workplace_id=?", Long.class, workplaceId);
        jdbcTemplate.update("INSERT INTO m_dispatch_office "
                + "(tenant_id, legal_entity_id, name, address, phone, license_number) "
                + "VALUES ('default', 1, 'doc office', '東京都千代田区1-1-1', '03-0000-0000', '派13-000000')");
        Long dispatchOfficeId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name='doc office'", Long.class);
        // #1024: 本番帳票は必須項目が空だと止まるため、法定項目をすべて入れたfixtureにする。
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                + "(tenant_id, contract_id, workplace_id, workplace_unit_id, dispatch_office_id, "
                + "work_description, responsibility_level, responsibility_detail, statutory_job_flag, "
                + "dispatch_period_start, dispatch_period_end, dispatch_headcount, "
                + "work_start_minute, work_end_minute, work_span_next_day_flag, "
                + "break_start_minute, break_end_minute, work_day_code, holiday_calendar_code, "
                + "overtime_daily_limit, overtime_monthly_limit, overtime_yearly_limit, holiday_work_detail, "
                + "command_person_department, command_person_title, command_person_name, command_person_phone, "
                + "client_responsible_department, client_responsible_title, client_responsible_name, "
                + "client_responsible_phone, dispatch_responsible_department, dispatch_responsible_title, "
                + "dispatch_responsible_name, dispatch_responsible_phone, "
                + "safety_responsibility_detail, safety_rule_reference, "
                + "source_complaint_contact_department, source_complaint_contact_title, "
                + "source_complaint_contact_name, source_complaint_contact_phone, "
                + "client_complaint_contact_department, client_complaint_contact_title, "
                + "client_complaint_contact_name, client_complaint_contact_phone, "
                + "complaint_handling_detail, contract_termination_stability_detail, dispute_prevention_detail, "
                + "agreement_target_only_flag, indefinite_or_over_60_only_flag, "
                + "dispatch_fee_amount, dispatch_fee_basis, dispatch_fee_currency, "
                + "benefits_detail, benefits_provided_flag, agreement_target_flag, treatment_scheme, "
                + "employment_stability_preference, workplace_limitation_date, organization_limitation_date, "
                + "health_insurance_status, pension_insurance_status, employment_insurance_status) "
                + "VALUES ('default', ?, ?, ?, ?, 'システム開発', '権限あり', '設計判断の責任を負う', 0, "
                + "'2026-01-01', '2026-12-31', 1, 540, 1080, 0, 720, 780, '月〜金', '派遣先カレンダー', "
                + "2, 30, 360, '就業日以外の日は原則として就業させない', '開発部', '部長', '田中', '045-000-0001', "
                + "'人事部', '課長', '鈴木', '045-000-0002', '営業部', '部長', '佐藤', '03-0000-0003', "
                + "'安全衛生は派遣先の規程に従う', '安全衛生規程第1条', "
                + "'営業部', '課長', '苦情窓口A', '03-0000-0004', '人事部', '課長', '苦情窓口B', '045-000-0005', "
                + "'苦情は両責任者が連携して処理する', '解除時は新たな就業機会を確保する', "
                + "'直接雇用の申出方法を明示する', 1, 0, 120000, '月額', 'JPY', "
                + "'食堂利用可', 1, 1, 'LABOR_AGREEMENT', '継続就業支援を希望', '2029-01-01', '2029-01-01', "
                + "'SUBMITTED', 'SUBMITTED', 'SUBMITTED')",
                contractId, workplaceId, workplaceUnitId, dispatchOfficeId);
        // #1021: 派遣契約の本番帳票には雇用条件の登録が要る（有期・派遣期間に有効な行）。
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(engineer_id, employment_term_type, employment_start_date, employment_end_date, "
                + "continuous_employment_start_date, valid_from, valid_to) "
                + "VALUES ((SELECT engineer_id FROM t_contract WHERE id=?), 'FIXED_TERM', "
                + "'2025-04-01', '2027-03-31', '2025-04-01', '2025-04-01', NULL)", contractId);
        // #1025: 事業所単位の抵触日は派遣先通知が正。通知が無いと本番帳票（通知書以外）は
        // 生成停止になるため、fixtureでは通知を登録しておく。
        jdbcTemplate.update("INSERT INTO t_workplace_limitation_notice "
                + "(tenant_id, workplace_id, notice_received_date, period_start_date, limitation_date, extension_flag) "
                + "VALUES ('default', ?, '2025-12-01', '2026-01-01', '2029-01-01', 0)", workplaceId);
        seedGateData(workplaceId);
        return contractId;
    }

    private void seedGateData(Long workplaceId) {
        com.ses.entity.ComplianceMappingVersion v = new com.ses.entity.ComplianceMappingVersion();
        v.setMappingCode("G2-MAPPING");
        v.setMappingVersion("MAPPING-2026-07");
        v.setEffectiveFrom(java.time.LocalDate.of(2026, 1, 1));
        v.setEffectiveTo(java.time.LocalDate.of(2099, 12, 31));
        String mappingHash = canonicalizer.computeMappingHash(v, java.util.List.of());
        String policyHash = com.ses.test.ComplianceAdoptionFixture.policyHash(canonicalizer);

        Integer mappingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_compliance_mapping_version WHERE tenant_id='default' AND mapping_code='G2-MAPPING' AND status='ACTIVE' AND active_slot=1", Integer.class);
        Long mappingId;
        if (mappingCount == null || mappingCount == 0) {
            jdbcTemplate.update("INSERT INTO m_compliance_mapping_version "
                    + "(tenant_id, mapping_code, mapping_version, mapping_hash, review_policy_hash, effective_from, effective_to, status, active_slot, created_by, version) "
                    + "VALUES ('default', 'G2-MAPPING', 'MAPPING-2026-07', ?, ?, '2026-01-01', '2099-12-31', 'ACTIVE', 1, 1, 1)",
                    mappingHash, policyHash);
            mappingId = jdbcTemplate.queryForObject("SELECT id FROM m_compliance_mapping_version WHERE mapping_code='G2-MAPPING' AND active_slot=1", Long.class);
            com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, mappingId);
        } else {
            mappingId = jdbcTemplate.queryForObject("SELECT id FROM m_compliance_mapping_version WHERE mapping_code='G2-MAPPING' AND active_slot=1", Long.class);
        }

        Integer asgCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_responsible_assignment WHERE tenant_id='default' AND workplace_id=? AND active_slot=1", Integer.class, workplaceId);
        if (asgCount == null || asgCount == 0) {
            jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                    + "(tenant_id, user_id, role_code, workplace_id, active_slot, effective_from, assigned_by) "
                    + "VALUES ('default', 1, 'COMPLIANCE_RESPONSIBLE', ?, 1, '2026-01-01 00:00:00.000000', 1)", workplaceId);
        }

        Integer appCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_mapping_approval_event WHERE mapping_id=? AND workplace_id_snapshot=? AND action='APPROVE'", Integer.class, mappingId, workplaceId);
        if (appCount == null || appCount == 0) {
            String chainId = java.util.UUID.randomUUID().toString();
            String opId = java.util.UUID.randomUUID().toString();
            String corrId = java.util.UUID.randomUUID().toString();
            String idempotencyKey = "seed-approval-wp-" + workplaceId;
            jdbcTemplate.update("INSERT INTO t_compliance_mapping_approval_event "
                    + "(tenant_id, mapping_id, mapping_version, mapping_hash, review_policy_hash, assignment_id, workplace_id_snapshot, actor_id, actor_display_name_snapshot, actor_role_snapshot, action, event_chain_id, occurred_at, operation_id, correlation_id, idempotency_key) "
                    + "VALUES ('default', ?, 'MAPPING-2026-07', ?, ?, 1, ?, 1, '管理者', 'ROLE_管理者', 'APPROVE', ?, NOW(), ?, ?, ?)",
                    mappingId, mappingHash, policyHash, workplaceId, chainId, opId, corrId, idempotencyKey);
        }
    }

    private long insertContract() {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, 'doc customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='doc customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                + "VALUES ('default', 1, 'doc engineer', '男性', '1990-04-01', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='doc engineer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project "
                + "(legal_entity_id, project_name, customer_id) "
                + "VALUES (1, 'doc project', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='doc project'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                + "start_date, end_date, status, selling_price, cost_price, contract_no, contract_date) "
                + "VALUES ('default', 1, ?, ?, ?, '派遣', '2026-01-01', '2026-12-31', "
                + "'稼動中', 100, 50, 'C-DOC-1', '2025-12-15')",
                engineerId, projectId, customerId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor tenantAuthentication(
            long userId, String role) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(TenantTestSecurity.authentication(
                        userId, String.valueOf(userId), "default", role));
    }

    private int queryInt(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private void insertWorkerSnapshot(long contractId, long workerId, int snapshotVersion,
                                      LocalDateTime snapshotAt, String gender) {
        if (snapshotAt == null) {
            jdbcTemplate.update("INSERT INTO t_contract_compliance_worker_snapshot "
                            + "(tenant_id, contract_id, worker_id, snapshot_version, snapshot_hash, snapshot_at, gender) "
                            + "VALUES ('default', ?, ?, ?, ?, NULL, ?)",
                    contractId, workerId, snapshotVersion, "worker-hash-" + snapshotVersion, gender);
            return;
        }
        jdbcTemplate.update("INSERT INTO t_contract_compliance_worker_snapshot "
                        + "(tenant_id, contract_id, worker_id, snapshot_version, snapshot_hash, snapshot_at, gender) "
                        + "VALUES ('default', ?, ?, ?, ?, ?, ?)",
                contractId, workerId, snapshotVersion, "worker-hash-" + snapshotVersion,
                Timestamp.valueOf(snapshotAt), gender);
    }

    private String archiveText(long deliveryId) throws Exception {
        String storageKey = jdbcTemplate.queryForObject(
                "SELECT v.storage_key FROM t_document_delivery d "
                        + "JOIN t_document_version v ON v.document_id=d.document_id "
                        + "WHERE d.id=? ORDER BY v.version_no DESC LIMIT 1", String.class, deliveryId);
        return extractPdfText(documentStorage.readAll(storageKey));
    }

    private String extractPdfText(byte[] pdf) throws Exception {
        StringBuilder text = new StringBuilder();
        try (PdfReader reader = new PdfReader(new ByteArrayInputStream(pdf))) {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                text.append(extractor.getTextFromPage(page)).append('\n');
            }
        }
        return text.toString();
    }

    // ===== P1-6: watermark preview（Phase A・R25契約A） =====

    @Test
    void previewはwatermark付きPDFを返しarchiveとdeliveryを作らない() throws Exception {
        long contractId = insertContractWithProfile();
        systemConfigService.put("company.name", "SES株式会社", "test");
        // 共有H2 DBでは他テストの生成物がt_documentに残るため、事前カウントを基準にする
        int documentsBefore = queryInt("SELECT COUNT(*) FROM t_document WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT'");
        int deliveriesBefore = queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId);

        // preview呼び出し（POST・PDF inline）
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "EMPLOYMENT_CONDITIONS_STATEMENT");
        body.put("deliveryMethod", "NONE");
        body.put("recipientContactId", null);
        org.springframework.test.web.servlet.MvcResult result = mockMvc.perform(
                        post("/api/contracts/" + contractId + "/compliance-documents/preview")
                                .with(csrf()).contentType("application/json")
                                .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("X-Compliance-Preview", "true"))
                .andReturn();
        byte[] pdf = result.getResponse().getContentAsByteArray();
        assertThat(pdf).startsWith(new byte[]{'%', 'P', 'D', 'F'});

        // watermarkがPDFテキストに含まれる
        String text = extractPdfText(pdf);
        assertThat(text).contains("PREVIEW");

        // archive 0・delivery 0（previewは交付記録・document archiveを作らない）
        assertEquals(deliveriesBefore,
                queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId),
                "previewはdelivery記録を作らない");
        assertEquals(documentsBefore,
                queryInt("SELECT COUNT(*) FROM t_document WHERE document_type='EMPLOYMENT_CONDITIONS_STATEMENT'"),
                "previewはdocument archive（FULL/MASK/LIMITED）を作らない");
    }

    @Test
    void previewは営業roleでは403になる() throws Exception {
        long contractId = insertContractWithProfile();
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "EMPLOYMENT_CONDITIONS_STATEMENT");
        body.put("deliveryMethod", "NONE");
        body.put("recipientContactId", null);
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/preview")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(body))
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("sales").roles("営業")))
                .andExpect(status().isForbidden());
    }

    @Test
    void documentType未指定のpreviewとgenerateは500ではなく400になる() throws Exception {
        // #1442: 不変Setへのcontains(null)はNPEになり500だった。未指定は不正な帳票種別として400。
        long contractId = insertContractWithProfile();
        for (String action : new String[]{"preview", "generate"}) {
            String response = mockMvc.perform(post("/api/contracts/" + contractId
                            + "/compliance-documents/" + action)
                            .with(csrf()).contentType("application/json")
                            .content("{}"))
                    .andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(response).contains("帳票種別が不正です");
        }
    }

    // ===== #1021 HK-02: worker snapshot と雇用条件未登録 =====

    @Test
    void 雇用条件未登録では台帳と通知書の本番生成が止まり不足項目名が出る() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("DELETE FROM t_engineer_dispatch_employment WHERE engineer_id="
                + "(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");

        for (String type : new String[]{"DISPATCH_LEDGER", "DISPATCH_NOTICE"}) {
            String response = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                            .with(csrf()).contentType("application/json")
                            .content("{\"documentType\":\"" + type + "\",\"deliveryMethod\":\"EMAIL\"}"))
                    .andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(response).contains("雇用条件");
        }
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId));
    }

    @Test
    void 生年月日と性別が空でも本番生成が止まり項目名が出る() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("UPDATE t_engineer SET gender=NULL, birth_date=NULL WHERE id="
                + "(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");

        String response = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_LEDGER\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(response).contains("性別", "生年月日");
    }

    @Test
    void 雇用条件未登録でもプレビューは作れて未登録と出てsnapshot行を作らない() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("DELETE FROM t_engineer_dispatch_employment WHERE engineer_id="
                + "(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");

        byte[] pdf = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/preview")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_LEDGER\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(extractPdfText(pdf)).contains("未登録", "今の内容").doesNotContain("PREVIEW");
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId), "プレビューではworker snapshot行を作らない");
    }

    @Test
    void 派遣先の抵触日通知が無いと本番生成が止まりプレビューは作れる() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("DELETE FROM t_workplace_limitation_notice WHERE workplace_id="
                + "(SELECT workplace_id FROM t_contract_compliance_profile WHERE contract_id=" + contractId + ")");

        String response = mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_LEDGER\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(response).contains("抵触日の通知");
        assertEquals(0, queryInt("SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));

        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/preview")
                        .with(csrf()).contentType("application/json")
                        .content("{\"documentType\":\"DISPATCH_LEDGER\",\"deliveryMethod\":\"EMAIL\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void 雇用期間変更で版が増え前に作ったPDFは変わらない() throws Exception {
        long contractId = insertContractWithProfile();
        long firstId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        byte[] pdfBefore = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(1, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId));

        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_end_date='2028-03-31' "
                + "WHERE engineer_id=(SELECT engineer_id FROM t_contract WHERE id=" + contractId + ")");
        long secondId = generate(contractId, "DISPATCH_LEDGER", "EMAIL");
        assertThat(secondId).isNotEqualTo(firstId);
        assertEquals(2, queryInt("SELECT COUNT(*) FROM t_contract_compliance_worker_snapshot WHERE contract_id="
                + contractId), "雇用期間変更でworker snapshotの版が1つ増える");
        assertThat(archiveText(secondId)).contains("2028年3月31日");

        byte[] pdfAfter = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(pdfAfter).isEqualTo(pdfBefore);
        assertThat(extractPdfText(pdfAfter)).contains("2027年3月31日").doesNotContain("2028年3月31日");
    }

    // ===== #1024: 法定項目・必須空欄・交付後変更・本人希望確認 =====

    @Test
    void 明示書をメールやFAXで渡すとき本人希望確認が無ければ400() throws Exception {
        long contractId = insertContractWithProfile();
        for (String method : java.util.List.of("EMAIL", "FAX")) {
            java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("documentType", "EMPLOYMENT_CONDITIONS_STATEMENT");
            body.put("deliveryMethod", method);
            body.put("recipientContactId", null);
            mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                            .with(csrf()).contentType("application/json")
                            .content(objectMapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(400));
        }
        // 確認の印と日付があれば生成でき、交付記録に残る
        long deliveryId = generate(contractId, "EMPLOYMENT_CONDITIONS_STATEMENT", "FAX");
        assertEquals(1, queryInt("SELECT recipient_wish_confirmed_flag FROM t_document_delivery WHERE id="
                + deliveryId));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT recipient_wish_confirmed_date FROM t_document_delivery WHERE id=" + deliveryId,
                java.sql.Date.class)).isNotNull();
    }

    @Test
    void 必須項目が空なら本番生成が止まり項目名が出てプレビューは作れる() throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update("UPDATE t_contract_compliance_profile "
                + "SET complaint_handling_detail=NULL WHERE contract_id=" + contractId);
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("documentType", "EMPLOYMENT_CONDITIONS_STATEMENT");
        body.put("deliveryMethod", "PAPER");
        body.put("recipientContactId", null);
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/generate")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("苦情の処理の方法と連携")));
        // プレビューは作れる
        body.put("deliveryMethod", "NONE");
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/preview")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    /** #1860: 個別契約書の交付で差異の比較相手ができても、印字した値が今と同じなら知らせを出さない。 */
    @Test
    void 個別契約書を先に交付した通知書に交付直後から変更の知らせが出ない() throws Exception {
        long contractId = insertContractWithProfile();
        generate(contractId, "INDIVIDUAL_CONTRACT", "PAPER");
        long noticeId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        assertThat(contentChanged(contractId, noticeId)).isFalse();

        // 印字した差異と今の差異が違えば、知らせを出す
        jdbcTemplate.update("UPDATE t_document_delivery SET company_config_snapshot_hash=? WHERE id=?",
                "0".repeat(64), noticeId);
        assertThat(contentChanged(contractId, noticeId)).isTrue();
    }

    private boolean contentChanged(long contractId, long deliveryId) throws Exception {
        String json = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        for (com.fasterxml.jackson.databind.JsonNode node : objectMapper.readTree(json).path("data")) {
            if (node.path("id").asLong() == deliveryId) {
                return node.path("contentChangedAfterDelivery").asBoolean();
            }
        }
        throw new AssertionError("交付記録が一覧に無い: " + deliveryId);
    }

    @Test
    void 交付後に責任者が変わると一覧に知らせが出て作り直すと消え旧PDFは残る() throws Exception {
        long contractId = insertContractWithProfile();
        long firstId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        byte[] pdfBefore = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        jdbcTemplate.update("UPDATE t_contract_compliance_profile "
                + "SET client_responsible_name='変更後責任者' WHERE contract_id=" + contractId);
        String listJson = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(listJson).path("data").get(0)
                .path("contentChangedAfterDelivery").asBoolean()).isTrue();

        long secondId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        assertThat(secondId).isNotEqualTo(firstId);
        String listAfter = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        boolean latestChanged = true;
        for (com.fasterxml.jackson.databind.JsonNode node
                : objectMapper.readTree(listAfter).path("data")) {
            if (node.path("id").asLong() == secondId) {
                latestChanged = node.path("contentChangedAfterDelivery").asBoolean();
            }
        }
        assertThat(latestChanged).isFalse();
        // 旧PDFはそのまま残る
        byte[] pdfAfter = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(pdfAfter).isEqualTo(pdfBefore);
    }

    @Test
    void 派遣中に60歳になると変更通知の指摘が1件出て作り直して交付すると消える() throws Exception {
        // 契約は2026年中なので、契約の途中で60歳になる生年月日を固定で使う（今日から数えると契約後の日付になる）。
        assertClientNoticeChange("UPDATE t_engineer SET birth_date='1966-06-01' WHERE id=(SELECT engineer_id FROM t_contract WHERE id=?)");
    }

    @Test
    void 派遣中に無期になると変更通知の指摘が1件出て作り直して交付すると消える() throws Exception {
        assertClientNoticeChange("UPDATE t_engineer_dispatch_employment SET employment_term_type='INDEFINITE', "
                + "employment_end_date=NULL WHERE engineer_id=(SELECT engineer_id FROM t_contract WHERE id=?)");
    }

    /** #1518: 交付済みの通知書と今の内容が違う間だけ指摘が1件あり、確定済みPDFは変わらない。 */
    private void assertClientNoticeChange(String changeSql) throws Exception {
        long contractId = insertContractWithProfile();
        jdbcTemplate.update(changeSql, contractId);
        assertThat(clientNoticeChangeFindings(contractId)).as("交付済みの通知書が無い間は出さない").isEmpty();
        // 変更前の内容へ戻して交付する
        jdbcTemplate.update("UPDATE t_engineer SET birth_date='1990-04-01' "
                + "WHERE id=(SELECT engineer_id FROM t_contract WHERE id=?)", contractId);
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_term_type='FIXED_TERM', "
                + "employment_end_date='2027-03-31' "
                + "WHERE engineer_id=(SELECT engineer_id FROM t_contract WHERE id=?)", contractId);
        long firstId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        byte[] pdfBefore = downloadPdf(contractId, firstId);
        assertThat(extractPdfText(pdfBefore)).doesNotContain("対象外");
        assertThat(clientNoticeChangeFindings(contractId)).isEmpty();

        jdbcTemplate.update(changeSql, contractId);
        assertThat(clientNoticeChangeFindings(contractId)).containsExactly("OPEN");
        assertThat(clientNoticeChangeFindings(contractId)).as("再実行しても増えない").containsExactly("OPEN");

        long secondId = generate(contractId, "DISPATCH_NOTICE", "PAPER");
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(clientNoticeChangeFindings(contractId)).containsExactly("RESOLVED");
        assertThat(downloadPdf(contractId, firstId)).isEqualTo(pdfBefore);
    }

    private java.util.List<String> clientNoticeChangeFindings(long contractId) {
        complianceRuleEngine.runForContract(contractId);
        return jdbcTemplate.queryForList("SELECT status FROM t_compliance_finding "
                + "WHERE contract_id=? AND code='CLIENT_NOTICE_CHANGE_REQUIRED'", String.class, contractId);
    }

    private byte[] downloadPdf(long contractId, long deliveryId) throws Exception {
        return mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
    }

    @Test
    void 作り直した3帳票の様式の版は2になる() throws Exception {
        long contractId = insertContractWithProfile();
        for (String type : java.util.List.of("EMPLOYMENT_CONDITIONS_STATEMENT",
                "DISPATCH_NOTICE", "INDIVIDUAL_CONTRACT")) {
            long deliveryId = generate(contractId, type, "PAPER");
            Integer version = jdbcTemplate.queryForObject(
                    "SELECT template_version FROM t_document_delivery WHERE id=" + deliveryId,
                    Integer.class);
            assertEquals(2, version, type);
        }
    }

    // ===== #1023: 派遣元管理台帳21項目・今の内容・確定して保管 =====

    @Test
    void 台帳の今の内容を2回表示しても保存されず確定して保管で保存期限が入る() throws Exception {
        long contractId = insertContractWithProfile();
        int documentsBefore = queryInt(
                "SELECT COUNT(*) FROM t_document WHERE document_type='DISPATCH_LEDGER'");
        for (int i = 0; i < 2; i++) {
            byte[] pdf = mockMvc.perform(post("/api/contracts/" + contractId
                                    + "/compliance-documents/preview")
                            .with(csrf()).contentType("application/json")
                            .content("{\"documentType\":\"DISPATCH_LEDGER\",\"deliveryMethod\":\"INTERNAL\"}"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            String text = extractPdfText(pdf);
            assertThat(text).contains("今の内容", "1. 派遣労働者の氏名",
                    "21. 雇用安定措置の内容", "保存期限", "就業実績");
            assertThat(text).doesNotContain("派遣料金", "120000");
        }
        // 表示では文書台帳・交付記録・snapshotのどれも増えない
        assertEquals(0, queryInt(
                "SELECT COUNT(*) FROM t_document_delivery WHERE contract_id=" + contractId));
        assertEquals(documentsBefore, queryInt(
                "SELECT COUNT(*) FROM t_document WHERE document_type='DISPATCH_LEDGER'"));
        assertEquals(0, queryInt(
                "SELECT COUNT(*) FROM t_contract_compliance_snapshot WHERE contract_id=" + contractId));

        // 確定して保管: 内部保管として文書台帳に入り、保存期限と内容hashが残る
        long deliveryId = generate(contractId, "DISPATCH_LEDGER", "INTERNAL");
        assertEquals("STORED", jdbcTemplate.queryForObject(
                "SELECT delivery_status FROM t_document_delivery WHERE id=" + deliveryId, String.class));
        assertEquals("INTERNAL", jdbcTemplate.queryForObject(
                "SELECT delivery_method FROM t_document_delivery WHERE id=" + deliveryId, String.class));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT ledger_content_hash FROM t_document_delivery WHERE id=" + deliveryId,
                String.class)).isNotBlank();
        // 保存期限は派遣終了2026-12-31から3年の見込みが残る
        // （文書台帳の保存期限の固定は派遣が終わるまで未確定）
        assertThat(jdbcTemplate.queryForObject(
                "SELECT ledger_retention_due_date FROM t_document_delivery WHERE id=" + deliveryId,
                java.sql.Date.class)).isEqualTo(java.sql.Date.valueOf("2029-12-31"));
        assertEquals(3, queryInt(
                "SELECT COUNT(*) FROM t_document WHERE document_type='DISPATCH_LEDGER'"),
                "FULL/MASK/LIMITED の3レンディションが文書台帳に入る");

        // 台帳に受領確認は無い
        mockMvc.perform(post("/api/contracts/" + contractId + "/compliance-documents/"
                        + deliveryId + "/confirm").with(csrf()))
                .andExpect(status().isBadRequest());

        // 営業は保管済み台帳を取得できない。マネージャーはmask版のみ
        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents/"
                        + deliveryId + "/download")
                        .with(tenantAuthentication(3L, "営業")))
                .andExpect(status().isForbidden());
        byte[] managerPdf = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + deliveryId + "/download")
                        .with(tenantAuthentication(2L, "マネージャー")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(extractPdfText(managerPdf)).doesNotContain("doc engineer");
    }

    @Test
    void 苦情の追加と訂正と取消が台帳に反映され前に確定したPDFは変わらない() throws Exception {
        long contractId = insertContractWithProfile();
        long firstId = generate(contractId, "DISPATCH_LEDGER", "INTERNAL");
        byte[] pdfBefore = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(extractPdfText(pdfBefore)).contains("12. 苦情の処理", "該当なし");

        // 苦情を追加すると一覧に変更の知らせが出て、作り直すと台帳に載る
        insertComplaint(contractId, "evt-1023-1", "CREATED", null, "苦情内容A");
        String listJson = mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-documents"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(listJson).path("data").get(0)
                .path("contentChangedAfterDelivery").asBoolean()).isTrue();
        long secondId = generate(contractId, "DISPATCH_LEDGER", "INTERNAL");
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(archiveText(secondId)).contains("苦情内容A");

        // 訂正すると新しい内容だけが載る
        insertComplaint(contractId, "evt-1023-2", "CORRECTED", "evt-1023-1", "苦情内容B");
        long thirdId = generate(contractId, "DISPATCH_LEDGER", "INTERNAL");
        assertThat(thirdId).isNotEqualTo(secondId);
        assertThat(archiveText(thirdId)).contains("苦情内容B").doesNotContain("苦情内容A");

        // 取り消すと台帳から消える
        insertComplaint(contractId, "evt-1023-3", "CANCELLED", "evt-1023-2", null);
        long fourthId = generate(contractId, "DISPATCH_LEDGER", "INTERNAL");
        assertThat(fourthId).isNotEqualTo(thirdId);
        assertThat(archiveText(fourthId)).doesNotContain("苦情内容B");

        // 前に確定したPDFは変わらない
        byte[] pdfAfter = mockMvc.perform(get("/api/contracts/" + contractId
                        + "/compliance-documents/" + firstId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(pdfAfter).isEqualTo(pdfBefore);
    }

    private void insertComplaint(long contractId, String eventId, String eventType,
                                 String supersedesEventId, String content) {
        jdbcTemplate.update("INSERT INTO t_compliance_complaint_history "
                        + "(tenant_id, contract_id, worker_id, event_id, event_type, "
                        + "supersedes_event_id, case_id, received_at, content, action, resolution, notified_at) "
                        + "VALUES ('default', ?, (SELECT engineer_id FROM t_contract WHERE id=?), "
                        + "?, ?, ?, 'case-1023', '2026-06-01', ?, '対応した', '解決した', '2026-06-10')",
                contractId, contractId, eventId, eventType, supersedesEventId, content);
    }
}
