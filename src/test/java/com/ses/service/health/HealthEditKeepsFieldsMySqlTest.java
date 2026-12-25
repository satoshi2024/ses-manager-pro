package com.ses.service.health;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.SharedMySqlTestContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 画面と同じ手順（取得した全体に変更を重ねて送る）で事業場・対象者・回・面接指導を編集し、
 * 直していない項目が空に戻らないことを実MySQLで確かめる。名前はすべて架空。
 */
@SpringBootTest(properties = "app.security.oidc.tenant-id=")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("mysql")
@Transactional
class HealthEditKeepsFieldsMySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "health_edit_keeps_fields");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private Authentication officer;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 一項目だけ直しても他の項目は残る() throws Exception {
        officer = officerAndOperator();

        long workplaceId = data(post("/api/health-workers/workplaces"), """
                {"name":"架空第一事業場","address":"架空県1-2","industry":"情報通信","confirmedHeadcount":60,
                 "headcountConfirmedOn":"2026-04-01","industrialPhysicianName":"架空医師",
                 "industrialPhysicianAffiliation":"架空医院","referralName":"架空紹介先"}""").path("id").asLong();
        JsonNode workplace = data(get("/api/health-workers/foundation"), null).path("workplaces");
        keeps("m_labor_workplace", workplaceId, "address", () -> data(
                put("/api/health-workers/workplaces/" + workplaceId),
                changed(find(workplace, "workplace", workplaceId), "address", "架空県3-4")));

        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'health-edit-worker', 'x', '架空太郎', '営業', 1)");
        long workerUserId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'health-edit-worker'", Long.class);
        long workerId = data(post("/api/health-workers"), """
                {"userId":%d,"displayName":"架空太郎","birthDate":"1990-04-01","hireDate":"2024-04-01","workplaceId":%d,
                 "weeklyScheduledMinutes":2400,"standardWeeklyMinutes":2400,"expectedEmploymentMonths":24,
                 "indefiniteFlag":1,"specificWorkFlag":1,"specificWorkSince":"2025-01-01",
                 "priorCheckupDate":"2025-05-01","priorStressCheckDate":"2025-06-01"}"""
                .formatted(workerUserId, workplaceId)).path("id").asLong();
        JsonNode workers = data(get("/api/health-workers"), null);
        keeps("t_health_worker", workerId, "display_name", () -> data(
                put("/api/health-workers/" + workerId),
                changed(find(workers, "worker", workerId), "displayName", "架空花子")));

        long roundId = data(post("/api/stress-checks"), """
                {"workplaceId":%d,"fiscalYear":2026,"policyNotifiedDate":"2026-04-01",
                 "opinionHeardDate":"2026-04-05","opinionMethod":"衛生委員会","ruleNotifiedDate":"2026-04-10",
                 "vendorName":"架空委託先","implementerName":"架空実施者","implementerQualification":"医師",
                 "periodFrom":"2026-06-01","periodTo":"2026-06-30","resultCustodian":"架空保管者"}"""
                .formatted(workplaceId)).path("id").asLong();
        JsonNode round = data(get("/api/stress-checks/" + roundId), null).path("round");
        keeps("t_stress_check_round", roundId, "vendor_name", () -> data(
                put("/api/stress-checks/" + roundId), changed(round, "vendorName", "架空委託先二")));

        long interviewId = data(post("/api/doctor-interviews"), """
                {"workerId":%d,"triggerType":"LONG_HOURS","notifiedWorkerDate":"2026-05-01",
                 "notifiedPhysicianDate":"2026-05-02","requestedFlag":1,"requestedDate":"2026-05-03",
                 "scheduledAt":"2026-05-10T10:00:00","doctorName":"架空医師","doctorAffiliation":"架空医院",
                 "workCategory":"通常勤務"}""".formatted(workerId)).path("id").asLong();
        JsonNode interview = data(get("/api/doctor-interviews/" + interviewId), null).path("interview");
        keeps("t_doctor_interview", interviewId, "doctor_affiliation", () -> data(
                put("/api/doctor-interviews/" + interviewId),
                changed(interview, "doctorAffiliation", "架空病院", "status")));
    }

    private Authentication officerAndOperator() {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'health-edit-officer', 'x', '架空担当', 'HR', 1)");
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'health-edit-officer'", Long.class);
        for (String group : List.of("health-officer", "stress-check-operator")) {
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id) "
                    + "SELECT 'default', ?, id FROM m_permission_group WHERE tenant_id = 'default' AND group_key = ?",
                    id, group);
        }
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("health-edit-officer");
        user.setRole("HR");
        user.setTenantId("default");
        AccountingTenantContextHolder.setTenantId("default");
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null,
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
    }

    private JsonNode data(MockHttpServletRequestBuilder request, String body) throws Exception {
        request.with(authentication(officer)).with(csrf());
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        String response = mockMvc.perform(request)
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode result = json.readTree(response);
        assertThat(result.path("code").asInt()).as(response).isEqualTo(200);
        return result.path("data");
    }

    private JsonNode find(JsonNode rows, String field, long id) {
        for (JsonNode row : rows) {
            if (row.path(field).path("id").asLong() == id) {
                return row.path(field);
            }
        }
        throw new AssertionError("not found: " + id);
    }

    /** health.js の merged と同じ: 取得した全体に変更を重ね、作成・更新の日時は送らない。 */
    private String changed(JsonNode original, String field, String value, String... clear) throws Exception {
        ObjectNode body = original.deepCopy();
        body.remove(List.of("createdAt", "updatedAt"));
        body.put(field, value);
        for (String name : clear) {
            body.putNull(name);
        }
        return json.writeValueAsString(body);
    }

    private interface Edit {
        void run() throws Exception;
    }

    private void keeps(String table, long id, String changedColumn, Edit edit) throws Exception {
        Map<String, Object> before = jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
        edit.run();
        Map<String, Object> after = jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
        Set<String> ignored = Set.of(changedColumn, "version", "updated_at", "updated_by");
        assertThat(after.get(changedColumn)).isNotEqualTo(before.get(changedColumn));
        before.forEach((column, value) -> {
            if (!ignored.contains(column)) {
                assertThat(after.get(column)).as(table + "." + column).isEqualTo(value);
            }
        });
    }
}
