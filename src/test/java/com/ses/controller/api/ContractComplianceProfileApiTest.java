package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T063 A1: 契約compliance profile APIのrole別field mask・full DTO保存・validation（L1〜L3）。
 *  - 管理者/HR: 全field（P0_FULL）
 *  - マネージャー: sensitiveFieldはmask（P1_MASK）。sensitive変更reject・省略=現値維持
 *  - 営業: 限定fieldのみ（P2_LIMITED）。書き込みは403
 *  - findingsはcomplianceMenu権限（canViewCompliance）を持つロールのみ返る
 *  - full DTO（key欠落400）、楽観ロック（version 409）、format validation
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class ContractComplianceProfileApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private com.ses.service.compliance.ComplianceSnapshotWriter snapshotWriter;

    @Autowired
    private com.ses.mapper.ContractMapper contractMapper;

    @Autowired
    private com.ses.mapper.ContractComplianceProfileMapper profileMapper;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        // マネージャーテスト: 組織scopeフルアクセス（契約detail/保存を組織scopeで遮断しない）
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    /** 保存DTOの全編集可能key（version含む）。省略rejectの検証とfull payload構築に使用する。 */
    private static final List<String> SENSITIVE_KEYS = List.of(
            "dispatchFeeAmount", "dispatchFeeBasis", "dispatchFeeCurrency",
            "benefitsDetail", "benefitsProvidedFlag",
            "laborAgreementId",
            "socialInsuranceProcedureIncompleteReason",
            "healthInsuranceStatus", "healthInsuranceMissingReason", "healthInsuranceExpectedDate",
            "pensionInsuranceStatus", "pensionInsuranceMissingReason", "pensionInsuranceExpectedDate",
            "employmentInsuranceStatus", "employmentInsuranceMissingReason", "employmentInsuranceExpectedDate",
            "sourceComplaintContactDepartment", "sourceComplaintContactTitle",
            "sourceComplaintContactName", "sourceComplaintContactPhone",
            "clientComplaintContactDepartment", "clientComplaintContactTitle",
            "clientComplaintContactName", "clientComplaintContactPhone",
            "employmentStabilityPreference",
            "complaintHandlingDetail", "contractTerminationStabilityDetail",
            "disputePreventionDetail",
            "limitationExemptionType", "limitationExemptionDetail", "limitationExemptionBasis",
            "limitationExemptionFrom", "limitationExemptionTo");

    /** 保存DTOの全編集可能key（version含む）。省略rejectの検証とfull payload構築に使用する。 */
    private static final List<String> EDITABLE_KEYS = List.of(
            "contractTypeDetail", "workplaceId", "workplaceUnitId", "dispatchOfficeId",
            "businessClassificationCode",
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
            "holidayWorkDetail",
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
            "dispatchPeriodStart", "dispatchPeriodEnd", "breakDetails");

    @Test
    @WithMockUser(roles = "管理者")
    void 管理者はprofile全fieldを取得できる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.maskLevel").value("FULL"))
                .andExpect(jsonPath("$.data.canEdit").value(true))
                // #868: BP注文書ボタンの表示判定用に原価閲覧可否を返す
                .andExpect(jsonPath("$.data.canViewCost").value(true))
                .andExpect(jsonPath("$.data.profile.workDescription").value("業務委託開発"))
                .andExpect(jsonPath("$.data.profile.dispatchFeeAmount").value(10000))
                .andExpect(jsonPath("$.data.profile.healthInsuranceStatus").value("加入済み"))
                .andExpect(jsonPath("$.data.profile.sourceComplaintContactName").value("苦情窓口A"));
    }

    @Test
    @WithMockUser(roles = "HR")
    void HRも全fieldを取得できる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maskLevel").value("FULL"))
                // #868: HRは原価閲覧権限が無いためBP注文書の発行・PDFボタンは出さない
                .andExpect(jsonPath("$.data.canViewCost").value(false))
                .andExpect(jsonPath("$.data.profile.dispatchFeeAmount").value(10000));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーはsensitiveFieldがmaskされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maskLevel").value("MASK"))
                .andExpect(jsonPath("$.data.profile.workDescription").value("業務委託開発"))
                .andExpect(jsonPath("$.data.profile.dispatchFeeAmount").doesNotExist())
                .andExpect(jsonPath("$.data.profile.healthInsuranceStatus").doesNotExist())
                .andExpect(jsonPath("$.data.profile.benefitsDetail").doesNotExist())
                .andExpect(jsonPath("$.data.profile.sourceComplaintContactName").doesNotExist())
                .andExpect(jsonPath("$.data.profile.workplaceLimitationDate").value("2029-01-01"));
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業は契約遂行に必要な限定fieldのみ見える() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maskLevel").value("LIMITED"))
                .andExpect(jsonPath("$.data.canEdit").value(false))
                .andExpect(jsonPath("$.data.profile.workDescription").value("業務委託開発"))
                .andExpect(jsonPath("$.data.profile.workplaceLimitationDate").value("2029-01-01"))
                .andExpect(jsonPath("$.data.profile.dispatchFeeAmount").doesNotExist())
                .andExpect(jsonPath("$.data.profile.healthInsuranceStatus").doesNotExist())
                .andExpect(jsonPath("$.data.profile.employmentStabilityPreference").doesNotExist())
                .andExpect(jsonPath("$.data.profile.retentionDueDate").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void findingsはcomplianceMenu権限を持つロールのみ返る() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        insertFinding(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.findings.length()").value(1))
                .andExpect(jsonPath("$.data.findings[0].code").value("MISSING_COMMAND_PERSON"));
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業にはfindingsが返らない() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        insertFinding(contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.findings.length()").value(0));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void PUTでfullDTOを保存するとversionが増え再取得で反映される() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("workDescription", "更新後の業務内容");
        payload.put("dispatchFeeAmount", 12000);

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.profile.version").value(1))
                .andExpect(jsonPath("$.data.profile.workDescription").value("更新後の業務内容"))
                .andExpect(jsonPath("$.data.profile.dispatchFeeAmount").value(12000));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void keyを省略したPUTは400でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.remove("workDescription");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業はPUTできない() throws Exception {
        long contractId = insertDispatchContract();

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(fullPayload())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーはsensitiveFieldを変更すると403でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("workDescription", "業務委託開発");
        payload.put("dispatchFeeAmount", 99999);

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーはsensitiveを省略して保存すると現値維持される() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        SENSITIVE_KEYS.forEach(payload::remove);
        payload.put("workDescription", "マネージャーによる更新");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.workDescription").value("マネージャーによる更新"));

        // sensitiveFieldはDBに現値が残っている（マネージャーには見えないがDBでは保持されている）
        java.math.BigDecimal fee = jdbcTemplate.queryForObject(
                "SELECT dispatch_fee_amount FROM t_contract_compliance_profile WHERE contract_id=?",
                java.math.BigDecimal.class, contractId);
        assertEquals(10000, fee.intValue());
        String insurance = jdbcTemplate.queryForObject(
                "SELECT health_insurance_status FROM t_contract_compliance_profile WHERE contract_id=?",
                String.class, contractId);
        assertEquals("加入済み", insurance);
    }

    /** #1194: profileが無い契約でも、マネージャーは待遇方式・協定対象を省略して保存できる（403にしない）。 */
    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーはprofileが無い契約でも待遇方式を省略して保存できる() throws Exception {
        long contractId = insertDispatchContract();

        Map<String, Object> payload = fullPayload();
        SENSITIVE_KEYS.forEach(payload::remove);
        payload.remove("treatmentScheme");
        payload.remove("agreementTargetFlag");
        payload.put("workDescription", "マネージャーによる新規保存");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.workDescription").value("マネージャーによる新規保存"));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 存在しない契約は404になる() throws Exception {
        mockMvc.perform(get("/api/contracts/999999/compliance-profile"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void versionが一致しないPUTは409でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 99);

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 派遣期間が逆転しているPUTは400でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("dispatchPeriodStart", "2026-12-31");
        payload.put("dispatchPeriodEnd", "2026-01-01");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 存在しないworkplaceを指定したPUTは400でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("workplaceId", 999999);

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void UIが実際に送るpayloadで保存できるdata_keyとDTOの同期回帰_R12_P1_01() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        // 画面テンプレートの data-key 属性と同一のkeyセットだけでPUTし、missingFields 400にならないこと。
        // （retentionDueDate/legalHoldFlagはserver管理のためDTOに含まれない＝UIも送らない）
        List<String> uiKeys = readTemplateDataKeys();
        assertThat(uiKeys).doesNotContain("retentionDueDate", "legalHoldFlag");

        Map<String, Object> payload = new LinkedHashMap<>();
        uiKeys.forEach(key -> payload.put(key, null));
        // 休憩（複数可）はdata-keyではなく行入力からbreakDetailsで送る（#1024）。
        payload.put("breakDetails", List.of());
        payload.put("version", 0);
        payload.put("workDescription", "UIから保存");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.profile.workDescription").value("UIから保存"));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 他顧客の担当者を指定したPUTは400でrejectされる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        long otherCustomerId = insertOtherCustomerAndContact();

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("commandPersonContactId", otherCustomerId);

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 文字列上限超過と14桁派遣料金のPUTは500ではなく項目別400でrejectされる_575() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        Map<String, Object> tooLong = fullPayload();
        tooLong.put("version", 0);
        tooLong.put("contractTypeDetail", "あ".repeat(250));
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(tooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("契約形態詳細は50文字以内")));

        Map<String, Object> fee = fullPayload();
        fee.put("version", 0);
        fee.put("dispatchFeeAmount", new java.math.BigDecimal("99999999999999"));
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(fee)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("派遣料金は整数部12桁")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 詳細は担当者と36協定の選択肢を氏名と有効期間で返す_576() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT customer_id FROM t_contract WHERE id=?", Long.class, contractId);
        jdbcTemplate.update("INSERT INTO t_customer_contact (customer_id, name, department, valid_from) "
                + "VALUES (?, '顧客担当者A', '開発部', '2026-01-01')", customerId);
        jdbcTemplate.update("INSERT INTO m_overtime_agreement (legal_entity_id, valid_from, valid_to) "
                + "VALUES (1, '2026-04-01', '2027-03-31')");

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerContacts[?(@.name == '顧客担当者A（開発部）')]").exists())
                .andExpect(jsonPath("$.data.dispatchResponsibleUsers").isArray())
                .andExpect(jsonPath("$.data.overtimeAgreements[?(@.name == '2026-04-01 – 2027-03-31')]").exists());
    }


    @Test
    @WithMockUser(roles = "管理者")
    void 他事業所の組織単位や他顧客の就業事業所や存在しない派遣元事業所は400になる() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='cpp workplace'", Long.class);
        // 他顧客の就業事業所＋その組織単位
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('cpp other workplace customer')");
        Long otherCustomerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='cpp other workplace customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (customer_id, name) VALUES (?, 'other workplace')", otherCustomerId);
        Long otherWorkplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='other workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace_unit (workplace_id, name) VALUES (?, '他事業所の組織単位')",
                otherWorkplaceId);
        Long otherUnitId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace_unit WHERE name='他事業所の組織単位'", Long.class);

        // 他事業所の組織単位
        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("workplaceId", workplaceId);
        payload.put("workplaceUnitId", otherUnitId);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());

        // 就業事業所未選択で組織単位だけ指定
        payload = fullPayload();
        payload.put("version", 0);
        payload.put("workplaceUnitId", otherUnitId);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());

        // 他顧客の就業事業所
        payload = fullPayload();
        payload.put("version", 0);
        payload.put("workplaceId", otherWorkplaceId);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());

        // 存在しない派遣元事業所
        payload = fullPayload();
        payload.put("version", 0);
        payload.put("dispatchOfficeId", 999999);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 派遣元事業所が1件だけなら保存時に既定で入り選択肢に出る() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("INSERT INTO m_dispatch_office (name, license_number) VALUES ('cpp dispatch office', '派13-000000')");
        Long officeId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name='cpp dispatch office'", Long.class);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='cpp workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace_unit (workplace_id, name) VALUES (?, 'cpp unit')", workplaceId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchOffices[?(@.name == 'cpp dispatch office')]").exists())
                .andExpect(jsonPath("$.data.workplaceUnits[?(@.name == 'cpp unit')]").exists())
                .andExpect(jsonPath("$.data.workplaces[?(@.name =~ /cpp workplace.*/)]").exists());

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("workplaceId", workplaceId);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.dispatchOfficeId").value(officeId.intValue()));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 保険を未提出にして理由や提出予定日が空だと項目名入りの400になる_1021() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);

        // 理由なし
        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("healthInsuranceStatus", "NOT_SUBMITTED");
        payload.put("healthInsuranceExpectedDate", "2026-05-01");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        org.hamcrest.Matchers.containsString("健康保険が未提出の場合は未提出の理由")));

        // 提出予定日なし
        payload = fullPayload();
        payload.put("version", 0);
        payload.put("pensionInsuranceStatus", "NOT_SUBMITTED");
        payload.put("pensionInsuranceMissingReason", "加入義務なし");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        org.hamcrest.Matchers.containsString("厚生年金が未提出の場合は提出予定日")));

        // 理由と提出予定日があれば保存でき、加入義務なしも未提出＋理由で記録できる
        payload = fullPayload();
        payload.put("version", 0);
        payload.put("employmentInsuranceStatus", "NOT_SUBMITTED");
        payload.put("employmentInsuranceMissingReason", "加入義務なし");
        payload.put("employmentInsuranceExpectedDate", "2026-05-01");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.employmentInsuranceStatus").value("NOT_SUBMITTED"))
                .andExpect(jsonPath("$.data.profile.employmentInsuranceMissingReason").value("加入義務なし"));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 自由入力の既存保険値は読めるがそのまま保存できず選び直しが要る_1021() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId); // health_insurance_status='加入済み'（自由入力の既存値）

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.healthInsuranceStatus").value("加入済み"));

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("healthInsuranceStatus", "加入済み");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        org.hamcrest.Matchers.containsString("健康保険の届出は提出済みか未提出かを選択し直して")));

        // 選び直せば保存できる。提出済みにした保険の理由・提出予定日は残らない。
        payload.put("healthInsuranceStatus", "SUBMITTED");
        payload.put("healthInsuranceMissingReason", "古い理由");
        payload.put("healthInsuranceExpectedDate", "2026-05-01");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.healthInsuranceStatus").value("SUBMITTED"))
                .andExpect(jsonPath("$.data.profile.healthInsuranceMissingReason").doesNotExist())
                .andExpect(jsonPath("$.data.profile.healthInsuranceExpectedDate").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 契約と違う法人の派遣元事業所は選択肢に出ず保存は400で既定は同じ法人から入る() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("UPDATE t_contract SET legal_entity_id = 1 WHERE id = ?", contractId);
        jdbcTemplate.update("INSERT INTO m_dispatch_office (name, legal_entity_id, default_flag) VALUES "
                + "('cpp other entity office', 987102020, 1), ('cpp same office', 1, 0), ('cpp default office', 1, 1)");
        Long otherId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name='cpp other entity office'", Long.class);
        Long defaultId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name='cpp default office'", Long.class);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchOffices[?(@.name == 'cpp same office')]").exists())
                .andExpect(jsonPath("$.data.dispatchOffices[?(@.name == 'cpp other entity office')]").doesNotExist());

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("dispatchOfficeId", otherId);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());

        payload.put("dispatchOfficeId", null);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.dispatchOfficeId").value(defaultId.intValue()));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャー保存で未提出の保険の理由と提出予定日が消えない_1021() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("UPDATE t_contract_compliance_profile SET health_insurance_status='NOT_SUBMITTED', "
                + "health_insurance_missing_reason='手続中', health_insurance_expected_date='2026-05-01' "
                + "WHERE contract_id=?", contractId);

        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        SENSITIVE_KEYS.forEach(payload::remove);
        payload.put("workDescription", "マネージャーによる更新");

        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());

        // 隠れた保険の値（状態・理由・提出予定日）はDBに残っている（#842再発防止）
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT health_insurance_status, health_insurance_missing_reason, "
                        + "health_insurance_expected_date FROM t_contract_compliance_profile WHERE contract_id=?",
                contractId);
        assertEquals("NOT_SUBMITTED", row.get("health_insurance_status"));
        assertEquals("手続中", row.get("health_insurance_missing_reason"));
        assertEquals("2026-05-01", String.valueOf(row.get("health_insurance_expected_date")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 無期から有期へ直すと対象外の理由を印字せず保存で空になる_1025() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(engineer_id, employment_term_type, employment_start_date, valid_from) "
                + "VALUES ((SELECT engineer_id FROM t_contract WHERE id=?), 'INDEFINITE', '2025-01-01', '2025-01-01')",
                contractId);
        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.limitationExemptionType").value("INDEFINITE_EMPLOYMENT"));
        assertEquals("INDEFINITE_EMPLOYMENT", printed(contractId).limitationExemptionType());

        jdbcTemplate.update("UPDATE t_engineer_dispatch_employment SET employment_term_type='FIXED_TERM', "
                + "employment_end_date='2026-12-31' WHERE engineer_id="
                + "(SELECT engineer_id FROM t_contract WHERE id=?)", contractId);
        // profileに古い理由が残っていても、帳票の印字値には入れない
        assertEquals(null, printed(contractId).limitationExemptionType());
        assertEquals(null, printed(contractId).limitationExemptionBasis());

        // 画面は保存済みの理由をそのまま送る。拒まずに理由と根拠を空にする
        payload.put("version", 1);
        payload.put("limitationExemptionType", "INDEFINITE_EMPLOYMENT");
        payload.put("limitationExemptionBasis", "雇用条件の登録（無期）");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());
        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT limitation_exemption_type, "
                + "limitation_exemption_basis FROM t_contract_compliance_profile WHERE contract_id=?", contractId);
        assertEquals(null, row.get("limitation_exemption_type"));
        assertEquals(null, row.get("limitation_exemption_basis"));

        // 自動の理由を手で新しく選ぶ保存は、これまでどおり拒む
        payload.put("version", 2);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 勤務時間の外の休憩と重なる休憩は理由の分かる400で断る() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        String url = "/api/contracts/" + contractId + "/compliance-profile";

        // 9:00-18:00 に対して 19:00-20:00 と 8:00-8:30 は勤務の外（#1078）
        for (java.util.List<java.util.Map<String, Integer>> breaks : java.util.List.of(
                java.util.List.of(java.util.Map.of("startMinute", 19 * 60, "endMinute", 20 * 60)),
                java.util.List.of(java.util.Map.of("startMinute", 8 * 60, "endMinute", 8 * 60 + 30)))) {
            Map<String, Object> payload = fullPayload();
            payload.put("version", 0);
            payload.put("workStartMinute", 9 * 60);
            payload.put("workEndMinute", 18 * 60);
            payload.put("workSpanNextDayFlag", 0);
            payload.put("breakDetails", breaks);
            mockMvc.perform(put(url).with(csrf()).contentType("application/json")
                            .content(objectMapper.writeValueAsString(payload)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("勤務時間の外")));
        }

        // 夜勤 22:00-翌6:00 に対して昼12:00の休憩も勤務の外
        Map<String, Object> night = fullPayload();
        night.put("version", 0);
        night.put("workStartMinute", 22 * 60);
        night.put("workEndMinute", 6 * 60);
        night.put("workSpanNextDayFlag", 1);
        night.put("breakDetails", java.util.List.of(
                java.util.Map.of("startMinute", 12 * 60, "endMinute", 13 * 60)));
        mockMvc.perform(put(url).with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(night)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("勤務時間の外")));

        // 休憩どうしの重なりは、範囲の文言ではなく重なりと分かる文言で断る
        Map<String, Object> overlap = fullPayload();
        overlap.put("version", 0);
        overlap.put("workStartMinute", 9 * 60);
        overlap.put("workEndMinute", 18 * 60);
        overlap.put("workSpanNextDayFlag", 0);
        overlap.put("breakDetails", java.util.List.of(
                java.util.Map.of("startMinute", 12 * 60, "endMinute", 13 * 60),
                java.util.Map.of("startMinute", 12 * 60 + 30, "endMinute", 13 * 60 + 30)));
        mockMvc.perform(put(url).with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(overlap)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("重なっています")));

        // 終業ちょうどに終わる休憩と、夜勤の深夜の休憩は保存できる
        Map<String, Object> valid = fullPayload();
        valid.put("version", 0);
        valid.put("workStartMinute", 9 * 60);
        valid.put("workEndMinute", 18 * 60);
        valid.put("workSpanNextDayFlag", 0);
        valid.put("breakDetails", java.util.List.of(
                java.util.Map.of("startMinute", 12 * 60, "endMinute", 13 * 60),
                java.util.Map.of("startMinute", 17 * 60 + 30, "endMinute", 18 * 60)));
        mockMvc.perform(put(url).with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(valid)))
                .andExpect(status().isOk());

        Map<String, Object> nightValid = fullPayload();
        nightValid.put("version", 1);
        nightValid.put("workStartMinute", 22 * 60);
        nightValid.put("workEndMinute", 6 * 60);
        nightValid.put("workSpanNextDayFlag", 1);
        nightValid.put("breakDetails", java.util.List.of(
                java.util.Map.of("startMinute", 2 * 60, "endMinute", 3 * 60)));
        mockMvc.perform(put(url).with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(nightValid)))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 派遣の途中で60歳になった契約を保存しても手入力の対象外の理由と根拠が消えない_1518() throws Exception {
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate start = today.minusMonths(2);
        java.time.LocalDate end = today.plusMonths(4);
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("UPDATE t_contract SET start_date=?, end_date=? WHERE id=?", start, end, contractId);
        jdbcTemplate.update("UPDATE t_engineer SET birth_date=? "
                        + "WHERE id=(SELECT engineer_id FROM t_contract WHERE id=?)",
                today.minusYears(60).minusDays(10), contractId);
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                        + "(engineer_id, employment_term_type, employment_start_date, employment_end_date, valid_from, valid_to) "
                        + "VALUES ((SELECT engineer_id FROM t_contract WHERE id=?), 'FIXED_TERM', ?, ?, ?, ?)",
                contractId, start, end, start, end);
        jdbcTemplate.update("UPDATE t_contract_compliance_profile "
                        + "SET limitation_exemption_type='FIXED_TERM_PROJECT', "
                        + "limitation_exemption_basis='有期プロジェクトの根拠' "
                        + "WHERE contract_id=?",
                contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.limitationAssessment.exempt").value(true))
                .andExpect(jsonPath("$.data.limitationAssessment.exemptionAutomatic").value(true))
                .andExpect(jsonPath("$.data.limitationAssessment.exemptionType").value("AGE_60_OR_OVER"))
                .andExpect(jsonPath("$.data.limitationAssessment.exemptDuringDispatch").value(true));

        // 画面は自動判定の理由と根拠をそのまま送り返す。手入力の理由と根拠は上書きしない。
        Map<String, Object> payload = fullPayload();
        payload.put("version", 0);
        payload.put("limitationExemptionType", "AGE_60_OR_OVER");
        payload.put("limitationExemptionBasis", "生年月日（派遣の途中で60歳以上）");
        payload.put("workDescription", "更新後業務");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.limitationAssessment.exemptionType").value("AGE_60_OR_OVER"));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT limitation_exemption_type, limitation_exemption_basis "
                        + "FROM t_contract_compliance_profile WHERE contract_id=?",
                contractId);
        assertEquals("FIXED_TERM_PROJECT", row.get("limitation_exemption_type"));
        assertEquals("有期プロジェクトの根拠", row.get("limitation_exemption_basis"));

        // 別の手入力の理由を選んで根拠を空にした場合は400で拒み、保存値は変えない。
        payload.put("version", 1);
        payload.put("limitationExemptionType", "LOW_FREQUENCY_WORK");
        payload.put("limitationExemptionBasis", "");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
        Map<String, Object> afterInvalid = jdbcTemplate.queryForMap(
                "SELECT limitation_exemption_type, limitation_exemption_basis "
                        + "FROM t_contract_compliance_profile WHERE contract_id=?",
                contractId);
        assertEquals("FIXED_TERM_PROJECT", afterInvalid.get("limitation_exemption_type"));
        assertEquals("有期プロジェクトの根拠", afterInvalid.get("limitation_exemption_basis"));

        // 別の手入力の理由を根拠付きで送れば更新できる。
        payload.put("limitationExemptionBasis", "月8日勤務");
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());
        Map<String, Object> afterManual = jdbcTemplate.queryForMap(
                "SELECT limitation_exemption_type, limitation_exemption_basis "
                        + "FROM t_contract_compliance_profile WHERE contract_id=?",
                contractId);
        assertEquals("LOW_FREQUENCY_WORK", afterManual.get("limitation_exemption_type"));
        assertEquals("月8日勤務", afterManual.get("limitation_exemption_basis"));

        // 「対象外ではない」（空）で保存したときは手入力の理由を消し、自動判定の理由になる。
        payload.put("version", 2);
        payload.put("limitationExemptionType", null);
        payload.put("limitationExemptionBasis", null);
        mockMvc.perform(put("/api/contracts/" + contractId + "/compliance-profile")
                        .with(csrf()).contentType("application/json")
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk());
        Map<String, Object> afterClear = jdbcTemplate.queryForMap(
                "SELECT limitation_exemption_type, limitation_exemption_basis "
                        + "FROM t_contract_compliance_profile WHERE contract_id=?",
                contractId);
        assertEquals("AGE_60_OR_OVER", afterClear.get("limitation_exemption_type"));
        assertEquals("生年月日（派遣の途中で60歳以上）", afterClear.get("limitation_exemption_basis"));
    }

    @Test
    void 派遣先変更通知の指摘は管理者とHR以外へ項目名を伏せて返す_1518() throws Exception {
        long contractId = insertDispatchContract();
        insertProfile(contractId);
        jdbcTemplate.update("INSERT INTO t_compliance_finding "
                        + "(tenant_id, contract_id, code, severity, status, condition_fingerprint) "
                        + "VALUES ('default', ?, 'CLIENT_NOTICE_CHANGE_REQUIRED', 'WARNING', 'OPEN', 'AGE_OVER_60')",
                contractId);

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(com.ses.test.TenantTestSecurity.authentication(
                                        1L, "admin", "default", "管理者"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.findings[0].code").value("CLIENT_NOTICE_CHANGE_REQUIRED"))
                .andExpect(jsonPath("$.data.findings[0].conditionFingerprint").value("AGE_OVER_60"));

        mockMvc.perform(get("/api/contracts/" + contractId + "/compliance-profile")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(com.ses.test.TenantTestSecurity.authentication(
                                        2L, "manager", "default", "マネージャー"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.findings[0].code").value("CLIENT_NOTICE_CHANGE_REQUIRED"))
                .andExpect(jsonPath("$.data.findings[0].conditionFingerprint").value(org.hamcrest.Matchers.nullValue()));
    }

    private com.ses.service.compliance.ComplianceSnapshotWriter.PrintedValues printed(long contractId) {
        return snapshotWriter.resolvePrintedValues(contractMapper.selectById(contractId),
                profileMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                        com.ses.entity.ContractComplianceProfile>()
                        .eq(com.ses.entity.ContractComplianceProfile::getContractId, contractId)));
    }

    // ===== データ準備 =====

    private long insertDispatchContract() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('cpp customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='cpp customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) VALUES ('cpp engineer', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='cpp engineer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES ('cpp project', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='cpp project'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                + "(engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, selling_price, cost_price) "
                + "VALUES (?, ?, ?, '派遣', '2026-01-01', '2026-12-31', '稼動中', 100, 50)", engineerId, projectId, customerId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
    }

    private void insertProfile(long contractId) {
        jdbcTemplate.update("INSERT INTO m_workplace (customer_id, name, organization_unit) "
                + "VALUES ((SELECT customer_id FROM t_contract WHERE id=?), 'cpp workplace', '開発部')", contractId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='cpp workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                + "(tenant_id, contract_id, workplace_id, work_description, workplace_limitation_date, organization_limitation_date, "
                + "dispatch_fee_amount, health_insurance_status, benefits_detail, source_complaint_contact_name) "
                + "VALUES ('default', ?, ?, '業務委託開発', '2029-01-01', '2027-01-01', 10000, '加入済み', '借上社宅', '苦情窓口A')",
                contractId, workplaceId);
    }

    private void insertFinding(long contractId) {
        jdbcTemplate.update("INSERT INTO t_compliance_finding "
                + "(tenant_id, contract_id, code, severity, status, condition_fingerprint) "
                + "VALUES ('default', ?, 'MISSING_COMMAND_PERSON', 'WARNING', 'OPEN', 'command-person')", contractId);
    }

    /** 他顧客＋他顧客の担当者を挿入し、そのcontact idを返す。 */
    private long insertOtherCustomerAndContact() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('cpp other customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='cpp other customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_customer_contact (customer_id, name, valid_from) "
                + "VALUES (?, '他顧客担当者', '2026-01-01')", customerId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_customer_contact WHERE customer_id=?", Long.class, customerId);
    }

    /** 画面テンプレートの data-key 属性一覧を抽出する（UI payloadとAPI必須keyの同期回帰）。 */
    private List<String> readTemplateDataKeys() throws java.io.IOException {
        String html = new org.springframework.core.io.ClassPathResource(
                "templates/contract/detail.html").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("data-key=\"([^\"]+)\"").matcher(html);
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        assertThat(keys).as("テンプレートにdata-keyが存在すること").isNotEmpty();
        return new java.util.ArrayList<>(keys);
    }

    /** 全編集可能keyを含むfull payload（値はnull）。テストごとに上書きして使う。 */
    private Map<String, Object> fullPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        EDITABLE_KEYS.forEach(key -> payload.put(key, null));
        payload.put("breakDetails", List.of());
        payload.put("version", null);
        return payload;
    }
}
