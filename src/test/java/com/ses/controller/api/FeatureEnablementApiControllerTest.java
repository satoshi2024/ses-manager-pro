package com.ses.controller.api;

import com.ses.config.feature.Feature;
import com.ses.entity.SysUser;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.config.LoginUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FE-A09（feature-enablement-console design §15.1・FE-RQ-011・012）: 機能の開放の API の権限と応答。管理者は 200、営業・HR・マネージャーは
 * group の有無（管理者相当の '*' を持つ誤った group を含む）に関わらず 403、未認証は 401（画面は login への 302）、CSRF の無い POST は
 * 403。一覧は実効値と閉じている理由を返し、署名者の氏名を返さない（詳細だけ）。再評価は状態を遷移させず、1分に1回まで。試験の
 * transaction の中で入れた行だけを読み、rollback で消す（MockMvc の要求は同じ thread で同じ transaction に加わる）。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Transactional
class FeatureEnablementApiControllerTest {

    private static final LocalDate SIGNED = LocalDate.of(2026, 11, 1);
    private static final LocalDate EXPIRES = LocalDate.of(2027, 10, 1);
    private static final String SIGNER_NAME = "署名 花子";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementActor admin;
    private FeatureEnablementActor otherAdmin;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        admin = fixture.admin();
        otherAdmin = fixture.admin();
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        overlay.clearAll(FeatureEnablementOverlay.EVALUATION_UNVERIFIABLE);
        holder.reload();
    }

    @Test
    void 管理者の一覧は実効値と閉じている理由を返し署名者の氏名は詳細だけに出す() throws Exception {
        fixture.confirmedSignOffs(Feature.NF04, SIGNED, EXPIRES);
        fixture.openDirectly(Feature.NF04, admin);
        jdbc.update("UPDATE t_feature_sign_off SET signer_name = ? WHERE tenant_id = 'default' AND kind_code = 'NF04_SRE' "
                + "AND status = 'CONFIRMED'", SIGNER_NAME);
        Long signOffId = fixture.confirmedId("NF04_SRE");
        holder.reload();

        MvcResult units = mockMvc.perform(get("/api/feature-enablement/units").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        String body = units.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).contains("\"key\":\"NF04\"").contains("\"effectiveOpen\":true")
                .contains("\"key\":\"NF03\"").contains("\"state\":\"CLOSED\"").contains("state.CLOSED")
                .doesNotContain(SIGNER_NAME);
        assertThat(mockMvc.perform(get("/api/feature-enablement/sign-offs").with(as(admin, "管理者")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .as("署名の一覧に氏名を返さない（FE-AC-011-02）").doesNotContain(SIGNER_NAME).contains("NF04_SRE");
        String detail = mockMvc.perform(get("/api/feature-enablement/sign-offs/" + signOffId).with(as(admin, "管理者")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains(SIGNER_NAME).doesNotContain("storedName").doesNotContain("originalName");
        mockMvc.perform(get("/api/feature-enablement/units/NF04").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unit.key").value("NF04"))
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.state").value("OPEN"))
                .andExpect(jsonPath("$.data.opened.openedBy").value(admin.userId()))
                .andExpect(jsonPath("$.data.opened.reason").value("fixture"))
                .andExpect(jsonPath("$.data.signOffs[0].status").value("CONFIRMED"));
        mockMvc.perform(get("/api/feature-enablement/catalog").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.manualCloseReasons[0]").value("MANUAL_OWNER_DECISION"));
        mockMvc.perform(get("/api/feature-enablement/events").param("size", "5000").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(200));
    }

    /** FE-B01: NF01 二者確認の詳細は閉鎖の dialog の警告に二者確認を含む有効なテンプレートの件数を返す（FS 4.9.5 の (3)）。 */
    @Test
    void NF01二者確認の詳細は閉鎖の警告に二者確認を含む有効なテンプレートの件数を返す() throws Exception {
        Long before = jdbc.queryForObject("SELECT COUNT(*) FROM m_lifecycle_template t WHERE t.deleted_flag = 0 "
                + "AND t.status = 'ACTIVE' AND EXISTS (SELECT 1 FROM m_lifecycle_template_task tt WHERE tt.template_id = t.id "
                + "AND tt.deleted_flag = 0 AND tt.evidence_type = 'DUAL_CONFIRMATION')", Long.class);
        jdbc.update("INSERT INTO m_lifecycle_template (template_type, name, version_no, status, valid_from) "
                + "VALUES ('FEB01-API', 'FE-B01', 1, 'ACTIVE', ?)", SIGNED);
        Long template = jdbc.queryForObject("SELECT id FROM m_lifecycle_template WHERE template_type = 'FEB01-API'",
                Long.class);
        jdbc.update("INSERT INTO m_lifecycle_template_task (template_id, task_code, task_name, assignee_rule, evidence_type) "
                + "VALUES (?, 'DUAL1', '二者確認', 'ROLE', 'DUAL_CONFIRMATION')", template);

        mockMvc.perform(get("/api/feature-enablement/units/NF01_DUAL_CONFIRMATION").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.closeWarnings[0].code").value("dualConfirmation.activeDualTemplates"))
                .andExpect(jsonPath("$.data.closeWarnings[0].count").value(before + 1));
        mockMvc.perform(get("/api/feature-enablement/units/NF04").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.closeWarnings").isEmpty());
        // 親の NF01 本体の閉鎖は開いている二者確認も閉じるため、二者確認が開いている間は NF01 の詳細にも同じ警告を出す（復審 P3-2）
        mockMvc.perform(get("/api/feature-enablement/units/NF01").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.closeWarnings").isEmpty());
        fixture.openDirectly(Feature.NF01_DUAL_CONFIRMATION, admin);
        holder.reload();
        mockMvc.perform(get("/api/feature-enablement/units/NF01").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.closeWarnings[0].code").value("dualConfirmation.activeDualTemplates"))
                .andExpect(jsonPath("$.data.closeWarnings[0].count").value(before + 1));
    }

    @Test
    void 営業とHRとマネージャーはgroupの有無に関わらず画面もAPIも403() throws Exception {
        long copiedAdminGroup = copiedAdminGroup();
        for (String role : List.of("営業", "HR", "マネージャー")) {
            FeatureEnablementActor withoutGroup = fixture.user(role);
            FeatureEnablementActor withGroup = fixture.user(role);
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", withGroup.userId(), copiedAdminGroup);
            for (FeatureEnablementActor user : List.of(withoutGroup, withGroup)) {
                mockMvc.perform(get("/api/feature-enablement/units").with(as(user, role)))
                        .andExpect(status().isForbidden());
                mockMvc.perform(post("/api/feature-enablement/units/NF03/open-preview").with(as(user, role)).with(csrf()))
                        .andExpect(status().isForbidden());
                mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(user, role)).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(openBody(-1, "0".repeat(64), "試験", true)))
                        .andExpect(status().isForbidden());
                mockMvc.perform(post("/api/feature-enablement/units/NF03/close").with(as(user, role)).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"expectedVersion\":0,\"reason\":\"MANUAL_OTHER\"}"))
                        .andExpect(status().isForbidden());
                mockMvc.perform(get("/feature-enablement").with(as(user, role))).andExpect(status().isForbidden());
            }
        }
        assertThat(fixture.state(Feature.NF03)).isEqualTo("CLOSED");
    }

    /**
     * FE-B03（復審 rb-fe-b-656d71b8 の P3-4）・ENT-FE-C1: 設定の一覧（{@code GET /settings}）と変更（{@code PUT /settings/{key}}）も、
     * 営業・HR・マネージャーは group の有無に関わらず 403、CSRF の無い変更は管理者でも 403、未認証は 401。管理者は1名で確かめて変えられ、
     * 一覧は変えた値が portal に効く源かを返す。
     */
    @Test
    void 設定の一覧と変更も管理者だけでCSRFが要り管理者1名で確かめて変えられる() throws Exception {
        String url = "/api/feature-enablement/settings/nf02-customer-portal.visible-since";
        String body = "{\"expectedVersion\":-1,\"value\":\"2027-04-01T00:00:00+09:00\",\"reason\":\"試験のため\","
                + "\"acknowledged\":true}";
        long copiedAdminGroup = copiedAdminGroup();
        for (String role : List.of("営業", "HR", "マネージャー")) {
            FeatureEnablementActor withoutGroup = fixture.user(role);
            FeatureEnablementActor withGroup = fixture.user(role);
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", withGroup.userId(), copiedAdminGroup);
            for (FeatureEnablementActor user : List.of(withoutGroup, withGroup)) {
                mockMvc.perform(get("/api/feature-enablement/settings").with(as(user, role)))
                        .andExpect(status().isForbidden());
                mockMvc.perform(post(url + "/preview").with(as(user, role)).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(status().isForbidden());
                mockMvc.perform(put(url).with(as(user, role)).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(status().isForbidden());
            }
        }
        mockMvc.perform(get("/api/feature-enablement/settings")).andExpect(status().isUnauthorized());
        mockMvc.perform(put(url).with(as(admin, "管理者"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/feature-enablement/settings").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].key").value("nf02-customer-portal.visible-since"))
                .andExpect(jsonPath("$.data[0].version").value(-1))
                .andExpect(jsonPath("$.data[0].effective").value(true));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_setting WHERE tenant_id = 'default'",
                Long.class)).isZero();

        mockMvc.perform(post(url + "/preview").with(as(admin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.direction").value("WIDEN"))
                .andExpect(jsonPath("$.data.before").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.after").value("2027-04-01T00:00:00+09:00"));
        mockMvc.perform(put(url).with(as(admin, "管理者")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("\"acknowledged\":true", "\"acknowledged\":false")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(url).with(as(admin, "管理者")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("試験のため", " ")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(url).with(as(admin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.changedBy").value(admin.userId()));
        mockMvc.perform(put(url).with(as(otherAdmin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body.replace("2027-04", "2027-05")))
                .andExpect(status().isConflict());
    }

    @Test
    void 未認証のAPIは401で画面はloginへ送りCSRFの無いPOSTは403() throws Exception {
        mockMvc.perform(get("/api/feature-enablement/units")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/feature-enablement").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/api/feature-enablement/units/NF04/evaluate").with(as(admin, "管理者")))
                .andExpect(status().isForbidden());
    }

    @Test
    void 再評価は結果を返すだけで状態を遷移させず1分に1回まで() throws Exception {
        fixture.confirmedSignOffs(Feature.NF04, SIGNED, EXPIRES);
        fixture.openDirectly(Feature.NF04, admin);
        jdbc.update("UPDATE t_feature_sign_off SET status = 'REVOKED', ended_by = ?, ended_at = TIMESTAMP "
                + "'2026-11-23 09:00:00', end_reason = 'TEST' WHERE tenant_id = 'default' AND kind_code = 'NF04_PRIVACY' "
                + "AND status = 'CONFIRMED'", otherAdmin.userId());
        holder.reload();
        long eventsBefore = fixture.countEvents("FEATURE", "AUTO_CLOSED");

        mockMvc.perform(post("/api/feature-enablement/units/NF04/evaluate").with(as(admin, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.purpose").value("DISPLAY"))
                .andExpect(jsonPath("$.data.failing").value(org.hamcrest.Matchers.greaterThan(0)));

        assertThat(fixture.state(Feature.NF04)).as("再評価は状態を遷移させない（閉じるのは定期の評価）").isEqualTo("OPEN");
        assertThat(fixture.countEvents("FEATURE", "AUTO_CLOSED")).isEqualTo(eventsBefore);
        mockMvc.perform(get("/api/feature-enablement/units").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"purpose\":\"DISPLAY\"")));
        mockMvc.perform(post("/api/feature-enablement/units/NF04/evaluate").with(as(admin, "管理者")).with(csrf()))
                .andExpect(status().isTooManyRequests());
        clock.advance(java.time.Duration.ofMinutes(1));
        mockMvc.perform(post("/api/feature-enablement/units/NF04/evaluate").with(as(admin, "管理者")).with(csrf()))
                .andExpect(status().isOk());
    }

    /**
     * ENT-FE-C1: 画面と同じ順序（内容の確認 → 理由と確認の印を付けて実行）で、管理者1名が開ける。内容が変わった・条件が成り立たない時は
     * 409 で、応答の data に種類と成り立たない条件（業務の言葉の区分）を返す。申請の API は無い。
     */
    @Test
    void 管理者1名が内容を確かめて開き内容の変化と条件の不成立は409で種類と条件を返す() throws Exception {
        String preview = mockMvc.perform(post("/api/feature-enablement/units/NF03/open-preview").with(as(admin, "管理者"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(-1))
                .andExpect(jsonPath("$.data.openable").value(true))
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andExpect(jsonPath("$.data.evaluation.checks[0].guide").value("master"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String fingerprint = com.jayway.jsonpath.JsonPath.read(preview, "$.data.operationFingerprint");
        // 版・理由・印の欠落は 400
        for (String invalid : List.of(openBody(-1, fingerprint, "", true), openBody(-1, fingerprint, "試験", false),
                openBody(-2, fingerprint, "試験", true), "{\"operationFingerprint\":\"" + fingerprint
                        + "\",\"reason\":\"試験\",\"acknowledged\":true}")) {
            mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(admin, "管理者")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        }
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(admin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(-1, "0".repeat(64), "試験", true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.data.kind").value("CONTENT_CHANGED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("error."))));
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(admin, "管理者"))
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(-1, fingerprint, "試験", true)))
                .andExpect(status().isForbidden());
        assertThat(fixture.state(Feature.NF03)).isEqualTo("CLOSED");

        // 条件の不成立（親が閉じている）は 409 で、成り立たない条件を業務の言葉の区分と一緒に返す
        String child = mockMvc.perform(post("/api/feature-enablement/units/NF03_CERTIFICATION_PII/open-preview")
                        .with(as(admin, "管理者")).with(csrf()))
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/feature-enablement/units/NF03_CERTIFICATION_PII/open").with(as(admin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(-1,
                                com.jayway.jsonpath.JsonPath.read(child, "$.data.operationFingerprint"), "試験", true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.kind").value("CONDITIONS_UNSATISFIED"))
                .andExpect(jsonPath("$.data.conditions[0].guide").value("parent"))
                .andExpect(jsonPath("$.data.conditions[0].guideUnit").value("NF03"))
                .andExpect(jsonPath("$.data.conditions[0].guideScreen").value("units"))
                .andExpect(result -> assertThat((String) com.jayway.jsonpath.JsonPath.read(result.getResponse()
                        .getContentAsString(StandardCharsets.UTF_8), "$.data.reference"))
                        .as("応答の番号は要求の correlation id（log から条件の code を追える）")
                        .isEqualTo(result.getResponse().getHeader("X-Correlation-ID")));

        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(admin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(-1, fingerprint, "試験のため", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("OPEN"))
                .andExpect(jsonPath("$.data.version").value(0));
        assertThat(fixture.state(Feature.NF03)).isEqualTo("OPEN");
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").with(as(otherAdmin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(openBody(-1, fingerprint, "試験のため", true)))
                .andExpect(status().isConflict());

        // 閉鎖も版が要る
        mockMvc.perform(post("/api/feature-enablement/units/NF03/close").with(as(otherAdmin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"MANUAL_OTHER\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/feature-enablement/units/NF03/close").with(as(otherAdmin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":9,\"reason\":\"MANUAL_OTHER\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/feature-enablement/units/NF03/close").with(as(otherAdmin, "管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":0,\"reason\":\"MANUAL_OTHER\",\"note\":\"作業の切替えのため\"}"))
                .andExpect(status().isOk());
        assertThat(fixture.state(Feature.NF03)).isEqualTo("MANUALLY_CLOSED");
        // 試験の transaction は commit しないので、snapshot を読み直す（本番では commit の後に読み直す）
        holder.reload();
        mockMvc.perform(get("/api/feature-enablement/units").with(as(admin, "管理者")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"closedReasonKey\":\"MANUAL_OTHER\"")));
        mockMvc.perform(get("/api/feature-enablement/events").param("subjectType", "FEATURE").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].reasonKey").value("MANUAL_OTHER"))
                .andExpect(jsonPath("$.data.records[0].reason").value("作業の切替えのため"))
                .andExpect(jsonPath("$.data.records[1].reason").value("試験のため"));
        mockMvc.perform(get("/api/feature-enablement/units/NF03").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("MANUALLY_CLOSED"));
        // 履歴の事象のうち閉鎖ではないものは、「足りなくなった」ではなく事象に合う区分で返す（P3-9）
        jdbc.update("INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, event_type, reason_code, "
                + "actor_type, generation, occurred_at) VALUES ('default', 'FEATURE', 'NF03', 'EVALUATION_UNVERIFIABLE', "
                + "'legalEntity.unverifiable', 'SYSTEM', 99, TIMESTAMP '2026-11-23 10:00:00')");
        mockMvc.perform(get("/api/feature-enablement/events").param("subjectType", "FEATURE").with(as(admin, "管理者")))
                .andExpect(jsonPath("$.data.records[0].reasonKey").value("UNVERIFIABLE"))
                .andExpect(jsonPath("$.data.records[0].reasonGuide").value("legalEntityUnresolvedUnreadable"));

        // 申請の API は無い（開く操作は申請を経ない）
        for (String gone : List.of("/api/feature-enablement/requests", "/api/feature-enablement/requests/1/approve")) {
            mockMvc.perform(post(gone).with(as(admin, "管理者")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"OPEN\",\"target\":\"NF03\",\"expectedVersion\":0}"))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(get("/api/feature-enablement/sign-off-extensions").with(as(admin, "管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    /** ENT-FE-C2b（P3-15）: NF05 は、接続の内容を確かめた印（{@code configurationAcknowledged}）が無い・false の要求を 400 にする。 */
    @Test
    void NF05を開くAPIは接続の内容を確かめた印が無ければ400で開かない() throws Exception {
        for (Feature feature : List.of(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND)) {
            String body = openBody(-1, "0".repeat(64), "試験のため", true);
            for (String invalid : List.of(body, body.replace("}", ",\"configurationAcknowledged\":false}"),
                    body.replace("}", ",\"configurationAcknowledged\":null}"))) {
                mockMvc.perform(post("/api/feature-enablement/units/" + feature.name() + "/open").with(as(admin, "管理者"))
                                .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(invalid))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.message").value("接続の内容を確かめ、「この内容で開く」の印を付けてください"));
            }
            // 印があれば次の検査（内容の確認と違う）へ進む
            mockMvc.perform(post("/api/feature-enablement/units/" + feature.name() + "/open").with(as(admin, "管理者"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(body.replace("}", ",\"configurationAcknowledged\":true}")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.data.kind").value("CONTENT_CHANGED"));
            assertThat(fixture.state(feature)).isEqualTo("CLOSED");
        }
    }

    @Test
    void 署名の登録と確認と文書の取得ができる() throws Exception {
        byte[] pdf = "%PDF-1.7\n1 0 obj<<>>endobj\n% api\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
        MvcResult registered = mockMvc.perform(multipart("/api/feature-enablement/sign-offs")
                        .file(new MockMultipartFile("file", "sre.pdf", "application/pdf", pdf))
                        .param("kindCode", "NF04_SRE").param("reference", "SRE-2026-1122").param("signerRole", "SRE")
                        .param("signerName", SIGNER_NAME).param("signedOn", "2026-11-22").param("expiresOn", "2027-11-22")
                        .with(as(admin, "管理者")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REGISTERED"))
                .andReturn();
        String registeredBody = registered.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(registeredBody).doesNotContain(SIGNER_NAME);
        Number signOffId = com.jayway.jsonpath.JsonPath.read(registeredBody, "$.data.id");
        mockMvc.perform(post("/api/feature-enablement/sign-offs/" + signOffId + "/confirm").with(as(otherAdmin, "管理者"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        mockMvc.perform(get("/api/feature-enablement/sign-offs/" + signOffId + "/document").with(as(admin, "管理者")))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PDF))
                .andExpect(content().bytes(pdf));
    }

    /** A2 の復審 P3-3: file の部を欠いた署名の登録は Spring の既定の 400 ではなく、文書が必要という業務の 400 を JSON で返す。 */
    @Test
    void 文書の部を欠いた署名の登録は文書が必要という400で行を作らない() throws Exception {
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_sign_off WHERE tenant_id = ?",
                Integer.class, FeatureEnablementH2Fixture.TENANT);
        mockMvc.perform(multipart("/api/feature-enablement/sign-offs")
                        .param("kindCode", "NF04_SRE").param("reference", "SRE-2026-1123").param("signerRole", "SRE")
                        .param("signerName", SIGNER_NAME).param("signedOn", "2026-11-22").param("expiresOn", "2027-11-22")
                        .with(as(admin, "管理者")).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("署名の文書（PDF）を添付してください"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_sign_off WHERE tenant_id = ?", Integer.class,
                FeatureEnablementH2Fixture.TENANT)).isEqualTo(before);
    }

    private static String openBody(int version, String fingerprint, String reason, boolean acknowledged) {
        return "{\"expectedVersion\":" + version + ",\"operationFingerprint\":\"" + fingerprint + "\",\"reason\":\""
                + reason + "\",\"acknowledged\":" + acknowledged + "}";
    }

    /** 管理者の '*' を誤って複製した group（非管理者に付けても SecurityConfig と isAdminOnlyAction が拒否する）。 */
    private long copiedAdminGroup() {
        String key = "fe-copied-admin-" + System.nanoTime();
        jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES ('default', ?, '複製された管理者group', 1, 0)", key);
        long id = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = 'default' AND group_key = ?",
                Long.class, key);
        jdbc.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES ('default', ?, '*', 0, 0)", id);
        return id;
    }

    private static RequestPostProcessor as(FeatureEnablementActor actor, String role) {
        SysUser user = new SysUser();
        user.setId(actor.userId());
        user.setUsername(actor.username());
        user.setPassword("pw");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId(FeatureEnablementH2Fixture.TENANT);
        user.setDeletedFlag(0);
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
