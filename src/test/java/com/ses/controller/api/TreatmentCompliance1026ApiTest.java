package com.ses.controller.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.service.LaborAgreementService;
import com.ses.service.compliance.ComplianceMappingCanonicalizer;
import com.ses.service.compliance.ComplianceRuleEngine;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #1026（HK-07）均等・均衡待遇の受入れ基準。
 * 労使協定台帳、待遇方式の選択、派遣先待遇情報の指摘、説明記録の訂正、
 * 契約なしの雇入れ時明示書、文書台帳、ファイル権限と廃棄拒否、役割別の伏せ方。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class TreatmentCompliance1026ApiTest {

    private static final List<String> EDITABLE_KEYS = List.of(
            "contractTypeDetail", "workplaceId", "workplaceUnitId", "dispatchOfficeId",
            "workDescription", "statutoryJobFlag", "statutoryJobReference",
            "responsibilityLevel", "responsibilityDetail",
            "commandPersonContactId", "commandPersonDepartment", "commandPersonTitle",
            "commandPersonName", "commandPersonPhone",
            "clientResponsibleContactId", "clientResponsibleDepartment", "clientResponsibleTitle",
            "clientResponsibleName", "clientResponsiblePhone",
            "dispatchResponsibleUserId", "dispatchResponsibleDepartment", "dispatchResponsibleTitle",
            "dispatchResponsibleName", "dispatchResponsiblePhone",
            "workStartMinute", "workEndMinute", "workSpanNextDayFlag",
            "breakStartMinute", "breakEndMinute",
            "workDayCode", "holidayCalendarCode",
            "agreementReferenceId", "overtimeDailyLimit", "overtimeMonthlyLimit", "overtimeYearlyLimit",
            "overtimePeriodFrom", "overtimePeriodTo",
            "workplaceLimitationDate", "organizationLimitationDate",
            "safetyResponsibilityDetail", "safetyRuleReference",
            "benefitsDetail", "benefitsProvidedFlag",
            "dispatchHeadcount", "agreementTargetFlag", "treatmentScheme", "laborAgreementId",
            "sourceComplaintContactDepartment", "sourceComplaintContactTitle",
            "sourceComplaintContactName", "sourceComplaintContactPhone",
            "clientComplaintContactDepartment", "clientComplaintContactTitle",
            "clientComplaintContactName", "clientComplaintContactPhone",
            "employmentStabilityPreference",
            "complaintHandlingDetail", "contractTerminationStabilityDetail",
            "disputePreventionDetail", "agreementTargetOnlyFlag", "indefiniteOrOver60OnlyFlag",
            "limitationExemptionType", "limitationExemptionDetail", "limitationExemptionBasis",
            "limitationExemptionFrom", "limitationExemptionTo",
            "dispatchFeeAmount", "dispatchFeeBasis", "dispatchFeeCurrency",
            "socialInsuranceProcedureIncompleteReason",
            "healthInsuranceStatus", "healthInsuranceMissingReason", "healthInsuranceExpectedDate",
            "pensionInsuranceStatus", "pensionInsuranceMissingReason", "pensionInsuranceExpectedDate",
            "employmentInsuranceStatus", "employmentInsuranceMissingReason", "employmentInsuranceExpectedDate",
            "instructionRoute", "subcontractAllowed", "acceptanceMethod",
            "dispatchPeriodStart", "dispatchPeriodEnd", "breakDetails",
            "holidayWorkDetail", "businessClassificationCode");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private LaborAgreementService laborAgreementService;
    @Autowired
    private ComplianceRuleEngine complianceRuleEngine;
    @Autowired
    private ComplianceMappingCanonicalizer canonicalizer;
    @Autowired
    private com.ses.service.SystemConfigService systemConfigService;
    @Autowired
    private com.ses.service.ComplianceDocumentService complianceDocumentService;
    @Autowired
    private com.ses.service.ContractService contractService;
    @Autowired
    private com.ses.mapper.TreatmentExplanationHistoryMapper explanationHistoryMapper;
    @Autowired
    private com.ses.mapper.LaborAgreementWageCheckMapper wageCheckMapper;
    @Autowired
    private com.ses.mapper.ContractMapper contractMapper;
    @Autowired
    private com.ses.service.impl.TreatmentFileReferenceProvider treatmentFileReferenceProvider;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    private com.ses.testsupport.AddedRowsCleaner addedRows;

    @BeforeEach
    void setUp() {
        addedRows = new com.ses.testsupport.AddedRowsCleaner(jdbcTemplate,
                "t_document_link", "t_document_version", "t_document", "m_workplace", "t_issuer_profile", "sys_user",
                "t_engineer_dispatch_employment", "t_contract_compliance_profile", "t_contract", "t_project",
                "t_engineer", "m_customer");
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        clearGateSeed();
        clearRenditions();
        jdbcTemplate.update("DELETE FROM t_document_delivery");
        jdbcTemplate.update("DELETE FROM t_labor_agreement_wage_check");
        jdbcTemplate.update("DELETE FROM m_labor_agreement");
        jdbcTemplate.update("DELETE FROM t_client_treatment_info");
        jdbcTemplate.update("DELETE FROM t_treatment_explanation_history");
    }

    @AfterEach
    void cleanup() {
        clearGateSeed();
        clearRenditions();
        jdbcTemplate.update("DELETE FROM t_document_delivery");
        jdbcTemplate.update("DELETE FROM t_labor_agreement_wage_check");
        jdbcTemplate.update("DELETE FROM m_labor_agreement");
        jdbcTemplate.update("DELETE FROM t_client_treatment_info");
        jdbcTemplate.update("DELETE FROM t_treatment_explanation_history");
        addedRows.clean();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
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

    private void clearRenditions() {
        String docs = "SELECT document_id FROM t_document_version "
                + "WHERE source_type='COMPLIANCE_DELIVERY_RENDITION'";
        jdbcTemplate.update("DELETE FROM t_document_link WHERE document_id IN (" + docs + ")");
        jdbcTemplate.update("DELETE FROM t_document WHERE id IN (" + docs + ")");
        jdbcTemplate.update("DELETE FROM t_document_version "
                + "WHERE source_type='COMPLIANCE_DELIVERY_RENDITION'");
    }

    private RequestPostProcessor asUser(long userId, String role) {
        return authentication(TenantTestSecurity.authentication(
                userId, String.valueOf(userId), "default", role));
    }

    private long createAgreement(LocalDate validFrom, LocalDate validTo) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("targetScope", "派遣労働者全員");
        body.put("validFrom", validFrom.toString());
        body.put("validTo", validTo.toString());
        body.put("counterpartyType", "MAJORITY_REPRESENTATIVE");
        body.put("counterpartyName", "代表者 山田");
        body.put("concludedDate", validFrom.toString());
        body.put("notifiedDate", validFrom.toString());
        body.put("notificationMethod", "社内掲示");
        body.put("generalWageFiscalYear", com.ses.service.compliance.TreatmentAccess.currentFiscalYear(validFrom));
        body.put("status", "ACTIVE");
        MvcResult result = mockMvc.perform(post("/api/dispatch-management/labor-agreements")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        return data.path("id").asLong();
    }

    private long insertContract() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, ?)", "tc customer " + suffix);
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name=?", Long.class, "tc customer " + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                + "VALUES ('default', 1, ?, '男性', '1990-04-01', '正社員', 'Bench')",
                "tc engineer " + suffix);
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name=?", Long.class, "tc engineer " + suffix);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, ?, ?)", "tc project " + suffix, customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name=?", Long.class, "tc project " + suffix);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                        + "start_date, end_date, status, selling_price, cost_price, contract_no) "
                        + "VALUES ('default', 1, ?, ?, ?, '派遣', ?, ?, '稼動中', 100, 50, ?)",
                engineerId, projectId, customerId,
                LocalDate.now().minusDays(30), LocalDate.now().plusYears(1), "C-TC-" + suffix);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
    }

    private void insertProfile(long contractId, String treatmentScheme, Integer agreementTargetFlag,
                               Long laborAgreementId) {
        jdbcTemplate.update("INSERT INTO m_workplace (customer_id, name, organization_unit) "
                        + "VALUES ((SELECT customer_id FROM t_contract WHERE id=?), ?, '開発部')",
                contractId, "tc workplace " + contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name=?", Long.class, "tc workplace " + contractId);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                        + "(tenant_id, contract_id, workplace_id, work_description, dispatch_period_start, "
                        + "dispatch_period_end, treatment_scheme, agreement_target_flag, labor_agreement_id) "
                        + "VALUES ('default', ?, ?, 'システム開発', ?, ?, ?, ?, ?)",
                contractId, workplaceId, LocalDate.now().minusDays(30),
                LocalDate.now().plusYears(1), treatmentScheme, agreementTargetFlag, laborAgreementId);
    }

    private Map<String, Object> fullPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        EDITABLE_KEYS.forEach(key -> payload.put(key, null));
        payload.put("breakDetails", List.of());
        payload.put("version", null);
        return payload;
    }

    private Map<String, Object> payloadFor(long contractId) {
        Map<String, Object> payload = fullPayload();
        Integer version = jdbcTemplate.queryForObject(
                "SELECT version FROM t_contract_compliance_profile WHERE contract_id=?",
                Integer.class, contractId);
        payload.put("version", version);
        return payload;
    }

    @Test
    void 協定を登録しその協定で契約を保存でき期限切れ協定は選べない() throws Exception {
        LocalDate today = LocalDate.now();
        long agreementId = createAgreement(today.minusMonths(6), today.plusMonths(6));
        long contractId = insertContract();
        insertProfile(contractId, null, null, null);

        Map<String, Object> payload = payloadFor(contractId);
        payload.put("treatmentScheme", "LABOR_AGREEMENT");
        payload.put("agreementTargetFlag", 1);
        payload.put("laborAgreementId", agreementId);
        payload.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.treatmentScheme").value("LABOR_AGREEMENT"))
                .andExpect(jsonPath("$.data.laborAgreementValidTo")
                        .value(today.plusMonths(6).toString()));

        // 協定対象でないのに協定を選ぶ保存は拒否する。
        Map<String, Object> mismatch = payloadFor(contractId);
        mismatch.put("treatmentScheme", "LABOR_AGREEMENT");
        mismatch.put("agreementTargetFlag", 0);
        mismatch.put("laborAgreementId", agreementId);
        mismatch.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(mismatch)))
                .andExpect(status().isBadRequest());

        // 期限切れ協定は新しい契約で選べない。
        long expiredId = createAgreement(today.minusYears(2), today.minusDays(1));
        long contract2 = insertContract();
        insertProfile(contract2, null, null, null);
        Map<String, Object> expired = payloadFor(contract2);
        expired.put("treatmentScheme", "LABOR_AGREEMENT");
        expired.put("agreementTargetFlag", 1);
        expired.put("laborAgreementId", expiredId);
        expired.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contract2 + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(expired)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 協定終了30日前にHRへ通知が1回だけ出る() throws Exception {
        LocalDate today = LocalDate.now();
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'hr1026', 'x', '人事担当', 'HR', 1)");
        Long hrId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username='hr1026'", Long.class);
        long agreementId = createAgreement(today.minusMonths(11), today.plusDays(30));

        laborAgreementService.notifyExpiringAgreements(today);
        laborAgreementService.notifyExpiringAgreements(today);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=? "
                        + "AND type='LABOR_AGREEMENT_EXPIRY' AND dedupe_key LIKE ?",
                Integer.class, hrId, "%:" + agreementId + ":%");
        assertThat(count).isEqualTo(1);
    }

    private org.springframework.test.web.servlet.ResultActions recordWageCheck(
            long agreementId, int fiscalYear, String result, boolean withFile, long userId, String role) throws Exception {
        var request = multipart("/api/dispatch-management/labor-agreements/" + agreementId + "/wage-checks");
        if (withFile) {
            request.file(new MockMultipartFile("file", "wage-check.pdf", MediaType.APPLICATION_PDF_VALUE,
                    ("%PDF-1.4 wage " + UUID.randomUUID()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        return mockMvc.perform(request.param("fiscalYear", String.valueOf(fiscalYear))
                .param("confirmedDate", LocalDate.now().toString())
                .param("result", result)
                .with(asUser(userId, role)).with(csrf()));
    }

    private List<String> wageNotificationKeys(long hrId, long agreementId) {
        return jdbcTemplate.queryForList("SELECT dedupe_key FROM t_notification WHERE recipient_user_id=? "
                        + "AND type='LABOR_AGREEMENT_WAGE_CHECK' AND dedupe_key LIKE ? ORDER BY id",
                String.class, hrId, "%:" + agreementId + ":%");
    }

    @Test
    void 次の年度の一般賃金の確認を4月1日の前に段階ごとに1回知らせ確認書で止まる() throws Exception {
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'hr1519', 'x', '人事担当', 'HR', 1)");
        Long hrId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username='hr1519'", Long.class);
        long spanning = createAgreement(LocalDate.of(2026, 4, 1), LocalDate.of(2028, 3, 31));
        long ending = createAgreement(LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        LocalDate april1 = LocalDate.of(2027, 4, 1);

        laborAgreementService.notifyWageYearChecks(april1.minusDays(91));
        assertThat(wageNotificationKeys(hrId, spanning)).isEmpty();
        for (int days : new int[]{90, 89, 60, 45, 30, 1}) {
            laborAgreementService.notifyWageYearChecks(april1.minusDays(days));
        }
        String prefix = "LABOR_AGREEMENT_WAGE_CHECK:" + spanning + ":";
        assertThat(wageNotificationKeys(hrId, spanning))
                .containsExactly(prefix + "90:2027#u" + hrId, prefix + "60:2027#u" + hrId, prefix + "30:2027#u" + hrId);
        // 3月31日に終わる協定には終了の通知だけが出る。
        assertThat(wageNotificationKeys(hrId, ending)).isEmpty();
        laborAgreementService.notifyExpiringAgreements(LocalDate.of(2027, 3, 1));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_notification WHERE recipient_user_id=? "
                + "AND type='LABOR_AGREEMENT_EXPIRY' AND dedupe_key LIKE ?", Integer.class,
                hrId, "%:" + ending + ":%")).isEqualTo(1);

        // 「同等以上」でも確認書が無ければ止まらない。確認書がそろえば以後の通知は出ない。
        long confirmed = createAgreement(LocalDate.of(2026, 4, 1), LocalDate.of(2028, 3, 30));
        recordWageCheck(confirmed, 2027, "EQUAL_OR_ABOVE", false, 1, "管理者").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wageChecks[0].fiscalYear").value(2027));
        laborAgreementService.notifyWageYearChecks(april1.minusDays(90));
        assertThat(wageNotificationKeys(hrId, confirmed)).hasSize(1);
        recordWageCheck(confirmed, 2027, "EQUAL_OR_ABOVE", true, 1, "管理者").andExpect(status().isOk());
        laborAgreementService.notifyWageYearChecks(april1.minusDays(60));
        laborAgreementService.notifyWageYearChecks(april1.minusDays(30));
        assertThat(wageNotificationKeys(hrId, confirmed)).hasSize(1);

        // 未確認の通知は適用の4月1日、下回る協定の通知は締結し直しの期限の3月31日を書く。
        assertThat(wageNotificationMessage(hrId, spanning)).contains("\"2027-04-01\", \"30\"");
        long below = createAgreement(LocalDate.of(2026, 4, 1), LocalDate.of(2028, 3, 29));
        recordWageCheck(below, 2027, "BELOW", false, 1, "管理者").andExpect(status().isOk());
        laborAgreementService.notifyWageYearChecks(april1.minusDays(30));
        assertThat(wageNotificationMessage(hrId, below))
                .contains("LABOR_AGREEMENT_WAGE_CHECK.below", "\"2027-03-31\", \"29\"");
    }

    private String wageNotificationMessage(Long hrId, long agreementId) {
        return jdbcTemplate.queryForObject("SELECT message FROM t_notification WHERE recipient_user_id=? "
                        + "AND type='LABOR_AGREEMENT_WAGE_CHECK' AND dedupe_key LIKE ? ORDER BY id DESC LIMIT 1",
                String.class, hrId, "%:" + agreementId + ":%");
    }

    @Test
    void 一般賃金の指摘は年度の欄の書換えでは消えず確認書で消え下回る記録では消えない() throws Exception {
        LocalDate today = LocalDate.now();
        int fiscalYear = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
        LocalDate validFrom = LocalDate.of(fiscalYear - 1, 4, 1);
        long agreementId = createAgreement(validFrom, LocalDate.of(fiscalYear + 2, 3, 31));
        long contractId = insertContract();
        insertProfile(contractId, "LABOR_AGREEMENT", 1, agreementId);

        assertThat(wageFindings(contractId)).containsExactly("LABOR_AGREEMENT_WAGE_YEAR_STALE");
        // 年度の欄だけを今の年度へ書き換えても消えない。
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("targetScope", "派遣労働者全員");
        body.put("validFrom", validFrom.toString());
        body.put("validTo", LocalDate.of(fiscalYear + 2, 3, 31).toString());
        body.put("counterpartyType", "MAJORITY_REPRESENTATIVE");
        body.put("counterpartyName", "代表者 山田");
        body.put("concludedDate", validFrom.toString());
        body.put("notifiedDate", validFrom.toString());
        body.put("notificationMethod", "社内掲示");
        body.put("generalWageFiscalYear", fiscalYear);
        body.put("status", "ACTIVE");
        body.put("version", jdbcTemplate.queryForObject(
                "SELECT version FROM m_labor_agreement WHERE id=?", Integer.class, agreementId));
        mockMvc.perform(put("/api/dispatch-management/labor-agreements/" + agreementId)
                        .with(asUser(1, "管理者")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.generalWageYearStale").value(true));
        assertThat(wageFindings(contractId)).containsExactly("LABOR_AGREEMENT_WAGE_YEAR_STALE");

        recordWageCheck(agreementId, fiscalYear, "BELOW", true, 1, "管理者").andExpect(status().isOk());
        assertThat(wageFindings(contractId)).containsExactly("LABOR_AGREEMENT_WAGE_BELOW");
        assertThat(complianceRuleEngine.evaluate(contractMapper.selectById(contractId)).stream()
                .filter(finding -> "LABOR_AGREEMENT_WAGE_BELOW".equals(finding.getCode()))
                .map(com.ses.dto.compliance.ComplianceFinding::getDueDate).toList())
                .containsExactly(LocalDate.of(fiscalYear, 3, 31));

        recordWageCheck(agreementId, fiscalYear, "EQUAL_OR_ABOVE", true, 1, "管理者")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.generalWageYearStale").value(false));
        assertThat(wageFindings(contractId)).isEmpty();

        // 次の年度を下回ると分かったら、4月1日を待たずに締結し直しを促す。
        recordWageCheck(agreementId, fiscalYear + 1, "BELOW", false, 1, "管理者").andExpect(status().isOk());
        assertThat(wageFindings(contractId)).containsExactly("LABOR_AGREEMENT_WAGE_BELOW");
        // 期限は新しい一般賃金が適用される前日の3月31日。
        assertThat(complianceRuleEngine.evaluate(contractMapper.selectById(contractId)).stream()
                .filter(finding -> "LABOR_AGREEMENT_WAGE_BELOW".equals(finding.getCode()))
                .map(com.ses.dto.compliance.ComplianceFinding::getDueDate).toList())
                .containsExactly(LocalDate.of(fiscalYear + 1, 3, 31));
    }

    private List<String> wageFindings(long contractId) {
        return complianceRuleEngine.evaluate(contractMapper.selectById(contractId)).stream()
                .map(com.ses.dto.compliance.ComplianceFinding::getCode)
                .filter(code -> code.startsWith("LABOR_AGREEMENT_WAGE")).toList();
    }

    @Test
    void 一般賃金の確認書は管理者とHRだけが開け掃除で消えず保存期限は協定書とそろう() throws Exception {
        LocalDate today = LocalDate.now();
        int fiscalYear = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
        LocalDate validFrom = LocalDate.of(fiscalYear, 4, 1);
        LocalDate validTo = LocalDate.of(fiscalYear + 2, 3, 31);
        long agreementId = createAgreement(validFrom, validTo);
        recordWageCheck(agreementId, fiscalYear + 1, "EQUAL_OR_ABOVE", true, 2, "営業")
                .andExpect(status().isForbidden());
        recordWageCheck(agreementId, fiscalYear + 2, "EQUAL_OR_ABOVE", true, 1, "管理者")
                .andExpect(status().isBadRequest());
        recordWageCheck(agreementId, fiscalYear + 1, "UNKNOWN", true, 1, "管理者")
                .andExpect(status().isBadRequest());
        recordWageCheck(agreementId, fiscalYear + 1, "EQUAL_OR_ABOVE", true, 1, "管理者")
                .andExpect(status().isOk());

        Map<String, Object> check = jdbcTemplate.queryForMap(
                "SELECT document_id, file_name FROM t_labor_agreement_wage_check WHERE labor_agreement_id=?", agreementId);
        String fileName = String.valueOf(check.get("file_name"));
        long documentId = ((Number) check.get("document_id")).longValue();
        assertThat(treatmentFileReferenceProvider.referencedFileNames()).contains(fileName);
        for (String role : List.of("営業", "マネージャー")) {
            mockMvc.perform(get("/api/files/{fileName}", fileName).with(asUser(2, role)))
                    .andExpect(status().is4xxClientError());
            mockMvc.perform(get("/api/documents/" + documentId + "/versions/1/download").with(asUser(2, role)))
                    .andExpect(status().isForbidden());
        }
        for (String role : List.of("管理者", "HR")) {
            mockMvc.perform(get("/api/documents/" + documentId + "/versions/1/download").with(asUser(1, role)))
                    .andExpect(status().isOk());
        }
        assertThat(retentionUntil(documentId)).isEqualTo(validTo.plusYears(3).toString());
        updateValidTo(agreementId, validFrom, validTo.minusMonths(1)).andExpect(status().isBadRequest());
        updateValidTo(agreementId, validFrom, validTo.plusYears(1)).andExpect(status().isOk());
        assertThat(retentionUntil(documentId)).isEqualTo(validTo.plusYears(4).toString());
    }

    @Test
    void 派遣先情報が無い契約に指摘が出て登録すると解決する() throws Exception {
        long contractId = insertContract();
        insertProfile(contractId, "CLIENT_EQUAL_BALANCED", 0, null);

        complianceRuleEngine.runForContract(contractId);
        Integer open = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_finding WHERE contract_id=? "
                        + "AND code='CLIENT_TREATMENT_INFO_MISSING' AND status IN ('OPEN','ACKNOWLEDGED','IN_PROGRESS')",
                Integer.class, contractId);
        assertThat(open).isEqualTo(1);

        mockMvc.perform(multipart("/api/contracts/" + contractId + "/client-treatment-info")
                        .param("treatmentScheme", "CLIENT_EQUAL_BALANCED")
                        .param("receivedDate", LocalDate.now().toString())
                        .param("summary", "派遣先の賃金表を受け取った")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        complianceRuleEngine.runForContract(contractId);
        Integer stillOpen = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_finding WHERE contract_id=? "
                        + "AND code='CLIENT_TREATMENT_INFO_MISSING' AND status IN ('OPEN','ACKNOWLEDGED','IN_PROGRESS')",
                Integer.class, contractId);
        assertThat(stillOpen).isZero();
    }

    @Test
    void 説明記録の訂正は元の行を残して履歴で見られる() throws Exception {
        long contractId = insertContract();
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);

        MvcResult created = mockMvc.perform(multipart(
                                "/api/engineers/" + engineerId + "/treatment-explanations")
                        .param("requestedDate", LocalDate.now().minusDays(2).toString())
                        .param("explainedDate", LocalDate.now().minusDays(1).toString())
                        .param("explainerName", "人事担当")
                        .param("content", "待遇の違いを説明した")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        long historyId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(multipart("/api/engineers/" + engineerId
                                + "/treatment-explanations/" + historyId + "/corrections")
                        .param("requestedDate", LocalDate.now().minusDays(2).toString())
                        .param("explainedDate", LocalDate.now().toString())
                        .param("explainerName", "人事担当")
                        .param("content", "待遇の違いと理由を説明した")
                        .param("correctionReason", "説明した日が誤っていた")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.correctionOfId").value(historyId));

        mockMvc.perform(get("/api/engineers/" + engineerId + "/treatment-explanations")
                        .with(asUser(1, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        String originalContent = jdbcTemplate.queryForObject(
                "SELECT content FROM t_treatment_explanation_history WHERE id=?",
                String.class, historyId);
        assertThat(originalContent).isEqualTo("待遇の違いを説明した");
    }

    @Test
    void 協定書ファイルは権限の無い人が直接URLで取れず保存期間内は廃棄申請が拒まれる() throws Exception {
        LocalDate today = LocalDate.now();
        long agreementId = createAgreement(today.minusMonths(6), today.plusMonths(6));
        MockMultipartFile file = new MockMultipartFile(
                "file", "agreement.pdf", MediaType.APPLICATION_PDF_VALUE,
                "%PDF-1.4 test".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/dispatch-management/labor-agreements/" + agreementId + "/file")
                        .file(file).with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        String fileName = jdbcTemplate.queryForObject(
                "SELECT agreement_file_name FROM m_labor_agreement WHERE id=?",
                String.class, agreementId);
        Long documentId = jdbcTemplate.queryForObject(
                "SELECT document_id FROM m_labor_agreement WHERE id=?", Long.class, agreementId);
        assertThat(fileName).isNotBlank();

        // 保存名を直接指定しても権限の無い人は取れない。
        mockMvc.perform(get("/api/files/{fileName}", fileName).with(asUser(2, "営業")))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/files/{fileName}", fileName).with(asUser(3, "マネージャー")))
                .andExpect(status().is4xxClientError());
        // 文書台帳の版downloadも管理者・HRだけ。
        mockMvc.perform(get("/api/documents/" + documentId + "/versions/1/download")
                        .with(asUser(2, "営業")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/documents/" + documentId + "/versions/1/download")
                        .with(asUser(3, "マネージャー")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/documents/" + documentId + "/versions/1/download")
                        .with(asUser(1, "管理者")))
                .andExpect(status().isOk());

        // 保存期間（有効期間終了から3年）内は廃棄申請が拒まれる。
        mockMvc.perform(post("/api/documents/" + documentId + "/disposal")
                        .param("reason", "不要になった")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 協定の末日は協定書の登録後や使用後に早められず延ばすと保存期限も延びる() throws Exception {
        LocalDate today = LocalDate.now();
        LocalDate validFrom = today.minusMonths(6);
        // 登録も使用もしていない協定は直せる
        long unused = createAgreement(validFrom, today.plusMonths(6));
        updateValidTo(unused, validFrom, today.plusMonths(3)).andExpect(status().isOk());

        // 契約で使った協定
        long used = createAgreement(validFrom, today.plusMonths(6));
        insertProfile(insertContract(), "LABOR_AGREEMENT", 1, used);
        updateValidTo(used, validFrom, today.plusMonths(3)).andExpect(status().isBadRequest());

        // 協定書PDFを登録した協定
        long registered = createAgreement(validFrom, today.plusMonths(6));
        mockMvc.perform(multipart("/api/dispatch-management/labor-agreements/" + registered + "/file")
                        .file(new MockMultipartFile("file", "agreement.pdf", MediaType.APPLICATION_PDF_VALUE,
                                "%PDF-1.4 extend".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk());
        updateValidTo(registered, validFrom, today.plusMonths(3)).andExpect(status().isBadRequest());
        updateValidTo(registered, validFrom, today.plusYears(2)).andExpect(status().isOk());
        Map<String, Object> document = jdbcTemplate.queryForMap(
                "SELECT transaction_date, retention_until FROM t_document WHERE id="
                        + "(SELECT document_id FROM m_labor_agreement WHERE id=?)", registered);
        assertThat(String.valueOf(document.get("transaction_date"))).isEqualTo(today.plusYears(2).toString());
        assertThat(String.valueOf(document.get("retention_until")))
                .isEqualTo(today.plusYears(2).plusYears(3).toString());
    }

    private long registerTreatmentInfo(long contractId, String content) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/contracts/" + contractId + "/client-treatment-info")
                        .file(new MockMultipartFile("file", "info.pdf", MediaType.APPLICATION_PDF_VALUE,
                                ("%PDF-1.4 " + content).getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .param("treatmentScheme", "CLIENT_EQUAL_BALANCED")
                        .param("receivedDate", LocalDate.now().toString())
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("documentId").asLong();
    }

    private String retentionUntil(long documentId) {
        return String.valueOf(jdbcTemplate.queryForMap(
                "SELECT retention_until FROM t_document WHERE id=?", documentId).get("retention_until"));
    }

    @Test
    @WithMockUser(username = "1", roles = "管理者")
    void 雇入れ時明示書の雇用主名は要員の所属法人のプロフィールから出る() {
        systemConfigService.put("company.name", "SES株式会社", "test");
        jdbcTemplate.update("DELETE FROM t_issuer_profile WHERE legal_entity_id=990026");
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name) "
                + "VALUES (990026, '架空法人B')");
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, employment_type, status) "
                + "VALUES ('default', 990026, 'entity B engineer', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='entity B engineer'", Long.class);
        try {
            Object target = org.springframework.test.util.AopTestUtils
                    .getTargetObject(complianceDocumentService);
            com.ses.service.compliance.ComplianceDocumentGenerator.TreatmentStatementData data =
                    org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                            target, "hiringTreatmentData", engineerId);
            assertThat(data.employerName()).isEqualTo("架空法人B");
        } finally {
            jdbcTemplate.update("DELETE FROM t_issuer_profile WHERE legal_entity_id=990026");
            jdbcTemplate.update("DELETE FROM t_engineer WHERE id=?", engineerId);
        }
    }

    @Test
    void 契約の終了日を延ばすと受領資料の保存期限も延び短くしても縮まない() throws Exception {
        LocalDate today = LocalDate.now();
        long contractId = insertContract();
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, 1L, 1L);
        long documentId = registerTreatmentInfo(contractId, "extend contract");
        assertThat(retentionUntil(documentId)).isEqualTo(today.plusYears(1).plusYears(3).toString());

        org.springframework.security.core.context.SecurityContextHolder.getContext()
                .setAuthentication(TenantTestSecurity.authentication(1L, "1", "default", "管理者"));
        try {
            changeEndDate(contractId, today.plusYears(2));
            assertThat(retentionUntil(documentId)).isEqualTo(today.plusYears(2).plusYears(3).toString());
            changeEndDate(contractId, today.plusMonths(3));
            assertThat(retentionUntil(documentId)).isEqualTo(today.plusYears(2).plusYears(3).toString());

            // 終了日の無い契約は期限を決めず、終了したときに決める
            long openEnded = insertContract();
            jdbcTemplate.update("UPDATE t_contract SET end_date=NULL WHERE id=?", openEnded);
            long pending = registerTreatmentInfo(openEnded, "open ended");
            assertThat(retentionUntil(pending)).isEqualTo("null");
            changeEndDate(openEnded, today.plusMonths(6));
            assertThat(retentionUntil(pending)).isEqualTo(today.plusMonths(6).plusYears(3).toString());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void changeEndDate(long contractId, LocalDate endDate) {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        com.ses.entity.Contract contract = contractService.getById(contractId);
        contract.setEndDate(endDate);
        contractService.updateWithBusinessRules(contract);
    }

    private org.springframework.test.web.servlet.ResultActions updateValidTo(
            long agreementId, LocalDate validFrom, LocalDate validTo) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        // #1095: 完成済み協定の更新は必須項目を欠くと400になるため、登録時と同じ項目を送る
        // （部分更新で targetScope 等が null に潰れるのも防ぐ）。
        body.put("targetScope", "派遣労働者全員");
        body.put("validFrom", validFrom.toString());
        body.put("validTo", validTo.toString());
        body.put("counterpartyType", "MAJORITY_REPRESENTATIVE");
        body.put("counterpartyName", "代表者 山田");
        body.put("concludedDate", validFrom.toString());
        body.put("notifiedDate", validFrom.toString());
        body.put("notificationMethod", "社内掲示");
        body.put("generalWageFiscalYear", com.ses.service.compliance.TreatmentAccess.currentFiscalYear(validFrom));
        body.put("status", "ACTIVE");
        body.put("version", jdbcTemplate.queryForObject(
                "SELECT version FROM m_labor_agreement WHERE id=?", Integer.class, agreementId));
        return mockMvc.perform(put("/api/dispatch-management/labor-agreements/" + agreementId)
                .with(asUser(1, "管理者")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    @Test
    void まだ始まっていない協定は派遣中の契約で選べず派遣開始までに始まるなら選べる() throws Exception {
        LocalDate today = LocalDate.now();
        long future = createAgreement(today.plusMonths(6), today.plusMonths(18));
        long contractId = insertContract();
        insertProfile(contractId, null, null, null);
        Map<String, Object> payload = payloadFor(contractId);
        payload.put("treatmentScheme", "LABOR_AGREEMENT");
        payload.put("agreementTargetFlag", 1);
        payload.put("laborAgreementId", future);
        payload.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());

        payload.put("dispatchPeriodStart", today.plusMonths(7).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());
    }

    @Test
    void 訂正済みの説明記録は再訂正できず別の要員の契約では登録できない() throws Exception {
        long contractId = insertContract();
        long otherContractId = insertContract();
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);
        String base = "/api/engineers/" + engineerId + "/treatment-explanations";
        String day = LocalDate.now().toString();
        mockMvc.perform(multipart(base).param("requestedDate", day)
                        .param("contractId", String.valueOf(otherContractId))
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isBadRequest());
        MvcResult created = mockMvc.perform(multipart(base).param("requestedDate", day)
                        .param("contractId", String.valueOf(contractId))
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        long first = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        MvcResult corrected = mockMvc.perform(multipart(base + "/" + first + "/corrections")
                        .param("requestedDate", day).param("correctionReason", "理由1")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        long second = objectMapper.readTree(corrected.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        mockMvc.perform(multipart(base + "/" + first + "/corrections")
                        .param("requestedDate", day).param("correctionReason", "理由2")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isConflict());
        // 最新の訂正の行は訂正できる
        mockMvc.perform(multipart(base + "/" + second + "/corrections")
                        .param("requestedDate", day).param("correctionReason", "理由3")
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk());

        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> explanationHistoryMapper.deleteById(first));
    }

    @Test
    void 旧待遇方式の文字は読めるが保存時は選び直しを求める() throws Exception {
        long contractId = insertContract();
        insertProfile(contractId, "協定方式（旧）", 1, null);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.treatmentScheme").value("協定方式（旧）"));

        Map<String, Object> payload = payloadFor(contractId);
        payload.put("treatmentScheme", "協定方式（旧）");
        payload.put("agreementTargetFlag", 1);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void マネージャーと営業の応答に賃金や賞与の値が入らない() throws Exception {
        LocalDate today = LocalDate.now();
        long agreementId = createAgreement(today.minusMonths(6), today.plusMonths(6));
        long contractId = insertContract();
        insertProfile(contractId, "LABOR_AGREEMENT", 1, agreementId);
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(engineer_id, employment_term_type, employment_start_date, valid_from, "
                        + "salary_raise_flag, retirement_allowance_flag, bonus_flag, "
                        + "wage_determination_detail, leave_detail, agreement_target_flag, labor_agreement_id) "
                        + "VALUES (?, 'INDEFINITE', ?, ?, 1, 1, 1, '賃金決定の詳細', '休暇の詳細', 1, ?)",
                engineerId, today.minusYears(1), today.minusYears(1), agreementId);

        // マネージャー: 方式と協定期限だけ。協定の選択自体と賃金・賞与は出ない。
        MvcResult managerProfile = mockMvc.perform(
                        get("/api/contracts/" + contractId + "/compliance-profile")
                                .with(asUser(3, "マネージャー")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.treatmentScheme").value("LABOR_AGREEMENT"))
                .andExpect(jsonPath("$.data.profile.laborAgreementId").doesNotExist())
                .andExpect(jsonPath("$.data.laborAgreementValidTo")
                        .value(today.plusMonths(6).toString()))
                .andReturn();
        assertThat(managerProfile.getResponse().getContentAsString())
                .doesNotContain("賃金決定の詳細", "休暇の詳細");

        MvcResult managerEmployment = mockMvc.perform(
                        get("/api/engineers/" + engineerId + "/dispatch-employment")
                                .with(asUser(3, "マネージャー")))
                .andExpect(status().isOk())
                .andReturn();
        String employmentBody = managerEmployment.getResponse().getContentAsString();
        assertThat(employmentBody).doesNotContain("賃金決定の詳細", "休暇の詳細");
        JsonNode item = objectMapper.readTree(employmentBody).path("data").path("items").get(0);
        assertThat(item.path("agreementTargetFlag").asInt()).isEqualTo(1);
        assertThat(item.path("bonusFlag").isNull() || item.path("bonusFlag").isMissingNode()).isTrue();
        assertThat(item.path("salaryRaiseFlag").isNull()
                || item.path("salaryRaiseFlag").isMissingNode()).isTrue();

        // 営業: 協定対象か否かだけ。方式も協定期限も出ない。雇用条件は参照不可。
        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(2, "営業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.agreementTargetFlag").value(1))
                .andExpect(jsonPath("$.data.profile.treatmentScheme").doesNotExist())
                .andExpect(jsonPath("$.data.laborAgreementValidTo").doesNotExist());
        mockMvc.perform(get("/api/engineers/" + engineerId + "/dispatch-employment")
                        .with(asUser(2, "営業")))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "1", roles = "管理者")
    void 派遣契約が無い人に雇入れ時明示書を作って渡せ文書台帳に出る() throws Exception {
        LocalDate today = LocalDate.now();
        systemConfigService.put("company.name", "SES株式会社", "test");
        long agreementId = createAgreement(today.minusMonths(6), today.plusMonths(6));
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, gender, birth_date, employment_type, status) "
                + "VALUES ('default', 1, 'hiring engineer', '女性', '1995-04-01', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='hiring engineer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(engineer_id, employment_term_type, employment_start_date, valid_from, "
                        + "salary_raise_flag, retirement_allowance_flag, bonus_flag, "
                        + "complaint_handling_detail, explanation_contact_detail, "
                        + "agreement_target_flag, labor_agreement_id) "
                        + "VALUES (?, 'INDEFINITE', ?, ?, 1, 0, 1, '人事部が受け付ける', "
                        + "'人事部（電話 03-0000-0000）', 1, ?)",
                engineerId, today, today, agreementId);
        seedGate();

        // BP の要員は自社で雇用していないため作れない（#1735）
        jdbcTemplate.update("UPDATE t_engineer SET employment_type='BP' WHERE id=?", engineerId);
        mockMvc.perform(post("/api/engineers/" + engineerId + "/hiring-treatment-statements/generate")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentType\":\"HIRING_TREATMENT_STATEMENT\",\"deliveryMethod\":\"PORTAL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("BPの要員には")));
        jdbcTemplate.update("UPDATE t_engineer SET employment_type='正社員' WHERE id=?", engineerId);

        // 必須項目が足りないときは、足りない項目の名前が画面に出る。
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET salary_raise_flag=NULL, bonus_flag=NULL "
                + "WHERE engineer_id=?", engineerId);
        mockMvc.perform(post("/api/engineers/" + engineerId + "/hiring-treatment-statements/generate")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentType\":\"HIRING_TREATMENT_STATEMENT\","
                                + "\"deliveryMethod\":\"PORTAL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("昇給の有無、賞与の有無")));
        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET salary_raise_flag=1, bonus_flag=1 "
                + "WHERE engineer_id=?", engineerId);

        // 外部確認の採用が無いと作れない（#1059 レビュー高1）
        com.ses.test.ComplianceAdoptionFixture.clear(jdbcTemplate);
        mockMvc.perform(post("/api/engineers/" + engineerId + "/hiring-treatment-statements/generate")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentType\":\"HIRING_TREATMENT_STATEMENT\",\"deliveryMethod\":\"PORTAL\"}"))
                .andExpect(status().isConflict());
        clearGateSeed();
        seedGate();

        MvcResult generated = mockMvc.perform(post(
                                "/api/engineers/" + engineerId + "/hiring-treatment-statements/generate")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentType\":\"HIRING_TREATMENT_STATEMENT\","
                                + "\"deliveryMethod\":\"PORTAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        long deliveryId = objectMapper.readTree(generated.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // 契約なし（contract_id が空）で交付記録が作られる。
        Long contractId = jdbcTemplate.queryForObject(
                "SELECT contract_id FROM t_document_delivery WHERE id=?", Long.class, deliveryId);
        assertThat(contractId).isNull();

        mockMvc.perform(get("/api/engineers/" + engineerId + "/hiring-treatment-statements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        mockMvc.perform(post("/api/engineers/" + engineerId
                        + "/hiring-treatment-statements/" + deliveryId + "/confirm").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedAt").exists());
        byte[] pdf = mockMvc.perform(get("/api/engineers/" + engineerId
                        + "/hiring-treatment-statements/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))
                .isEqualTo("%PDF");

        // 文書台帳一覧に日本語名で出て、種類で絞れる。在職中は保存期限が空（#1520）。
        mockMvc.perform(get("/api/documents")
                        .param("documentType", "HIRING_TREATMENT_STATEMENT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].documentType")
                        .value("HIRING_TREATMENT_STATEMENT"))
                .andExpect(jsonPath("$.data.records[0].documentTypeName")
                        .value("雇入れ時の待遇明示書"))
                .andExpect(jsonPath("$.data.records[0].status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.records[0].retentionUntil").isEmpty());
    }

    @Test
    void 必須項目が空の労使協定は登録できず未完成の旧行は契約で選べない() throws Exception {
        LocalDate today = LocalDate.now();
        // #1095: 対象の範囲などが空のままでは登録できない。
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("validFrom", today.toString());
        body.put("validTo", today.plusYears(2).toString());
        body.put("counterpartyType", "MAJORITY_REPRESENTATIVE");
        body.put("status", "ACTIVE");
        mockMvc.perform(post("/api/dispatch-management/labor-agreements")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest());

        // 既に登録されてしまった未完成の行は、契約で新しく選べない。
        jdbcTemplate.update("INSERT INTO m_labor_agreement "
                        + "(tenant_id, valid_from, valid_to, counterparty_type, status) "
                        + "VALUES ('default', ?, ?, 'MAJORITY_REPRESENTATIVE', 'ACTIVE')",
                today.minusMonths(1), today.plusYears(1));
        Long incompleteId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM m_labor_agreement", Long.class);
        long contractId = insertContract();
        insertProfile(contractId, null, null, null);
        Map<String, Object> payload = payloadFor(contractId);
        payload.put("treatmentScheme", "LABOR_AGREEMENT");
        payload.put("agreementTargetFlag", 1);
        payload.put("laborAgreementId", incompleteId);
        payload.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 雇用条件で協定対象でない要員は契約で協定対象にできない() throws Exception {
        LocalDate today = LocalDate.now();
        long agreementId = createAgreement(today.minusMonths(6), today.plusMonths(6));
        long contractId = insertContract();
        insertProfile(contractId, null, null, null);
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);
        // #1096: 雇用条件では協定対象=いいえ。
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(engineer_id, employment_term_type, employment_start_date, valid_from, "
                        + "agreement_target_flag) VALUES (?, 'INDEFINITE', ?, ?, 0)",
                engineerId, today.minusYears(1), today.minusYears(1));
        Map<String, Object> payload = payloadFor(contractId);
        payload.put("treatmentScheme", "LABOR_AGREEMENT");
        payload.put("agreementTargetFlag", 1);
        payload.put("laborAgreementId", agreementId);
        payload.put("dispatchPeriodStart", today.minusDays(30).toString());
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(username = "1", roles = "管理者")
    void 受領確認は受け取った日とメモを記録し二度目は409になる() throws Exception {
        LocalDate today = LocalDate.now();
        long contractId = insertContract();
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT engineer_id FROM t_contract WHERE id=?", Long.class, contractId);
        jdbcTemplate.update("INSERT INTO t_document_delivery "
                        + "(tenant_id, contract_id, engineer_id, document_id, document_type, "
                        + "delivery_method, delivery_status, delivered_at, generation_state) "
                        + "VALUES ('default', ?, ?, 1, 'EMPLOYMENT_CONDITIONS_STATEMENT', "
                        + "'PAPER', 'DELIVERED', CURRENT_TIMESTAMP, 'READY')",
                contractId, engineerId);
        Long deliveryId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_document_delivery", Long.class);
        String url = "/api/engineers/" + engineerId + "/hiring-treatment-statements/"
                + deliveryId + "/confirm";
        // 雇入れ時明示書の行ではないため404（種別の取り違え防止の確認も兼ねる）。
        mockMvc.perform(post(url).with(csrf())).andExpect(status().isNotFound());

        jdbcTemplate.update("UPDATE t_document_delivery SET document_type="
                + "'HIRING_TREATMENT_STATEMENT' WHERE id=?", deliveryId);
        LocalDate received = today.minusDays(3);
        mockMvc.perform(post(url).with(csrf())
                        .param("receivedDate", received.toString())
                        .param("note", "書面で手渡し"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedAt").value(
                        org.hamcrest.Matchers.startsWith(received.toString())))
                .andExpect(jsonPath("$.data.confirmationNote").value("書面で手渡し"));
        // #1092: 古い画面からの二度目は成功扱いにしない。
        mockMvc.perform(post(url).with(csrf())
                        .param("receivedDate", today.toString()))
                .andExpect(status().isConflict());
        // 未来日は受け付けない（未確認の行で確かめる）。
        jdbcTemplate.update("UPDATE t_document_delivery SET confirmed_at=NULL WHERE id=?",
                deliveryId);
        mockMvc.perform(post(url).with(csrf())
                        .param("receivedDate", today.plusDays(1).toString()))
                .andExpect(status().isBadRequest());
    }

    private void seedGate() {
        LocalDate today = LocalDate.now();
        com.ses.entity.ComplianceMappingVersion version = new com.ses.entity.ComplianceMappingVersion();
        version.setMappingCode("G2-MAPPING");
        version.setMappingVersion("MAPPING-2026-10");
        version.setEffectiveFrom(today.minusYears(1));
        version.setEffectiveTo(today.plusYears(1));
        String mappingHash = canonicalizer.computeMappingHash(version, List.of());
        String policyHash = com.ses.test.ComplianceAdoptionFixture.policyHash(canonicalizer);
        jdbcTemplate.update("INSERT INTO m_compliance_mapping_version "
                        + "(tenant_id, mapping_code, mapping_version, mapping_hash, review_policy_hash, "
                        + "effective_from, effective_to, status, active_slot, created_by, version) "
                        + "VALUES ('default', 'G2-MAPPING', 'MAPPING-2026-10', ?, ?, ?, ?, 'ACTIVE', 1, 1, 1)",
                mappingHash, policyHash, today.minusYears(1), today.plusYears(1));
        Long mappingId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_compliance_mapping_version WHERE mapping_code='G2-MAPPING'",
                Long.class);
        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, mappingId);
        jdbcTemplate.update("INSERT INTO t_compliance_mapping_approval_event "
                        + "(tenant_id, mapping_id, mapping_version, mapping_hash, review_policy_hash, "
                        + "assignment_id, workplace_id_snapshot, actor_id, actor_display_name_snapshot, "
                        + "actor_role_snapshot, action, event_chain_id, occurred_at, operation_id, "
                        + "correlation_id, idempotency_key) "
                        + "VALUES ('default', ?, 'MAPPING-2026-10', ?, ?, 1, 1, 1, '管理者', "
                        + "'ROLE_管理者', 'APPROVE', ?, NOW(), ?, ?, ?)",
                mappingId, mappingHash, policyHash,
                UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), "seed-approval-1026-" + UUID.randomUUID());
    }

    @Test
    void 登録時の一般賃金の年度は開始日が属する年度より先を拒み確認記録は追記専用で協定削除後も残る() throws Exception {
        // 開始日が2026-04-01（2026年度）に2027年度を入れると400
        mockMvc.perform(post("/api/dispatch-management/labor-agreements")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(agreementPayload(
                                LocalDate.of(2026, 4, 1), LocalDate.of(2028, 3, 31), 2027))))
                .andExpect(status().isBadRequest());
        // 開始日が2027-01-15（2026年度）に2027年度を入れると400、2026年度なら200
        mockMvc.perform(post("/api/dispatch-management/labor-agreements")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(agreementPayload(
                                LocalDate.of(2027, 1, 15), LocalDate.of(2028, 3, 31), 2027))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/dispatch-management/labor-agreements")
                        .with(asUser(1, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(agreementPayload(
                                LocalDate.of(2027, 1, 15), LocalDate.of(2028, 3, 31), 2026))))
                .andExpect(status().isOk());

        // 有効期間終了から3年以上経過した協定で確認記録を追記専用で確認し、協定削除後も記録が残ることを確認する
        LocalDate today = LocalDate.now();
        LocalDate oldFrom = today.minusYears(5);
        LocalDate oldTo = today.minusYears(3).minusDays(1);
        long expiredId = createAgreement(oldFrom, oldTo);
        int oldFiscalYear = com.ses.service.compliance.TreatmentAccess.currentFiscalYear(oldFrom);
        recordWageCheck(expiredId, oldFiscalYear, "EQUAL_OR_ABOVE", false, 1, "管理者")
                .andExpect(status().isOk());
        Long checkId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_labor_agreement_wage_check WHERE labor_agreement_id=?",
                Long.class, expiredId);
        com.ses.entity.LaborAgreementWageCheck entity = new com.ses.entity.LaborAgreementWageCheck();
        entity.setId(checkId);
        entity.setResult("BELOW");
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> wageCheckMapper.deleteById(checkId));
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> wageCheckMapper.updateById(entity));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/dispatch-management/labor-agreements/" + expiredId)
                        .with(asUser(1, "管理者")).with(csrf()))
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted_flag FROM m_labor_agreement WHERE id=?", Integer.class, expiredId))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted_flag FROM t_labor_agreement_wage_check WHERE id=?", Integer.class, checkId))
                .isZero();
    }

    private Map<String, Object> agreementPayload(LocalDate validFrom, LocalDate validTo, int generalWageFiscalYear) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("targetScope", "派遣労働者全員");
        body.put("validFrom", validFrom.toString());
        body.put("validTo", validTo.toString());
        body.put("counterpartyType", "MAJORITY_REPRESENTATIVE");
        body.put("counterpartyName", "代表者 山田");
        body.put("concludedDate", validFrom.toString());
        body.put("notifiedDate", validFrom.toString());
        body.put("notificationMethod", "社内掲示");
        body.put("generalWageFiscalYear", generalWageFiscalYear);
        body.put("status", "ACTIVE");
        return body;
    }
}
