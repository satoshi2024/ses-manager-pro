package com.ses.controller.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 労働条件台帳・通知書・雇用契約期限API（#1257〜#1259）。
 * 版の決まり、BP拒否、候補者、移行、重なり、派遣との食い違い、
 * マネージャーの賃金マスク、営業403、通知書交付と受領、期限一覧。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class LaborConditionApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    private long insertEngineer(String employmentType) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', '労働条件確認用要員', ?, 'Bench')", employmentType);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_engineer WHERE full_name='労働条件確認用要員'", Long.class);
    }

    private long insertCandidate(String stage) {
        jdbcTemplate.update("INSERT INTO t_candidate (tenant_id, name, contact_email, current_stage) "
                + "VALUES ('default', '労働条件確認用候補者', 'candidate@example.com', ?)", stage);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_candidate WHERE name='労働条件確認用候補者'", Long.class);
    }

    private String fullBody(String targetField, long targetId, String reason) {
        return "{"
                + "\"" + targetField + "\":" + targetId + ","
                + "\"revisionReason\":\"" + reason + "\","
                + "\"contractConclusionDate\":\"2026-03-15\","
                + "\"effectiveFrom\":\"2026-04-01\",\"effectiveTo\":\"2027-03-31\","
                + "\"termType\":\"FIXED_TERM\","
                + "\"contractStartDate\":\"2026-04-01\",\"contractEndDate\":\"2027-03-31\","
                + "\"continuousStartDate\":\"2026-04-01\","
                + "\"probationFlag\":0,"
                + "\"renewalType\":\"POSSIBLE\",\"renewalCriteria\":\"業務量と勤務成績\","
                + "\"renewalLimitType\":\"NONE\","
                + "\"workplaceInitial\":\"本社\",\"workplaceScope\":\"会社の定める事業所\","
                + "\"jobInitial\":\"システム開発\",\"jobScope\":\"会社の定める業務\","
                + "\"workStartTime\":\"09:00\",\"workEndTime\":\"18:00\",\"breakMinutes\":60,"
                + "\"workStyle\":\"FIXED\",\"weeklyScheduledHours\":40,\"overtimeFlag\":1,"
                + "\"overtimeDetail\":\"月20時間程度\",\"holidaysDetail\":\"土日祝\","
                + "\"leaveDetail\":\"年次有給休暇\","
                + "\"wageType\":\"MONTHLY\",\"wageAmount\":400000,"
                + "\"overtimePremiumRate\":25,\"holidayPremiumRate\":35,\"lateNightPremiumRate\":25,"
                + "\"wageClosingDay\":\"月末\",\"wagePaymentDay\":\"翌月25日\","
                + "\"wagePaymentMethod\":\"銀行振込\",\"deductionFlag\":1,"
                + "\"deductionDetail\":\"社会保険料等\",\"salaryRaiseFlag\":1,\"bonusFlag\":1,"
                + "\"retirementAllowanceFlag\":1,\"retirementAge\":65,"
                + "\"resignationNoticeDays\":30,\"dismissalGroundsDetail\":\"就業規則による\","
                + "\"socialInsuranceDetail\":\"健康保険・厚生年金\","
                + "\"employmentInsuranceDetail\":\"雇用保険\","
                + "\"consultationContactDetail\":\"人事部\","
                + "\"explanationRequestContactDetail\":\"人事部長\","
                + "\"workRulesLocation\":\"社内ポータル\","
                + "\"allowances\":[{\"name\":\"通勤手当\",\"amount\":10000,"
                + "\"calculationMethod\":\"実費\"}]}";
    }

    private long createAndConfirm(String body) throws Exception {
        String created = mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();
        mockMvc.perform(post("/api/labor-conditions/" + id + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        return id;
    }

    @Test
    @WithMockUser(roles = "HR")
    void 正社員と契約社員に登録確定できBPには登録できない() throws Exception {
        long regular = insertEngineer("正社員");
        createAndConfirm(fullBody("engineerId", regular, "HIRE"));
        long contract = insertEngineer("契約社員");
        createAndConfirm(fullBody("engineerId", contract, "HIRE"));

        long bp = insertEngineer("BP");
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", bp, "HIRE")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("BP")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 確定した版は変えられず消せず変更すると新しい版ができる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));

        mockMvc.perform(put("/api/labor-conditions/" + id).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineerId, "CHANGE")))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/labor-conditions/" + id)
                        .param("version", "1").with(csrf()))
                .andExpect(status().isConflict());

        String copied = mockMvc.perform(post("/api/labor-conditions/" + id + "/copy")
                        .param("revisionReason", "CHANGE")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.previousId").value(id))
                .andExpect(jsonPath("$.data.wageAmount").value(400000))
                .andReturn().getResponse().getContentAsString();
        long copyId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
        // 前の版が残り、任意の日付の版を引ける。
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("asOf", "2026-06-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(id));
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(jsonPath("$.data.items.length()").value(2));
        org.junit.jupiter.api.Assertions.assertTrue(copyId != id);
    }

    @Test
    @WithMockUser(roles = "HR")
    void 内定候補者に登録確定でき要員へ結び付けると同じ版が出る() throws Exception {
        long candidateId = insertCandidate("内定");
        long id = createAndConfirm(fullBody("candidateId", candidateId, "HIRE"));

        // 通知書も要員登録前に作って書面で渡せる。
        String notice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidateId").value(candidateId))
                .andReturn().getResponse().getContentAsString();
        long deliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(notice).path("data").path("deliveryId").asLong();

        // 入社にして要員へ結び付ける（候補者APIの結び付けと同じtransaction）。
        jdbcTemplate.update("UPDATE t_candidate SET current_stage='入社' WHERE id=?", candidateId);
        long engineerId = insertEngineer("正社員");
        long version = jdbcTemplate.queryForObject(
                "SELECT version FROM t_candidate WHERE id=?", Long.class, candidateId);
        mockMvc.perform(put("/api/candidates/" + candidateId + "/converted-engineer")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"engineerId\":" + engineerId
                                + ",\"expectedVersion\":" + version + "}"))
                .andExpect(status().isOk());

        // 同じ版が要員の側に出て、2件にならない。通知書も同じものが見える。
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(id));
        mockMvc.perform(get("/api/labor-conditions/notices")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].deliveryId").value(deliveryId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 移行の版は少ない項目で確定でき通知書を作れない() throws Exception {
        long engineerId = insertEngineer("正社員");
        String body = "{\"engineerId\":" + engineerId + ",\"revisionReason\":\"MIGRATION\","
                + "\"effectiveFrom\":\"2026-04-01\",\"termType\":\"INDEFINITE\","
                + "\"contractStartDate\":\"2020-04-01\",\"workStartTime\":\"09:00\","
                + "\"workEndTime\":\"18:00\",\"migrationPaperDeliveredDate\":\"2020-03-20\","
                + "\"migrationDeliveryMethod\":\"書面\"}";
        long id = createAndConfirm(body);
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\"}"))
                .andExpect(status().isBadRequest());
        // 未交付の絞り込みにも出ない。
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("undeliveredOnly", "true"))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 期間の重なる版は確定できない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String created = mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineerId, "RENEWAL")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long secondId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();
        mockMvc.perform(post("/api/labor-conditions/" + secondId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("重なっています")));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 派遣の雇用条件と食い違うと違いが出て通知書を作れない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(tenant_id, engineer_id, employment_term_type, employment_start_date, "
                + "employment_end_date, valid_from, valid_to, salary_raise_flag, bonus_flag, "
                + "retirement_allowance_flag) VALUES ('default', ?, 'FIXED_TERM', '2026-04-01', "
                + "'2027-03-31', '2026-04-01', '2027-03-31', 0, 1, 1)", engineerId);
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchDifferences[0]").value("salaryRaiseFlag"));
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("昇給の有無")));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーの応答に賃金の値が無い() throws Exception {
        long engineerId = insertEngineer("正社員");
        jdbcTemplate.update("INSERT INTO t_labor_condition (tenant_id, engineer_id, "
                + "revision_reason, effective_from, status, term_type, contract_start_date, "
                + "workplace_initial, job_initial, work_start_time, work_end_time, "
                + "wage_amount, deduction_detail, retirement_allowance_detail) VALUES "
                + "('default', ?, 'HIRE', '2026-04-01', 'CONFIRMED', 'INDEFINITE', '2026-04-01', "
                + "'本社', '開発', '09:00', '18:00', 400000, '控除の内容', '退職手当の内容')",
                engineerId);
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].workplaceInitial").value("本社"))
                .andExpect(jsonPath("$.data.items[0].wageAmount").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].deductionDetail").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].retirementAllowanceDetail").doesNotExist())
                .andExpect(content().string(not(containsString("400000"))));
        // 期限一覧でも終了日と判断の状態だけ。
        mockMvc.perform(get("/api/labor-conditions/deadlines"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業は403になる() throws Exception {
        long engineerId = insertEngineer("正社員");
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/labor-conditions/deadlines"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "HR")
    void 通知書の必須不足と希望確認と受領記録() throws Exception {
        long engineerId = insertEngineer("契約社員");
        // 必須項目が空の確定版（移行でない）からは作れず、足りない項目が分かる。
        String sparse = "{\"engineerId\":" + engineerId + ",\"revisionReason\":\"HIRE\","
                + "\"contractConclusionDate\":\"2026-03-15\",\"effectiveFrom\":\"2026-04-01\","
                + "\"termType\":\"FIXED_TERM\",\"contractStartDate\":\"2026-04-01\","
                + "\"contractEndDate\":\"2027-03-31\",\"workStartTime\":\"09:00\","
                + "\"workEndTime\":\"18:00\"}";
        long sparseId = createAndConfirm(sparse);
        mockMvc.perform(post("/api/labor-conditions/" + sparseId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("就業場所（雇入れ直後）")))
                .andExpect(jsonPath("$.message", not(containsString("workplaceInitial"))))
                .andExpect(jsonPath("$.message", containsString("更新の有無")))
                .andExpect(jsonPath("$.message", not(containsString("renewalType"))));

        long engineer2 = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineer2, "HIRE"));
        // 希望の確認日が無いとメール・画面では渡せない。書面なら渡せる。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"EMAIL\","
                                + "\"recipientEmail\":\"worker@example.com\"}"))
                .andExpect(status().isBadRequest());
        String notice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.formType").value("GENERAL"))
                .andReturn().getResponse().getContentAsString();
        long deliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(notice).path("data").path("deliveryId").asLong();

        // 同じ版・同じ用紙は1つ。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(deliveryId));

        // PDFが開ける。
        mockMvc.perform(get("/api/labor-conditions/notices/" + deliveryId + "/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PDF));

        // 受け取りを記録し、もう一度押しても変わらない。
        String first = mockMvc.perform(post("/api/labor-conditions/notices/" + deliveryId
                        + "/receipt").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmedAt").exists())
                .andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(post("/api/labor-conditions/notices/" + deliveryId
                        + "/receipt").with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(first).path("data").path("confirmedAt").asText(),
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(second).path("data").path("confirmedAt").asText());
    }

    @Test
    @WithMockUser(roles = "HR")
    void 期限一覧と判断と無期転換と上限短縮の説明必須() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        mockMvc.perform(get("/api/labor-conditions/deadlines"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.engineerId == " + engineerId + ")]").exists());

        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"laborConditionId\":" + id
                                + ",\"decision\":\"UNDER_REVIEW\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decision").value("UNDER_REVIEW"));

        mockMvc.perform(post("/api/labor-conditions/conversions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"laborConditionId\":" + id
                                + ",\"appliedDate\":\"2027-01-10\","
                                + "\"receivedDate\":\"2027-01-12\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.draftLaborConditionId").exists())
                .andExpect(jsonPath("$.data.indefiniteStartDate").value("2027-04-01"));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 判断は最新の内容を読んで送り直せば一項目だけ直しても他が残る() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"laborConditionId\":" + id + ",\"decision\":\"NOT_RENEW\","
                                + "\"workerWish\":\"更新を希望\",\"notifiedDate\":\"2026-12-20\","
                                + "\"notifiedMethod\":\"面談\",\"reason\":\"案件の終了\","
                                + "\"nonRenewalNoticeDate\":\"2027-02-01\","
                                + "\"certificateRequestedDate\":\"2027-02-03\"}"))
                .andExpect(status().isOk());

        var latest = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(mockMvc.perform(
                        get("/api/labor-conditions/decisions/latest").param("laborConditionId", String.valueOf(id)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        // 画面と同じく、読み込んだ内容に一項目だけ足して全部送る。
        var body = json.createObjectNode();
        for (String field : new String[]{"decision", "workerWish", "notifiedDate", "notifiedMethod", "reason",
                "nonRenewalNoticeDate", "certificateRequestedDate"}) {
            body.set(field, latest.get(field));
        }
        body.put("laborConditionId", id);
        body.put("certificateDeliveredDate", "2027-02-10");
        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/labor-conditions/decisions/latest").param("laborConditionId", String.valueOf(id)))
                .andExpect(jsonPath("$.data.certificateDeliveredDate").value("2027-02-10"))
                .andExpect(jsonPath("$.data.certificateRequestedDate").value("2027-02-03"))
                .andExpect(jsonPath("$.data.nonRenewalNoticeDate").value("2027-02-01"))
                .andExpect(jsonPath("$.data.workerWish").value("更新を希望"))
                .andExpect(jsonPath("$.data.reason").value("案件の終了"));
    }

    @Test
    @WithMockUser(roles = "HR")
    void クーリングの判断と理由が同じなら判断した人と日は変わらない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String head = "{\"laborConditionId\":" + id + ",\"decision\":\"UNDER_REVIEW\",\"coolingJudgment\":\"RESET\",";
        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(head + "\"coolingJudgmentDetail\":\"6か月の空白\"}"))
                .andExpect(status().isOk());
        jdbcTemplate.update("UPDATE t_labor_contract_decision SET cooling_judged_by=999, "
                + "cooling_judged_date=DATE '2026-01-05' WHERE labor_condition_id=?", id);

        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(head + "\"coolingJudgmentDetail\":\"6か月の空白\",\"reason\":\"理由だけ直す\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coolingJudgedBy").value(999))
                .andExpect(jsonPath("$.data.coolingJudgedDate").value("2026-01-05"));
        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(head + "\"coolingJudgmentDetail\":\"判断理由を直す\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.coolingJudgedDate", not("2026-01-05")));
    }

    private long copyAndConfirm(long sourceId, String reason, String effectiveFrom)
            throws Exception {
        String copied = mockMvc.perform(post("/api/labor-conditions/" + sourceId + "/copy")
                        .param("revisionReason", reason)
                        .param("effectiveFrom", effectiveFrom).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long copyId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
        mockMvc.perform(post("/api/labor-conditions/" + copyId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        return copyId;
    }

    private String effectiveToOf(long id) {
        return jdbcTemplate.queryForObject(
                "SELECT CAST(effective_to AS VARCHAR) FROM t_labor_condition WHERE id=?",
                String.class, id);
    }

    @Test
    @WithMockUser(roles = "HR")
    void 無期の変更版を確定すると前の版の終了日が開始日の前日になる() throws Exception {
        long engineerId = insertEngineer("正社員");
        String indefinite = fullBody("engineerId", engineerId, "HIRE")
                .replace("\"effectiveTo\":\"2027-03-31\"", "\"effectiveTo\":null")
                .replace("\"termType\":\"FIXED_TERM\"", "\"termType\":\"INDEFINITE\"")
                .replace("\"contractEndDate\":\"2027-03-31\"", "\"contractEndDate\":null");
        long firstId = createAndConfirm(indefinite);
        long changeId = copyAndConfirm(firstId, "CHANGE", "2026-10-01");
        assertEquals("2026-09-30", effectiveToOf(firstId));
        // 前の版は履歴として残り、その日付の版を引ける。
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("asOf", "2026-09-30"))
                .andExpect(jsonPath("$.data.items[0].id").value(firstId));
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("asOf", "2026-10-01"))
                .andExpect(jsonPath("$.data.items[0].id").value(changeId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 有期の途中の変更版を確定すると前の版が前日で終わる() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        copyAndConfirm(firstId, "CHANGE", "2026-10-01");
        assertEquals("2026-09-30", effectiveToOf(firstId));
    }

    private long copyDraft(long sourceId, String reason, String effectiveFrom) throws Exception {
        String copied = mockMvc.perform(post("/api/labor-conditions/" + sourceId + "/copy")
                        .param("revisionReason", reason)
                        .param("effectiveFrom", effectiveFrom).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
    }

    /** 無期の版（2026-10-01〜、賃金40万円）を確定して返す。 */
    private long confirmIndefinite(long engineerId) throws Exception {
        String indefinite = fullBody("engineerId", engineerId, "HIRE")
                .replace("\"effectiveFrom\":\"2026-04-01\"", "\"effectiveFrom\":\"2026-10-01\"")
                .replace("\"effectiveTo\":\"2027-03-31\"", "\"effectiveTo\":null")
                .replace("\"termType\":\"FIXED_TERM\"", "\"termType\":\"INDEFINITE\"")
                .replace("\"contractEndDate\":\"2027-03-31\"", "\"contractEndDate\":null");
        return createAndConfirm(indefinite);
    }

    /** 2027-02-01〜2027-03-31 の期間限定の変更版（賃金45万円）の下書きを作って返す。 */
    private long shortChangeDraft(long engineerId, long sourceId) throws Exception {
        long changeId = copyDraft(sourceId, "CHANGE", "2027-02-01");
        String update = fullBody("engineerId", engineerId, "CHANGE")
                .replace("\"effectiveFrom\":\"2026-04-01\"", "\"effectiveFrom\":\"2027-02-01\"")
                .replace("\"termType\":\"FIXED_TERM\"", "\"termType\":\"INDEFINITE\"")
                .replace("\"contractEndDate\":\"2027-03-31\"", "\"contractEndDate\":null")
                .replace("\"wageAmount\":400000", "\"wageAmount\":450000")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + changeId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        return changeId;
    }

    @Test
    @WithMockUser(roles = "HR")
    void 期間の短い変更版を確定すると元の条件に戻す復帰版の下書きができる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.revertDraftCreated").value(true))
                .andExpect(jsonPath("$.data.revertDraftEffectiveFrom").value("2027-04-01"))
                .andReturn().getResponse().getContentAsString();
        long revertId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftId").asLong();
        assertEquals("2027-01-31", effectiveToOf(firstId));

        // 復帰版は元の条件（賃金40万円・手当）を継承した下書きで、終了日は無い。
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.revisionReason").value("CHANGE"))
                .andExpect(jsonPath("$.data.previousId").value(changeId))
                .andExpect(jsonPath("$.data.effectiveFrom").value("2027-04-01"))
                .andExpect(jsonPath("$.data.effectiveTo").doesNotExist())
                .andExpect(jsonPath("$.data.wageAmount").value(400000))
                .andExpect(jsonPath("$.data.remarks", containsString("自動作成")))
                .andExpect(jsonPath("$.data.allowances[0].name").value("通勤手当"));

        // 確定すれば4月1日以降も有効な版があり、期間が空かない。
        mockMvc.perform(post("/api/labor-conditions/" + revertId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revertDraftId").doesNotExist());
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("asOf", "2027-03-31"))
                .andExpect(jsonPath("$.data.items[0].id").value(changeId));
        mockMvc.perform(get("/api/labor-conditions")
                        .param("engineerId", String.valueOf(engineerId))
                        .param("asOf", "2027-04-01"))
                .andExpect(jsonPath("$.data.items[0].id").value(revertId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 復帰版を確定すると自動作成の注記が備考から消えて元の備考だけが残る() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        jdbcTemplate.update("UPDATE t_labor_condition SET remarks='元の備考' WHERE id=?", firstId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        long revertId = revertDraftIdOf(confirmed);
        // 下書きの間は自動作成の注記が備考に出る（画面の復帰版表示のため）。
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remarks", containsString("元の備考")))
                .andExpect(jsonPath("$.data.remarks", containsString("【自動作成】")));

        // 確定すると注記だけが消え、元の備考は残る（通知書に注記を出さないため）。
        mockMvc.perform(post("/api/labor-conditions/" + revertId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.remarks").value("元の備考"));
        assertEquals("元の備考", jdbcTemplate.queryForObject(
                "SELECT remarks FROM t_labor_condition WHERE id=?", String.class, revertId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 契約の種類を変えた版を確定しても復帰版の下書きはできない() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 無期から1年の有期へ変える版（2027-02-01〜2028-01-31）。
        long changeId = copyDraft(firstId, "CHANGE", "2027-02-01");
        String update = fullBody("engineerId", engineerId, "CHANGE")
                .replace("\"effectiveFrom\":\"2026-04-01\"", "\"effectiveFrom\":\"2027-02-01\"")
                .replace("\"effectiveTo\":\"2027-03-31\"", "\"effectiveTo\":\"2028-01-31\"")
                .replace("\"contractEndDate\":\"2027-03-31\"", "\"contractEndDate\":\"2028-01-31\"")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + changeId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());

        // 種類が変わったので、無期へ戻す復帰版は作らない。
        mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.termType").value("FIXED_TERM"))
                .andExpect(jsonPath("$.data.revertDraftId").doesNotExist());
        assertEquals("2027-01-31", effectiveToOf(firstId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 変更版の終了日が元の版と同じなら復帰版の下書きはできない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        long changeId = copyDraft(firstId, "CHANGE", "2026-10-01");
        mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revertDraftId").doesNotExist());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 空く期間を覆う下書きが既にあれば重ねて作らない() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        long existingDraftId = copyDraft(firstId, "CHANGE", "2027-04-01");
        long changeId = shortChangeDraft(engineerId, firstId);

        mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revertDraftCreated").value(false))
                .andExpect(jsonPath("$.data.revertDraftId").value(existingDraftId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 後続の確定版がある場合は復帰版がその前日で終わる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        jdbcTemplate.update("INSERT INTO t_labor_condition (tenant_id, engineer_id, "
                + "revision_reason, effective_from, status, term_type, contract_start_date, "
                + "work_start_time, work_end_time) VALUES "
                + "('default', ?, 'CHANGE', '2027-06-01', 'CONFIRMED', 'INDEFINITE', "
                + "'2026-10-01', '09:00', '18:00')", engineerId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revertDraftCreated").value(true))
                .andReturn().getResponse().getContentAsString();
        long revertId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftId").asLong();
        assertEquals("2027-05-31", effectiveToOf(revertId));
    }

    /** 期間限定の変更版（version 1）を確定し、応答本文を返す。 */
    private String confirmShortChange(long changeId) throws Exception {
        return mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andReturn().getResponse().getContentAsString();
    }

    private long revertDraftIdOf(String confirmed) throws Exception {
        return new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftId").asLong();
    }

    @Test
    @WithMockUser(roles = "HR")
    void 空く期間の途中までしか覆わない下書きがあっても残りの復帰版ができる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 2027-04-01〜2027-05-31 だけを覆う下書き（6月以降は空く）。
        long partialDraftId = copyDraft(firstId, "CHANGE", "2027-04-01");
        jdbcTemplate.update("UPDATE t_labor_condition SET effective_to='2027-05-31' WHERE id=?",
                partialDraftId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        long revertId = revertDraftIdOf(confirmed);
        assertEquals(true, new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftCreated").asBoolean());
        // 復帰版は覆えていない残り（2027-06-01〜、終了日なし）だけ。
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.effectiveFrom").value("2027-06-01"))
                .andExpect(jsonPath("$.data.effectiveTo").doesNotExist())
                .andExpect(jsonPath("$.data.wageAmount").value(400000));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 空く期間の途中までしか覆わない確定版があっても残りの復帰版ができる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 2027-04-01〜2027-05-31 の確定版（6月以降は空く）。
        jdbcTemplate.update("INSERT INTO t_labor_condition (tenant_id, engineer_id, "
                + "revision_reason, effective_from, effective_to, status, term_type, "
                + "contract_start_date, work_start_time, work_end_time) VALUES "
                + "('default', ?, 'CHANGE', '2027-04-01', '2027-05-31', 'CONFIRMED', "
                + "'INDEFINITE', '2026-10-01', '09:00', '18:00')", engineerId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        long revertId = revertDraftIdOf(confirmed);
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.effectiveFrom").value("2027-06-01"))
                .andExpect(jsonPath("$.data.effectiveTo").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "HR")
    void 開始日が確定した版以前で確定できない下書きはカバーとして数えない() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 変更版と同じ 2027-02-01 開始で無期の下書き。4月以降も覆う形だが、
        // 確定しようとすると変更版（同日開始）と重なって断られる。
        // #1497で同一元の版・同一開始日の複写(copy)二重作成は409になるため、別下書きとして作成する。
        String overlappingDraft = fullBody("engineerId", engineerId, "CHANGE")
                .replace("\"effectiveFrom\":\"2026-04-01\"", "\"effectiveFrom\":\"2027-02-01\"")
                .replace("\"effectiveTo\":\"2027-03-31\"", "\"effectiveTo\":null")
                .replace("\"termType\":\"FIXED_TERM\"", "\"termType\":\"INDEFINITE\"")
                .replace("\"contractEndDate\":\"2027-03-31\"", "\"contractEndDate\":null");
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(overlappingDraft))
                .andExpect(status().isOk());
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        long revertId = revertDraftIdOf(confirmed);
        assertEquals(true, new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftCreated").asBoolean());
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.effectiveFrom").value("2027-04-01"))
                .andExpect(jsonPath("$.data.effectiveTo").doesNotExist());
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 下書きが連続して最後まで覆えば重ねて作らない() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 2027-04-01〜2027-05-31 と 2027-06-01〜（無期）の下書きで連続して覆う。
        long firstDraftId = copyDraft(firstId, "CHANGE", "2027-04-01");
        jdbcTemplate.update("UPDATE t_labor_condition SET effective_to='2027-05-31' WHERE id=?",
                firstDraftId);
        copyDraft(firstId, "CHANGE", "2027-06-01");
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        assertEquals(false, new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftCreated").asBoolean());
        assertEquals(firstDraftId, revertDraftIdOf(confirmed));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 元の版の終了日まで覆う下書きがあれば復帰版はできない() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        // 元の版は 2027-05-31 まで。2027-04-01〜2027-05-31 の下書きで最後まで覆える。
        jdbcTemplate.update("UPDATE t_labor_condition SET effective_to='2027-05-31' WHERE id=?",
                firstId);
        long existingDraftId = copyDraft(firstId, "CHANGE", "2027-04-01");
        jdbcTemplate.update("UPDATE t_labor_condition SET effective_to='2027-05-31' WHERE id=?",
                existingDraftId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        assertEquals(false, new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(confirmed).path("data").path("revertDraftCreated").asBoolean());
        assertEquals(existingDraftId, revertDraftIdOf(confirmed));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition WHERE engineer_id=? AND status='DRAFT'",
                Integer.class, engineerId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 途中まで覆う下書きと後続の確定版がある場合は残りが後続の前日で終わる() throws Exception {
        long engineerId = insertEngineer("正社員");
        long firstId = confirmIndefinite(engineerId);
        long partialDraftId = copyDraft(firstId, "CHANGE", "2027-04-01");
        jdbcTemplate.update("UPDATE t_labor_condition SET effective_to='2027-05-31' WHERE id=?",
                partialDraftId);
        jdbcTemplate.update("INSERT INTO t_labor_condition (tenant_id, engineer_id, "
                + "revision_reason, effective_from, status, term_type, contract_start_date, "
                + "work_start_time, work_end_time) VALUES "
                + "('default', ?, 'CHANGE', '2027-09-01', 'CONFIRMED', 'INDEFINITE', "
                + "'2026-10-01', '09:00', '18:00')", engineerId);
        long changeId = shortChangeDraft(engineerId, firstId);

        String confirmed = confirmShortChange(changeId);
        long revertId = revertDraftIdOf(confirmed);
        // 残りは 2027-06-01〜2027-08-31（後続の確定版の前日まで）。
        mockMvc.perform(get("/api/labor-conditions/" + revertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.effectiveFrom").value("2027-06-01"));
        assertEquals("2027-08-31", effectiveToOf(revertId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 後ろの確定版と重なる版は確定できず前の版も書き換えない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String created = mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineerId, "CHANGE")
                                .replace("\"effectiveFrom\":\"2026-04-01\"",
                                        "\"effectiveFrom\":\"2026-03-01\"")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long backdatedId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();
        mockMvc.perform(post("/api/labor-conditions/" + backdatedId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isBadRequest());
        assertEquals("2027-03-31", effectiveToOf(firstId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 複写した下書きに前の締結日と説明日と移行交付が残らない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        String body = fullBody("engineerId", engineerId, "HIRE")
                .replace("\"allowances\"",
                        "\"renewalLimitExplanationDate\":\"2026-03-01\","
                                + "\"migrationPaperDeliveredDate\":\"2026-03-02\","
                                + "\"migrationDeliveryMethod\":\"書面\",\"allowances\"");
        long firstId = createAndConfirm(body);
        mockMvc.perform(post("/api/labor-conditions/" + firstId + "/copy")
                        .param("revisionReason", "RENEWAL")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contractConclusionDate").doesNotExist())
                .andExpect(jsonPath("$.data.renewalLimitExplanationDate").doesNotExist())
                .andExpect(jsonPath("$.data.migrationPaperDeliveredDate").doesNotExist())
                .andExpect(jsonPath("$.data.migrationDeliveryMethod").doesNotExist())
                .andExpect(jsonPath("$.data.wageAmount").value(400000));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 前の契約の更新判断は更新後の契約に引き継がない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        mockMvc.perform(post("/api/labor-conditions/decisions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"laborConditionId\":" + firstId
                                + ",\"decision\":\"RENEW\"}"))
                .andExpect(status().isOk());
        String copied = mockMvc.perform(post("/api/labor-conditions/" + firstId + "/copy")
                        .param("revisionReason", "RENEWAL")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long renewalId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
        String update = fullBody("engineerId", engineerId, "RENEWAL")
                .replace("2026-03-15", "2027-03-15")
                .replace("2026-04-01", "2027-04-01")
                .replace("2027-03-31", "2028-03-31")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + renewalId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/labor-conditions/" + renewalId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk());

        String deadlines = mockMvc.perform(get("/api/labor-conditions/deadlines"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        com.fasterxml.jackson.databind.JsonNode found = null;
        for (com.fasterxml.jackson.databind.JsonNode node : new com.fasterxml.jackson
                .databind.ObjectMapper().readTree(deadlines).path("data")) {
            if (node.path("engineerId").asLong() == engineerId) {
                found = node;
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(found);
        assertEquals(renewalId, found.path("laborConditionId").asLong());
        org.junit.jupiter.api.Assertions.assertTrue(
                found.path("decision").isMissingNode() || found.path("decision").isNull(),
                "前の契約のRENEWが残っている: " + found);
    }

    @Test
    @WithMockUser(roles = "HR")
    void 通知書を再交付しても最初の交付日と方法が残る() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String notice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long deliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(notice).path("data").path("deliveryId").asLong();
        jdbcTemplate.update("UPDATE t_document_delivery "
                + "SET delivered_at='2026-03-20 10:00:00' WHERE id=?", deliveryId);
        // 画面交付は本人のアカウントが要る（#1380）。
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'labor-notice-worker', 'x', '要員本人', '要員', 1)");
        long workerUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username='labor-notice-worker'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) "
                + "VALUES ('default', ?, ?)", engineerId, workerUserId);
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PORTAL\",\"formType\":\"GENERAL\","
                                + "\"recipientWishConfirmed\":true,"
                                + "\"recipientWishConfirmedDate\":\"2026-03-25\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(deliveryId))
                .andExpect(jsonPath("$.data.deliveryMethod").value("PAPER"))
                .andExpect(jsonPath("$.data.deliveredAt",
                        containsString("2026-03-20")));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 社労士の確認日を入れた後に作り直すと見本でない新しい通知書が渡される() throws Exception {
        // #1436
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        jdbcTemplate.update("DELETE FROM m_system_config "
                + "WHERE config_key='labor-notice.form.reviewed-date'");
        String sampleNotice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long sampleDeliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(sampleNotice).path("data").path("deliveryId").asLong();
        long sampleDocumentId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(sampleNotice).path("data").path("documentId").asLong();

        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('labor-notice.form.reviewed-date', '2026-12-20', 'test')");
        String reviewedNotice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long reviewedDeliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(reviewedNotice).path("data").path("deliveryId").asLong();
        long reviewedDocumentId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(reviewedNotice).path("data").path("documentId").asLong();
        org.junit.jupiter.api.Assertions.assertNotEquals(sampleDeliveryId, reviewedDeliveryId,
                "確認日を入れた後は前の見本の交付記録を返さない");
        org.junit.jupiter.api.Assertions.assertNotEquals(sampleDocumentId, reviewedDocumentId,
                "文書台帳も見本でない新しい文書を返す");
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_document_delivery WHERE labor_condition_id=?",
                Long.class, id).longValue(), "前の見本のPDFはそのまま残る");

        // 同じ状態で作り直しても増えない。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(reviewedDeliveryId));

        // 様式の版を変えたときも作り直す。
        jdbcTemplate.update("DELETE FROM m_system_config "
                + "WHERE config_key='compliance.template.LABOR_CONDITION_NOTICE.version'");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('compliance.template.LABOR_CONDITION_NOTICE.version', '2', 'test')");
        String v2Notice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.templateVersion").value("2"))
                .andReturn().getResponse().getContentAsString();
        long v2DeliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(v2Notice).path("data").path("deliveryId").asLong();
        org.junit.jupiter.api.Assertions.assertNotEquals(reviewedDeliveryId, v2DeliveryId,
                "様式の版を変えたら前の様式のPDFを返さない");
    }

    @Test
    @WithMockUser(roles = "HR")
    void 電子交付の希望確認は書面の渡し直しで消えず未来日と不正メールとアカウント無し画面交付は断る() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long id = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        // アカウントが無い要員への画面交付は断る（#1380）。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PORTAL\",\"formType\":\"GENERAL\","
                                + "\"recipientWishConfirmed\":true,"
                                + "\"recipientWishConfirmedDate\":\"2026-03-25\"}"))
                .andExpect(status().isBadRequest());
        // 希望を確認した日の未来日は断る（#1369）。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"EMAIL\",\"formType\":\"GENERAL\","
                                + "\"recipientEmail\":\"worker@example.com\","
                                + "\"recipientWishConfirmed\":true,"
                                + "\"recipientWishConfirmedDate\":\"2999-01-01\"}"))
                .andExpect(status().isBadRequest());
        // アドレスの形でない宛先は断る（#1368）。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"EMAIL\",\"formType\":\"GENERAL\","
                                + "\"recipientEmail\":\"abc\","
                                + "\"recipientWishConfirmed\":true,"
                                + "\"recipientWishConfirmedDate\":\"2026-03-25\"}"))
                .andExpect(status().isBadRequest());
        // 未交付の版へのメール交付が1回目で成功する（#1367）。
        String notice = mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"EMAIL\",\"formType\":\"GENERAL\","
                                + "\"recipientEmail\":\"worker@example.com\","
                                + "\"recipientWishConfirmed\":true,"
                                + "\"recipientWishConfirmedDate\":\"2026-03-25\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recipientWishConfirmed").value(true))
                .andReturn().getResponse().getContentAsString();
        long deliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(notice).path("data").path("deliveryId").asLong();
        // 書面で渡し直しても希望の確認は消えない（#1343）。
        mockMvc.perform(post("/api/labor-conditions/" + id + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\","
                                + "\"recipientWishConfirmed\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(deliveryId))
                .andExpect(jsonPath("$.data.recipientWishConfirmed").value(true))
                .andExpect(jsonPath("$.data.recipientWishConfirmedDate").value("2026-03-25"));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 次の版の確定後と候補者の要員登録後に渡し直しても通知書は1件のまま() throws Exception {
        // A: 次の版を確定して前の版の適用終了日が入った後に渡し直す（#1342）。
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String first = mockMvc.perform(post("/api/labor-conditions/" + firstId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long firstDeliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(first).path("data").path("deliveryId").asLong();
        String copied = mockMvc.perform(post("/api/labor-conditions/" + firstId + "/copy")
                        .param("revisionReason", "RENEWAL")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long renewalId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
        String update = fullBody("engineerId", engineerId, "RENEWAL")
                .replace("2026-03-15", "2027-03-15")
                .replace("2026-04-01", "2027-04-01")
                .replace("2027-03-31", "2028-03-31")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + renewalId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/labor-conditions/" + renewalId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/labor-conditions/" + firstId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(firstDeliveryId));

        // B: 候補者の時に渡した版を、要員登録後に渡し直す（#1342）。
        long candidateId = insertCandidate("内定");
        long candidateConditionId = createAndConfirm(fullBody("candidateId", candidateId, "HIRE"));
        String candidateNotice = mockMvc.perform(
                        post("/api/labor-conditions/" + candidateConditionId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long candidateDeliveryId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(candidateNotice).path("data").path("deliveryId").asLong();
        jdbcTemplate.update("UPDATE t_candidate SET current_stage='入社' WHERE id=?", candidateId);
        long convertedEngineerId = insertEngineer("正社員");
        long candidateVersion = jdbcTemplate.queryForObject(
                "SELECT version FROM t_candidate WHERE id=?", Long.class, candidateId);
        mockMvc.perform(put("/api/candidates/" + candidateId + "/converted-engineer")
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"engineerId\":" + convertedEngineerId
                                + ",\"expectedVersion\":" + candidateVersion + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/labor-conditions/" + candidateConditionId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryId").value(candidateDeliveryId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 未交付の絞り込みは今の版が未交付なら先の版を渡してあっても出て候補者も出る() throws Exception {
        long engineerId = insertEngineer("契約社員");
        long currentId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String copied = mockMvc.perform(post("/api/labor-conditions/" + currentId + "/copy")
                        .param("revisionReason", "RENEWAL")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long futureId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(copied).path("data").path("id").asLong();
        String update = fullBody("engineerId", engineerId, "RENEWAL")
                .replace("2026-03-15", "2027-03-15")
                .replace("2026-04-01", "2027-04-01")
                .replace("2027-03-31", "2028-03-31")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + futureId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/labor-conditions/" + futureId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isOk());
        // 先の版だけ渡す。今の版は未交付のまま（#1351）。
        mockMvc.perform(post("/api/labor-conditions/" + futureId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk());

        long candidateId = insertCandidate("内定");
        createAndConfirm(fullBody("candidateId", candidateId, "HIRE"));

        String undelivered = mockMvc.perform(get("/api/labor-conditions/deadlines")
                        .param("undeliveredOnly", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        com.fasterxml.jackson.databind.JsonNode data =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(undelivered).path("data");
        boolean engineerFound = false;
        boolean candidateFound = false;
        for (com.fasterxml.jackson.databind.JsonNode node : data) {
            if (node.path("engineerId").asLong() == engineerId) engineerFound = true;
            if (node.path("candidateId").asLong() == candidateId) candidateFound = true;
        }
        org.junit.jupiter.api.Assertions.assertTrue(engineerFound,
                "今の版が未交付の要員が出ていない: " + undelivered);
        org.junit.jupiter.api.Assertions.assertTrue(candidateFound,
                "未交付の候補者が出ていない: " + undelivered);
    }

    // ===== 結合テストR6（#1321・#1323〜#1325・#1335） =====

    @Test
    @WithMockUser(roles = "HR")
    void 新しい版を編集しても前の版とのつながりが残り上限説明日が必須になる() throws Exception {
        // #1321: 編集保存で previousId が消えると、違い表示と上限説明日の
        // 必須判定が効かなくなる。画面が previousId を送らなくても保持する。
        long engineerId = insertEngineer("契約社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        long draftId = copyDraft(firstId, "RENEWAL", "2027-04-01");
        String update = fullBody("engineerId", engineerId, "RENEWAL")
                .replace("2026-03-15", "2027-03-15")
                .replace("2026-04-01", "2027-04-01")
                .replace("2027-03-31", "2028-03-31")
                .replace("\"renewalLimitType\":\"NONE\"",
                        "\"renewalLimitType\":\"COUNT\",\"renewalLimitValue\":3")
                .replace("\"wageAmount\":400000", "\"wageAmount\":450000")
                .replace("\"allowances\"", "\"version\":0,\"allowances\"");
        // previousId を送らない編集（従来の画面の collect と同じ）。
        mockMvc.perform(put("/api/labor-conditions/" + draftId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.previousId").value(firstId))
                .andExpect(content().string(containsString("\"wageAmount\"")));
        // 更新上限を新しく付けたのに説明日が空なら確定できない。
        mockMvc.perform(post("/api/labor-conditions/" + draftId + "/confirm")
                        .param("version", "1").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("説明した日")));
        // 説明日を入れれば確定できる。
        String withExplanation = update
                .replace("\"version\":0", "\"version\":1")
                .replace("\"allowances\"",
                        "\"renewalLimitExplanationDate\":\"2027-03-10\",\"allowances\"");
        mockMvc.perform(put("/api/labor-conditions/" + draftId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(withExplanation))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.previousId").value(firstId));
        mockMvc.perform(post("/api/labor-conditions/" + draftId + "/confirm")
                        .param("version", "2").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.previousId").value(firstId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 変更版は労働契約を結ぶ日が空でも確定でき通知書を作れる() throws Exception {
        // #1323: 確定できた変更版（復帰版を含む）の通知書が、締結日不足で
        // 作れず直せもしない状態にしない。
        long engineerId = insertEngineer("正社員");
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        long changeId = copyDraft(firstId, "CHANGE", "2026-10-01");
        mockMvc.perform(post("/api/labor-conditions/" + changeId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contractConclusionDate").doesNotExist());
        mockMvc.perform(post("/api/labor-conditions/" + changeId + "/notice").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PAPER\",\"formType\":\"GENERAL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.laborConditionId").value(changeId));
    }

    @Test
    @WithMockUser(roles = "HR")
    void 適用終了日が開始日より前なら消さずに断る() throws Exception {
        // #1324: 明示した終了日を黙って消して無期限にしない。
        long engineerId = insertEngineer("正社員");
        String reversed = fullBody("engineerId", engineerId, "HIRE")
                .replace("\"effectiveFrom\":\"2026-04-01\"",
                        "\"effectiveFrom\":\"2027-04-01\"");
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(reversed))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("順序")));
        // 前の版を指定して明示した逆順も断る。
        long firstId = createAndConfirm(fullBody("engineerId", engineerId, "HIRE"));
        String explicit = reversed.replace("\"revisionReason\":\"HIRE\"",
                "\"revisionReason\":\"CHANGE\",\"previousId\":" + firstId);
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(explicit))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("順序")));
        // 複写で前の版の終了日を引き継ぐ場合は、従来どおり終了日未定にする。
        mockMvc.perform(post("/api/labor-conditions/" + firstId + "/copy")
                        .param("revisionReason", "CHANGE")
                        .param("effectiveFrom", "2027-04-01").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.effectiveTo").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "HR")
    void 手当名が空の手当は断る() throws Exception {
        // #1325 のサーバー側（画面が送るようになった行を断ること）。
        long engineerId = insertEngineer("正社員");
        String body = fullBody("engineerId", engineerId, "HIRE")
                .replace("\"name\":\"通勤手当\"", "\"name\":\"\"")
                .replace("\"amount\":10000", "\"amount\":30000");
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("手当名は必須")));
    }

    @Test
    @WithMockUser(roles = "HR")
    void あり得ない時刻と負の数と上限超えは項目名を出して断る() throws Exception {
        // #1335
        long engineerId = insertEngineer("正社員");
        String[][] cases = {
                {"\"workStartTime\":\"09:00\"", "\"workStartTime\":\"25:99\"", "始業時刻"},
                {"\"workEndTime\":\"18:00\"", "\"workEndTime\":\"あさ\"", "終業時刻"},
                {"\"breakMinutes\":60", "\"breakMinutes\":-60", "休憩"},
                {"\"weeklyScheduledHours\":40", "\"weeklyScheduledHours\":200", "週の所定労働時間"},
                {"\"overtimePremiumRate\":25", "\"overtimePremiumRate\":-5", "時間外割増率"},
                {"\"holidayPremiumRate\":35", "\"holidayPremiumRate\":-1", "休日割増率"},
                {"\"lateNightPremiumRate\":25", "\"lateNightPremiumRate\":-1", "深夜割増率"},
                {"\"retirementAge\":65", "\"retirementAge\":-1", "定年年齢"},
                {"\"resignationNoticeDays\":30", "\"resignationNoticeDays\":-1", "届出日数"},
                {"\"amount\":10000", "\"amount\":-500", "手当の額"},
                {"\"calculationMethod\":\"実費\"",
                        "\"calculationMethod\":\"実費\",\"fixedOvertimeHours\":-1", "固定残業時間"},
                {"\"renewalLimitType\":\"NONE\"",
                        "\"renewalLimitType\":\"COUNT\",\"renewalLimitValue\":0", "更新上限の値"},
        };
        for (String[] c : cases) {
            String body = fullBody("engineerId", engineerId, "HIRE").replace(c[0], c[1]);
            mockMvc.perform(post("/api/labor-conditions").with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", containsString(c[2])));
        }
        // 始業 24:00 は受け付けない（24:00 は終業だけ）。
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineerId, "HIRE")
                                .replace("\"workStartTime\":\"09:00\"",
                                        "\"workStartTime\":\"24:00\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("始業時刻")));
        // 終業 24:00 は受け付ける。
        mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineerId, "HIRE")
                                .replace("\"workEndTime\":\"18:00\"",
                                        "\"workEndTime\":\"24:00\"")))
                .andExpect(status().isOk());
        // 下書き作成後に値が壊れていても、確定では通さない。
        long engineer2 = insertEngineer("正社員");
        String created = mockMvc.perform(post("/api/labor-conditions").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fullBody("engineerId", engineer2, "HIRE")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long draftId = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();
        jdbcTemplate.update("UPDATE t_labor_condition SET break_minutes=-60 WHERE id=?",
                draftId);
        mockMvc.perform(post("/api/labor-conditions/" + draftId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("休憩")));
        // 手当の額が負の旧データも、編集なしの確定では通さない。
        jdbcTemplate.update("UPDATE t_labor_condition SET break_minutes=60 WHERE id=?",
                draftId);
        jdbcTemplate.update("UPDATE t_labor_condition_allowance SET amount=-500 "
                + "WHERE labor_condition_id=?", draftId);
        mockMvc.perform(post("/api/labor-conditions/" + draftId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("手当の額")));

        // 旧データの不正値を継承する複写は止めず、直さずに確定しようとしたら断る。
        long engineer3 = insertEngineer("正社員");
        jdbcTemplate.update("INSERT INTO t_labor_condition (tenant_id, engineer_id, "
                + "revision_reason, effective_from, status, term_type, contract_start_date, "
                + "work_start_time, work_end_time, break_minutes) VALUES "
                + "('default', ?, 'HIRE', '2026-04-01', 'CONFIRMED', 'INDEFINITE', "
                + "'2026-04-01', '25:99', '18:00', -60)", engineer3);
        long legacyId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_labor_condition WHERE engineer_id=?",
                Long.class, engineer3);
        long copiedId = copyDraft(legacyId, "CHANGE", "2027-04-01");
        mockMvc.perform(post("/api/labor-conditions/" + copiedId + "/confirm")
                        .param("version", "0").with(csrf()))
                .andExpect(status().isBadRequest());
    }
}
