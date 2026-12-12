package com.ses.controller.api;

import com.ses.config.LoginUser;
import com.ses.config.feature.Feature;
import com.ses.entity.SysUser;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementActorPolicy;
import com.ses.featureenablement.service.FeatureEnablementOpenCommand;
import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.service.FeatureEnablementServiceImpl;
import com.ses.featureenablement.service.FeatureEnablementSettingChangeService;
import com.ses.featureenablement.service.FeatureEnablementWriteSupport;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementSnapshotLoader;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-FE-C3b（C3 の独立 review の P2-2・P3-5）: 監査の一覧と CSV は全ての管理者が読めるため、個人情報の機能の開閉と設定の変更では、理由の
 * 正文・設定の値・値から作った指紋を監査に書かない（「理由は履歴の行にある」の印だけ）。正文は履歴の行にあり、画面では個人情報の管理者だけが
 * 見られる。ほかの機能の理由の監査は従来どおり。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional(isolation = Isolation.READ_COMMITTED)
class FeatureEnablementPrivacyAuditApiTest {

    private static final String RULE = "本人確認手順書 監査試験版";
    private static final String OPEN_REASON = "開く理由の正文（個人情報の機能）";
    private static final String CLOSE_REASON = "閉じる理由の正文（個人情報の機能）";
    private static final String CHANGE_REASON = "設定を変える理由の正文（個人情報の機能）";
    private static final String OTHER_REASON = "開く理由の正文（ほかの機能）";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementWriteSupport write;
    @Autowired
    private FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private FeatureEnablementStateMapper stateMapper;
    @Autowired
    private FeatureEnablementStateSource stateSource;
    @Autowired
    private FeatureEnablementProperties properties;
    @Autowired
    private FeatureEnablementSnapshotLoader loader;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;
    @Autowired
    private FeatureEnablementSettingChangeService settings;
    @Autowired
    private Clock clock;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock testClock;

    private FeatureEnablementServiceImpl service;
    private FeatureEnablementOpenPreviewService previews;
    private FeatureEnablementActor privacyAdmin;
    private FeatureEnablementActor admin;

    @BeforeEach
    void setUp() {
        testClock.reset();
        FeatureEnablementH2Fixture fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        admin = fixture.admin();
        privacyAdmin = fixture.privacyAdmin();
        FeatureConditionRegistry registry = new FeatureConditionRegistry(catalog, List.of(new AlwaysSatisfied()));
        service = new FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog, stateMapper, stateSource, properties);
        previews = new FeatureEnablementOpenPreviewService(actorPolicy, registry, catalog, loader, stateSource,
                new FeatureEnablementEvaluationResults(), FeatureEnablementTenant.fixed(FeatureEnablementH2Fixture.TENANT),
                properties, clock);
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    void 個人情報の機能の理由と値と指紋は監査の一覧にもCSVにも出ない() throws Exception {
        settings.change(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, RULE, -1, CHANGE_REASON, true, privacyAdmin);
        FeatureEnablementOpenPreviewService.Preview preview = open(Feature.NF07_DSAR, OPEN_REASON, privacyAdmin);
        service.close(Feature.NF07_DSAR, 0, "MANUAL_OTHER", CLOSE_REASON, privacyAdmin);

        String list = read("/api/audit-logs?method=FEAT_EN&size=500", admin);
        String csv = read("/api/audit-logs/export.csv?method=FEAT_EN", admin);
        for (String body : List.of(list, csv)) {
            assertThat(body).contains("FEATURE_ENABLEMENT").contains("NF07_DSAR")
                    .doesNotContain(OPEN_REASON).doesNotContain(CLOSE_REASON).doesNotContain(CHANGE_REASON)
                    .doesNotContain(RULE).doesNotContain(preview.operationFingerprint());
        }
        for (String code : List.of("FEATURE_OPENED_REASON", "FEATURE_CLOSED_REASON", "FEATURE_SETTING_REASON")) {
            List<String> states = jdbc.queryForList("SELECT after_state FROM t_audit_log WHERE application_code = ? AND "
                    + "before_state LIKE '%NF07%' OR application_code = ? AND before_state LIKE '%nf07%'", String.class, code, code);
            assertThat(states).as("理由を書いたことの印は残す: " + code).containsExactly("{\"reason\":\"HISTORY\"}");
        }
        // 正文は履歴の行（追記専用の正本）にある
        assertThat(jdbc.queryForList("SELECT reason FROM t_feature_enablement_event WHERE reason IS NOT NULL", String.class))
                .contains(OPEN_REASON, CLOSE_REASON, CHANGE_REASON);
    }

    @Test
    void ほかの機能の理由と指紋は従来どおり監査に残る() throws Exception {
        FeatureEnablementOpenPreviewService.Preview preview = open(Feature.NF03, OTHER_REASON, admin);
        for (String path : List.of("/api/audit-logs?method=FEAT_EN&size=500", "/api/audit-logs/export.csv?method=FEAT_EN")) {
            assertThat(read(path, admin)).contains(OTHER_REASON).contains(preview.operationFingerprint());
        }
    }

    private FeatureEnablementOpenPreviewService.Preview open(Feature feature, String reason, FeatureEnablementActor actor) {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(feature, actor);
        assertThat(preview.allowed()).as("%s", preview.evaluation()).isTrue();
        assertThat(service.open(feature, new FeatureEnablementOpenCommand(preview.version(), preview.operationFingerprint(),
                reason, true), actor).opened()).isTrue();
        return preview;
    }

    private String read(String path, FeatureEnablementActor actor) throws Exception {
        var result = mockMvc.perform(get(path).with(as(actor))).andExpect(status().isOk()).andReturn();
        if (result.getRequest().isAsyncStarted()) {
            // CSV出力はストリーミング（#259）のためasync dispatchで本文を受ける
            result = mockMvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result))
                    .andExpect(status().isOk()).andReturn();
        }
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static RequestPostProcessor as(FeatureEnablementActor actor) {
        SysUser user = new SysUser();
        user.setId(actor.userId());
        user.setUsername(actor.username());
        user.setPassword("pw");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId(FeatureEnablementH2Fixture.TENANT);
        user.setDeletedFlag(0);
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    /** 固有の条件が全て成り立つ評価器（監査の本文だけを確かめる）。 */
    private static final class AlwaysSatisfied implements FeatureConditionEvaluator {

        @Override
        public Set<Feature> features() {
            return Set.of(Feature.NF07_DSAR, Feature.NF03);
        }

        @Override
        public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
            return List.of(FeatureConditionCheck.satisfied("test.satisfied", FeatureConditionCheck.Category.AUTO, null));
        }
    }
}
