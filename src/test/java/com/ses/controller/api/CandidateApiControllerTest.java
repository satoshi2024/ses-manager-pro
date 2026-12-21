package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.LoginUser;
import com.ses.entity.Candidate;
import com.ses.entity.SysUser;
import com.ses.service.CandidateService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 候補者APIの結合テスト(タスクA テスト要件: 権限(HR/営業/管理者のみ許可)の確認を含む)。
 *
 * 権限はDB駆動のMenuPermissionFilterで制御されるため(V16マイグレーションでcandidateメニューを
 * 管理者/営業/HRにのみ許可)、テストでも同じ内容をm_menu/t_role_menuへ直接投入して検証する。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@ActiveProfiles("test")
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class CandidateApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CandidateService candidateService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seedMenuPermission() {
        AccountingTenantContextHolder.setTenantId("default");
        jdbcTemplate.update("DELETE FROM t_role_menu");
        jdbcTemplate.update("DELETE FROM m_menu");
        jdbcTemplate.update(
                "INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) VALUES ('candidate', '候補者管理', '/candidate', '/api/candidates', 67)");
        Long menuId = jdbcTemplate.queryForObject("SELECT id FROM m_menu WHERE menu_key = 'candidate'", Long.class);
        jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) VALUES ('管理者', ?)", menuId);
        jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) VALUES ('営業', ?)", menuId);
        jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) VALUES ('HR', ?)", menuId);
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor authentication(String role) {
        return authentication(role, "default");
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor authentication(String role,
                                                                                              String tenantId) {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("test");
        user.setRole(role);
        user.setTenantId(tenantId);
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    private Candidate seedCandidate(String stage) {
        Candidate candidate = new Candidate();
        candidate.setName("APIテスト候補者");
        candidate.setSkillSummary("Python 5年");
        candidate.setCurrentStage(stage);
        candidateService.save(candidate);
        return candidate;
    }

    @Test
    @WithMockUser(username = "test", roles = {"営業"})
    void testCreateCandidate() throws Exception {
        Candidate candidate = new Candidate();
        candidate.setName("新規候補者");
        candidate.setSkillSummary("Go 2年");

        mockMvc.perform(post("/api/candidates")
                        .with(authentication("営業"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(candidate)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data", is(true)));

        assertEquals(1, candidateService.count());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testCreateCandidate_negativeRateAndInvalidEmail_returns400WithFieldMessages() throws Exception {
        // #217: 希望単価の負数・メール形式でない連絡先メールは保存せず項目別メッセージで400
        mockMvc.perform(post("/api/candidates")
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"検証候補者\",\"contactEmail\":\"not-an-email\",\"desiredRate\":-500000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.message", containsString("連絡先メール")))
                .andExpect(jsonPath("$.message", containsString("希望単価")));
        assertEquals(0, candidateService.count());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testCreateCandidate_tooLongNameAndPhone_returns400WithFieldMessages() throws Exception {
        // #218: DB桁数超過は500ではなく項目名つき400
        String longName = "あ".repeat(101);
        mockMvc.perform(post("/api/candidates")
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + longName + "\",\"contactPhone\":\"090-0000-0000-0000-0000-0000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.message", containsString("氏名は100文字以内")))
                .andExpect(jsonPath("$.message", containsString("連絡先電話番号は20文字以内")));
        assertEquals(0, candidateService.count());
    }

    @Test
    @WithMockUser(username = "test", roles = {"HR"})
    void testGetCandidateList() throws Exception {
        seedCandidate("応募受付");

        mockMvc.perform(get("/api/candidates").with(authentication("HR")).param("name", "APIテスト"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.records", hasSize(1)))
                .andExpect(jsonPath("$.data.records[0].name", is("APIテスト候補者")));
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void tenantBoundary_listDetailAndResponseDto() throws Exception {
        Candidate tenantA = seedCandidate("応募受付");
        Candidate tenantB = AccountingTenantContextHolder.runWithTenant("tenant-b", () -> {
            Candidate candidate = new Candidate();
            candidate.setName("tenant-b候補者");
            candidate.setCurrentStage("応募受付");
            candidateService.save(candidate);
            return candidate;
        });

        mockMvc.perform(get("/api/candidates").with(authentication("管理者", "default")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records", hasSize(1)))
                .andExpect(jsonPath("$.data.records[0].name", is("APIテスト候補者")))
                .andExpect(jsonPath("$.data.records[0].tenantId").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].createdBy").doesNotExist());

        mockMvc.perform(get("/api/candidates/" + tenantB.getId())
                        .with(authentication("管理者", "default")))
                .andExpect(status().isNotFound());

        mockMvc.perform(put("/api/candidates/" + tenantB.getId())
                        .with(authentication("管理者", "default"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"不正更新\",\"expectedVersion\":0}"))
                .andExpect(status().isNotFound());
        assertEquals("tenant-b候補者", AccountingTenantContextHolder.runWithTenant("tenant-b",
                () -> candidateService.getForCurrentTenant(tenantB.getId())).getName());
        assertNotNull(tenantA);
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testChangeStage_success() throws Exception {
        Candidate candidate = seedCandidate("応募受付");

        mockMvc.perform(post("/api/candidates/" + candidate.getId() + "/activities")
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stage\":\"書類選考\",\"remarks\":\"通過\",\"expectedVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data", is(true)));

        Candidate updated = candidateService.getById(candidate.getId());
        assertEquals("書類選考", updated.getCurrentStage());
    }

    @Test
    @WithMockUser(username = "test", roles = {"HR"})
    void activities_returnsChangedByNameOnlyForSameTenantUser() throws Exception {
        // #838: 変更者は表示名で返し、他tenantユーザーの氏名は出さない（IDも返さない）。
        Candidate candidate = seedCandidate("書類選考");
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', 'hr838', 'x', '人事 花', 'HR', 1)");
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('tenant-b', 'other838', 'x', '他法人 太郎', 'HR', 1)");
        Long sameTenantUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'hr838'", Long.class);
        Long otherTenantUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'other838'", Long.class);
        jdbcTemplate.update("INSERT INTO t_candidate_activity (candidate_id, stage, changed_by, changed_at) "
                + "VALUES (?, '書類選考', ?, CURRENT_TIMESTAMP)", candidate.getId(), sameTenantUserId);
        jdbcTemplate.update("INSERT INTO t_candidate_activity (candidate_id, stage, changed_by, changed_at) "
                + "VALUES (?, '一次面談', ?, CURRENT_TIMESTAMP)", candidate.getId(), otherTenantUserId);

        mockMvc.perform(get("/api/candidates/" + candidate.getId() + "/activities")
                        .with(authentication("HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                // 新しい順: 他tenant変更者は名前なし、同一tenant変更者は実名
                .andExpect(jsonPath("$.data[0].changedByName").value(nullValue()))
                .andExpect(jsonPath("$.data[1].changedByName", is("人事 花")))
                .andExpect(jsonPath("$.data[1].changedBy").doesNotExist());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testChangeStage_rejectedWithoutReason_returnsBusinessError() throws Exception {
        Candidate candidate = seedCandidate("一次面談");

        // BusinessException.of(messageKey) はデフォルトでcode=500を使う(BusinessException.java参照)
        mockMvc.perform(post("/api/candidates/" + candidate.getId() + "/activities")
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stage\":\"不採用\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)));

        Candidate unchanged = candidateService.getById(candidate.getId());
        assertEquals("一次面談", unchanged.getCurrentStage());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testConvertToEngineer_notHiredStage_returnsBusinessError() throws Exception {
        Candidate candidate = seedCandidate("内定");

        mockMvc.perform(post("/api/candidates/" + candidate.getId() + "/convert-to-engineer")
                        .with(authentication("管理者"))
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)));
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testConvertToEngineer_hiredStage_returnsInitialDto() throws Exception {
        Candidate candidate = seedCandidate("入社");

        mockMvc.perform(post("/api/candidates/" + candidate.getId() + "/convert-to-engineer")
                        .with(authentication("管理者"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.fullName", is("APIテスト候補者")))
                .andExpect(jsonPath("$.data.resumeSummary", is("Python 5年")));
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testLinkConvertedEngineer() throws Exception {
        Candidate candidate = seedCandidate("入社");
        jdbcTemplate.update("INSERT INTO t_engineer (id, tenant_id, version, full_name, employment_type, status, deleted_flag) VALUES (123, 'default', 0, 'Test Eng', '正社員', '稼働中', 0)");

        mockMvc.perform(put("/api/candidates/" + candidate.getId() + "/converted-engineer")
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"engineerId\":123,\"expectedVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data", is(true)));

        Candidate updated = candidateService.getById(candidate.getId());
        assertEquals(123L, updated.getConvertedEngineerId());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testDeleteCandidate() throws Exception {
        Candidate candidate = seedCandidate("応募受付");

        mockMvc.perform(delete("/api/candidates/" + candidate.getId())
                        .with(authentication("管理者"))
                        .with(csrf()).param("expectedVersion", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data", is(true)));

        assertNull(candidateService.getById(candidate.getId()));
    }

    // ===== 権限検証: HR/営業/管理者のみ許可、他ロールは403 =====

    @Test
    @WithMockUser(username = "test", roles = {"マネージャー"})
    void testGetCandidateList_managerRoleForbidden() throws Exception {
        mockMvc.perform(get("/api/candidates").with(authentication("マネージャー")))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "test", roles = {"HR"})
    void testGetCandidateList_hrRoleAllowed() throws Exception {
        mockMvc.perform(get("/api/candidates").with(authentication("HR")))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(username = "test", roles = {"営業"})
    void testGetCandidateList_salesRoleAllowed() throws Exception {
        mockMvc.perform(get("/api/candidates").with(authentication("営業")))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testGetCandidateList_adminRoleAllowed() throws Exception {
        mockMvc.perform(get("/api/candidates").with(authentication("管理者")))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(username = "test", roles = {"管理者"})
    void testUpdateCandidate_空にして送った任意項目は未設定へ戻り送らない項目は残る() throws Exception {
        // #513: 編集で連絡先メール・希望単価・情報源・次アクション予定日・備考を空にしたら NULL で保存する
        Candidate candidate = new Candidate();
        candidate.setName("クリア検証候補者");
        candidate.setContactEmail("qa13@example.com");
        candidate.setContactPhone("090-1111-2222");
        candidate.setSkillSummary("Java 3年");
        candidate.setDesiredRate(new java.math.BigDecimal("500000"));
        candidate.setSource("QA13src");
        candidate.setNextActionDate(java.time.LocalDate.of(2027, 1, 10));
        candidate.setRemarks("備考");
        candidate.setCurrentStage("応募受付");
        candidateService.save(candidate);
        Integer version = candidateService.getForCurrentTenant(candidate.getId()).getVersion();

        mockMvc.perform(put("/api/candidates/" + candidate.getId())
                        .with(authentication("管理者"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"クリア検証候補者\",\"contactEmail\":null,\"desiredRate\":null,"
                                + "\"source\":null,\"nextActionDate\":null,\"remarks\":null,"
                                + "\"expectedVersion\":" + version + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)));

        Candidate cleared = candidateService.getForCurrentTenant(candidate.getId());
        assertNull(cleared.getContactEmail());
        assertNull(cleared.getDesiredRate());
        assertNull(cleared.getSource());
        assertNull(cleared.getNextActionDate());
        assertNull(cleared.getRemarks());
        // 要求に含めなかった項目は既存値のまま
        assertEquals("090-1111-2222", cleared.getContactPhone());
        assertEquals("Java 3年", cleared.getSkillSummary());
        assertEquals(version + 1, cleared.getVersion());
    }
}
