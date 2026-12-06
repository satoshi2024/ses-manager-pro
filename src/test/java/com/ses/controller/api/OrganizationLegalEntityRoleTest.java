package com.ses.controller.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.organization.CostCenterSaveRequest;
import com.ses.dto.organization.LegalEntityAssignmentRequest;
import com.ses.dto.organization.OrganizationSaveRequest;
import com.ses.service.OrganizationLegalEntityService;
import com.ses.service.OrganizationService;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.OrganizationLegalEntityGuard;
import com.ses.test.DisableDefaultLegalEntityTestFixture;
import com.ses.test.TenantTestSecurity;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * ENT-UI-B P1-1・P2-4、ENT-UI-C P3-3・P3-6・P3-7: 法人の番号を決める・変えるのは role が管理者の利用者だけ（組織の menu と {@code organization.*} を持つ HR・営業・
 * マネージャーは、group の有無に関係なく、登録・更新・一括のどれでも変えられない。break-glass の session も変えられない）。親のある組織と
 * 組織のある原価部門は、番号を受け継ぐ。番号が混ざる登録・更新は、確認（{@code confirmed}）が無ければ何も書かない。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
@DisableDefaultLegalEntityTestFixture
class OrganizationLegalEntityRoleTest {

    /** @param groupId 割り当てる既定の group（null は group の無い旧い利用者）。 */
    private record Actor(String role, Long groupId, long userId) {
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private OrganizationApiController organizationApiController;
    @Autowired
    private OrganizationLegalEntityApiController legalEntityApiController;
    @Autowired
    private OrganizationLegalEntityService legalEntityService;
    @Autowired
    private OrganizationLegalEntityGuard legalEntityGuard;
    @Autowired
    private OrganizationService organizationService;

    private String prefix;
    private long root;
    private long child;
    private long costCenter;

    @BeforeEach
    void setUp() {
        prefix = "ENTUIB" + System.nanoTime();
        jdbc.update("UPDATE m_organization_unit SET deleted_flag = 1");
        jdbc.update("UPDATE m_cost_center SET deleted_flag = 1");
        root = organization("R", null, 1L);
        child = organization("C", root, 1L);
        jdbc.update("INSERT INTO m_cost_center (legal_entity_id, code, name, organization_id, valid_from, status, version, "
                + "deleted_flag) VALUES (1, ?, '原価部門', ?, '2026-01-01', '有効', 0, 0)", prefix + "CC", child);
        costCenter = id("m_cost_center", prefix + "CC");
        for (String role : List.of("HR", "営業", "マネージャー")) {
            jdbc.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, m.id FROM m_menu m "
                    + "WHERE m.menu_key = 'organization' AND NOT EXISTS (SELECT 1 FROM t_role_menu r "
                    + "WHERE r.role = ? AND r.menu_id = m.id)", role, role);
        }
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        TenantTestSecurity.clear();
    }

    @Test
    void 管理者以外は登録でも更新でも一括でも法人の番号を決められず変えられない() throws Exception {
        for (Actor actor : actors()) {
            // 前提: この利用者は組織の menu と action を持ち、番号に触れない登録は通る（下の 403 は menu の拒否ではない）
            assertThat(status(post("/api/organizations"), actor, org("ok" + actor.userId(), child, "1", null)))
                    .as(actor + " 親と同じ番号の登録").isEqualTo(200);

            // マネージャーは組織 scope のため、番号に関係なく root を作れない（従来の 400）
            assertThat(status(post("/api/organizations"), actor, org("root" + actor.userId(), null, "2", true)))
                    .as(actor + " root に別の番号").isEqualTo("マネージャー".equals(actor.role()) ? 400 : 403);
            assertThat(status(post("/api/organizations"), actor, org("child" + actor.userId(), root, "2", true)))
                    .as(actor + " 親と違う番号").isEqualTo(403);
            assertThat(status(put("/api/organizations/" + child), actor, org("C", root, "2", true)))
                    .as(actor + " 番号の変更").isEqualTo(403);
            assertThat(status(post("/api/organizations/cost-centers"), actor, center("cc" + actor.userId(), child, "2", true)))
                    .as(actor + " 組織と違う番号の原価部門").isEqualTo(403);
            assertThat(status(post("/api/organizations/cost-centers"), actor, center("cn" + actor.userId(), null, "2", true)))
                    .as(actor + " 組織の無い原価部門に別の番号")
                    .isEqualTo("マネージャー".equals(actor.role()) ? 400 : 403);
            assertThat(status(put("/api/organizations/cost-centers/" + costCenter), actor, center("CC", child, "2", true)))
                    .as(actor + " 原価部門の番号の変更").isEqualTo(403);
            assertThat(status(get("/api/organizations/legal-entity/preview").param("legalEntityId", "2"), actor, null))
                    .as(actor + " 一括の件数").isEqualTo(403);
            assertThat(status(post("/api/organizations/legal-entity/assign"), actor,
                    "{\"legalEntityId\":2,\"fingerprint\":\"x\"}")).as(actor + " 一括").isEqualTo(403);
            assertThat(numbers()).as(actor + " の操作の後").containsOnly(1L);
        }
        Actor member = actor("要員", 5L);
        assertThat(status(post("/api/organizations"), member, org("member", null, "2", true))).isEqualTo(403);
        assertThat(status(put("/api/organizations/" + child), member, org("C", root, "2", true))).isEqualTo(403);
        assertThat(numbers()).containsOnly(1L);
    }

    @Test
    void 番号を送らない登録は親の番号を受け継ぎ原価部門は組織の番号を受け継ぐ() throws Exception {
        for (Actor actor : actors()) {
            String code = "inherit" + actor.userId();
            assertThat(status(post("/api/organizations"), actor, org(code, root, null, null))).as(actor.toString())
                    .isEqualTo(200);
            assertThat(legalEntityOf("m_organization_unit", prefix + code)).isEqualTo(1L);
            assertThat(status(post("/api/organizations/cost-centers"), actor, center(code, child, null, null)))
                    .as(actor.toString()).isEqualTo(200);
            assertThat(legalEntityOf("m_cost_center", prefix + code)).isEqualTo(1L);
        }
    }

    @Test
    void 管理者以外のrootの登録は番号なしか既存の唯一の番号だけを許す() throws Exception {
        for (Actor actor : List.of(actor("HR", 3L), actor("HR", null), actor("営業", 2L), actor("営業", null))) {
            assertThat(status(post("/api/organizations"), actor, org("uniq" + actor.userId(), null, "1", null)))
                    .as(actor.toString()).isEqualTo(200);
            assertThat(status(post("/api/organizations"), actor, org("none" + actor.userId(), null, null, true)))
                    .as(actor.toString()).isEqualTo(200);
            assertThat(legalEntityOf("m_organization_unit", prefix + "none" + actor.userId())).isNull();
        }
        // 番号が2種類になった後は、管理者以外は番号を付けられない（どちらかを選ぶのは管理者）
        organization("R2", null, 2L);
        Actor hr = actor("HR", 3L);
        assertThat(status(post("/api/organizations"), hr, org("two", null, "1", true))).isEqualTo(403);
        assertThat(status(post("/api/organizations"), hr, org("two", null, "2", true))).isEqualTo(403);
    }

    /** P2-4: 登録・更新で、番号が混ざる・空のままになる時は、確認が無ければ 409 で何も書かず、確認に要る値を返す。 */
    @Test
    void 番号が混ざる登録と更新は確認が無ければ何も書かない() throws Exception {
        Actor admin = actor("管理者", 1L);
        long before = count("m_organization_unit");

        for (String legal : new String[]{"2", null}) {
            MvcResult refused = perform(post("/api/organizations"), admin, org("mix" + legal, null, legal, null));
            assertThat(refused.getResponse().getStatus()).as("root に " + legal).isEqualTo(409);
            JsonNode data = objectMapper.readTree(refused.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("data");
            assertThat(data.path("confirmationRequired").asBoolean()).isTrue();
            assertThat(data.path("currentLegalEntityIds").toString()).isEqualTo("[1]");
            assertThat(count("m_organization_unit")).isEqualTo(before);
        }
        assertThat(status(put("/api/organizations/" + root), admin, org("R", null, "2", null))).isEqualTo(409);
        assertThat(status(post("/api/organizations/cost-centers"), admin, center("mixcc", null, "2", null))).isEqualTo(409);
        assertThat(status(put("/api/organizations/cost-centers/" + costCenter), admin, center("CC", null, "2", null)))
                .as("原価部門の番号の変更").isEqualTo(409);
        assertThat(numbers()).containsOnly(1L);

        // 同じ番号・番号に触れない編集には確認を求めない
        assertThat(status(post("/api/organizations"), admin, org("same", null, "1", null))).isEqualTo(200);
        assertThat(status(put("/api/organizations/" + child), admin, org("C", root, null, null))).isEqualTo(200);
        // 確認すれば書ける
        assertThat(status(post("/api/organizations"), admin, org("confirmed", null, "2", true))).isEqualTo(200);
        assertThat(legalEntityOf("m_organization_unit", prefix + "confirmed")).isEqualTo(2L);
    }

    /** ENT-UI-C P3-6: 番号を変えない編集には確認を求めない（番号の無い組織の名称だけの編集でも、登録が止まると書かない）。 */
    @Test
    void 番号を変えない編集は番号の無い組織でも確認を求めない() throws Exception {
        long unset = organization("U", null, null);
        jdbc.update("INSERT INTO m_cost_center (legal_entity_id, code, name, organization_id, valid_from, status, version, "
                + "deleted_flag) VALUES (NULL, ?, '原価部門', ?, '2026-01-01', '有効', 0, 0)", prefix + "UC", unset);
        long unsetCenter = id("m_cost_center", prefix + "UC");
        for (Actor actor : List.of(actor("管理者", 1L), actor("HR", 3L), actor("営業", null))) {
            int version = number("SELECT version FROM m_organization_unit WHERE id = ?", unset);
            assertThat(status(put("/api/organizations/" + unset), actor, versioned(org("U", null, null, null), version)))
                    .as(actor.toString()).isEqualTo(200);
            int centerVersion = number("SELECT version FROM m_cost_center WHERE id = ?", unsetCenter);
            assertThat(status(put("/api/organizations/cost-centers/" + unsetCenter), actor,
                    versioned(center("UC", unset, null, null), centerVersion))).as(actor.toString()).isEqualTo(200);
        }
        assertThat(legalEntityOf("m_organization_unit", prefix + "U")).isNull();

        // 番号の無い組織に、既存の唯一の番号を付けるのは確認が要らず、別の番号を付ける時は要る（番号が混ざる）
        Actor admin = actor("管理者", 1L);
        assertThat(status(put("/api/organizations/" + unset), admin, versioned(org("U", null, "2", null), 3))).isEqualTo(409);
        // 番号の無いままの登録は、従来どおり確認を求める
        assertThat(status(post("/api/organizations"), admin, org("U2", null, null, null))).isEqualTo(409);
        assertThat(status(post("/api/organizations"), admin, org("U3", unset, null, null))).as("番号の無い親").isEqualTo(409);
    }

    /**
     * ENT-UI-C P3-3: 今と同じ番号は「変更しない」として渡す。transaction の外で読んだ値を書くと、その間に付け替えられた番号を前の番号へ
     * 戻してしまう。
     */
    @Test
    void 今と同じ番号は書き込む値として渡さない() throws Exception {
        for (String role : List.of("管理者", "HR")) {
            TenantTestSecurity.bindAs(1L, "entuic", "default", role);
            assertThat(legalEntityGuard.forUpdate(1L, 1L, null)).as(role).isNull();
            assertThat(legalEntityGuard.forUpdate(null, 1L, null)).as(role).isNull();
        }
        TenantTestSecurity.bindAs(1L, "entuic", "default", "管理者");
        assertThat(legalEntityGuard.forUpdate(2L, 1L, true)).isEqualTo(2L);

        // 検査と書込みの間に番号が付け替わった時も、今と同じ番号を送った編集は前の番号を書き戻さない
        com.ses.entity.OrganizationUnit patch = objectMapper.convertValue(objectMapper.readTree(org("C", root, null, null)),
                com.ses.entity.OrganizationUnit.class);
        patch.setId(child);
        patch.setLegalEntityId(legalEntityGuard.forUpdate(1L, 1L, null));
        jdbc.update("UPDATE m_organization_unit SET legal_entity_id = 9");
        organizationService.updateOrganization(patch, 0);
        assertThat(legalEntityOf("m_organization_unit", prefix + "C")).isEqualTo(9L);
    }

    /** ENT-UI-C P3-7: 更新で状態を省いたら今の状態のまま（無効の組織・原価部門を復活させない）。登録で省いたら有効。 */
    @Test
    void 更新で状態を省いたら今の状態のままにする() throws Exception {
        Actor admin = actor("管理者", 1L);
        jdbc.update("UPDATE m_organization_unit SET status = '無効' WHERE id = ?", child);
        jdbc.update("UPDATE m_cost_center SET status = '無効' WHERE id = ?", costCenter);
        for (String omitted : new String[]{"", "\"status\":null,", "\"status\":\"\","}) {
            int version = number("SELECT version FROM m_organization_unit WHERE id = ?", child);
            assertThat(status(put("/api/organizations/" + child), admin, versioned(org("C", root, null, null), version)
                    .replace("\"status\":\"有効\",", omitted))).as(omitted).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT status FROM m_organization_unit WHERE id = ?", String.class, child))
                    .as(omitted).isEqualTo("無効");
            int centerVersion = number("SELECT version FROM m_cost_center WHERE id = ?", costCenter);
            assertThat(status(put("/api/organizations/cost-centers/" + costCenter), admin,
                    versioned(center("CC", child, null, null), centerVersion).replace("\"status\":\"有効\",", omitted)))
                    .as(omitted).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT status FROM m_cost_center WHERE id = ?", String.class, costCenter))
                    .as(omitted).isEqualTo("無効");
        }
        assertThat(status(post("/api/organizations"), admin, org("N", null, "1", null)
                .replace("\"status\":\"有効\",", ""))).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM m_organization_unit WHERE code = ?", String.class, prefix + "N"))
                .isEqualTo("有効");
        // 送った状態はそのまま書く
        int version = number("SELECT version FROM m_organization_unit WHERE id = ?", child);
        assertThat(status(put("/api/organizations/" + child), admin, versioned(org("C", root, null, null), version))).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM m_organization_unit WHERE id = ?", String.class, child)).isEqualTo("有効");
    }

    @Test
    void 番号がまだ1つも無い間の登録は確認を求めない() throws Exception {
        jdbc.update("UPDATE m_organization_unit SET legal_entity_id = NULL");
        Actor admin = actor("管理者", 1L);

        assertThat(status(post("/api/organizations"), admin, org("first", null, "1", null))).isEqualTo(200);
        assertThat(legalEntityOf("m_organization_unit", prefix + "first")).isEqualTo(1L);
    }

    /** filter の許可（incident の action）を通った後でも、break-glass の session では番号を変えられない。 */
    @Test
    void breakGlassのsessionでは登録でも更新でも一括でも番号を変えられない() throws Exception {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        String fingerprint = legalEntityService.preview(2L).fingerprint();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 1L);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        forbidden(() -> organizationApiController.create(orgRequest(org("bg", null, "2", true))));
        forbidden(() -> organizationApiController.update(root, orgRequest(org("R", null, "2", true))));
        forbidden(() -> organizationApiController.createCostCenter(centerRequest(center("bgcc", null, "2", true))));
        forbidden(() -> organizationApiController.updateCostCenter(costCenter, centerRequest(center("CC", child, "2", true))));
        forbidden(() -> legalEntityApiController.assign(new LegalEntityAssignmentRequest(2L, fingerprint)));
        assertThat(numbers()).containsOnly(1L);

        // 番号に触れない編集は従来どおりできる
        organizationApiController.update(child, orgRequest(org("C", root, "1", null)));
    }

    private static void forbidden(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(403);
            assertThat(e.getMessageKey()).isEqualTo("error.organization.legalEntity.adminOnly");
        });
    }

    private List<Actor> actors() {
        List<Actor> actors = new ArrayList<>();
        actors.add(actor("HR", 3L));
        actors.add(actor("HR", null));
        actors.add(actor("営業", 2L));
        actors.add(actor("営業", null));
        actors.add(actor("マネージャー", 4L));
        actors.add(actor("マネージャー", null));
        return actors;
    }

    private Actor actor(String role, Long groupId) {
        String username = prefix + "-" + System.nanoTime();
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', '番号の試験', ?, 1, 'default', 0)", username, role);
        Long userId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        if (groupId != null) {
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", userId, groupId);
        }
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2026-01-01', 0)", userId, root);
        return new Actor(role, groupId, userId == null ? 0L : userId);
    }

    private int status(MockHttpServletRequestBuilder builder, Actor actor, String body) throws Exception {
        return perform(builder, actor, body).getResponse().getStatus();
    }

    private MvcResult perform(MockHttpServletRequestBuilder builder, Actor actor, String body) throws Exception {
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(builder.with(csrf()).with(SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(actor.userId(), prefix, "default", actor.role())))).andReturn();
    }

    private String org(String code, Long parentId, String legalEntityId, Boolean confirmed) {
        return "{\"legalEntityId\":" + legalEntityId + ",\"code\":\"" + prefix + code + "\",\"name\":\"組織" + code
                + "\",\"type\":\"部\",\"parentId\":" + parentId + ",\"validFrom\":\"2026-01-01\",\"status\":\"有効\","
                + "\"version\":0,\"confirmed\":" + confirmed + "}";
    }

    private String center(String code, Long organizationId, String legalEntityId, Boolean confirmed) {
        return "{\"legalEntityId\":" + legalEntityId + ",\"code\":\"" + prefix + code + "\",\"name\":\"原価" + code
                + "\",\"organizationId\":" + organizationId + ",\"validFrom\":\"2026-01-01\",\"status\":\"有効\","
                + "\"version\":0,\"confirmed\":" + confirmed + "}";
    }

    private static String versioned(String json, int version) {
        return json.replace("\"version\":0", "\"version\":" + version);
    }

    private int number(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private OrganizationSaveRequest orgRequest(String json) throws Exception {
        return objectMapper.readValue(json, OrganizationSaveRequest.class);
    }

    private CostCenterSaveRequest centerRequest(String json) throws Exception {
        return objectMapper.readValue(json, CostCenterSaveRequest.class);
    }

    private long organization(String code, Long parentId, Long legalEntityId) {
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, parent_id, valid_from, "
                + "status, version, deleted_flag) VALUES (1, ?, ?, '組織', '部', ?, '2026-01-01', '有効', 0, 0)",
                legalEntityId, prefix + code, parentId);
        return id("m_organization_unit", prefix + code);
    }

    private long id(String table, String code) {
        Long id = jdbc.queryForObject("SELECT id FROM " + table + " WHERE code = ?", Long.class, code);
        return id == null ? 0L : id;
    }

    private Long legalEntityOf(String table, String code) {
        return jdbc.queryForObject("SELECT legal_entity_id FROM " + table + " WHERE code = ?", Long.class, code);
    }

    private long count(String table) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE deleted_flag = 0", Long.class);
        return count == null ? 0L : count;
    }

    /** 今の組織と原価部門に付いている番号（null は含めない）。 */
    private List<Long> numbers() {
        return jdbc.queryForList("SELECT legal_entity_id FROM m_organization_unit WHERE deleted_flag = 0 "
                + "AND legal_entity_id IS NOT NULL UNION ALL SELECT legal_entity_id FROM m_cost_center "
                + "WHERE deleted_flag = 0 AND legal_entity_id IS NOT NULL", Long.class);
    }
}
