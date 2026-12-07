package com.ses.controller.page;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;


import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * FE-B02（feature-enablement-console design §8.3）: DB の源で、NF06 の開放状態が閉なら取込センターの画面・API・
 * サイドバー導線は管理者にも出ず（{@link ImportCenterPageFeatureOffTest} の property の源と同じ 404）、開けば画面が出る
 * （{@link ImportCenterPageControllerTest} と同じ）。自動で閉じた時も upload だけでなく NF06 全体が 404 になる。
 * 開放状態の行は試験の transaction の中で入れ、rollback で消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional
class ImportCenterPageDatabaseSourceTest {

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
    @Autowired
    private com.ses.featureenablement.evaluation.FeatureEnablementEvaluationService evaluation;

    private FeatureEnablementH2Fixture fixture;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    @WithMockUser(username = "nf06-db-admin", roles = "管理者")
    void NF06が閉なら管理者でも画面とAPIが404で開けば画面が出て自動で閉じると全体が404になる() throws Exception {
        holder.reload();
        mockMvc.perform(get("/import-center")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/import-center/sources"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        assertThat(mockMvc.perform(get("/dashboard")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).doesNotContain("href=\"/import-center\"");

        FeatureEnablementActor requester = fixture.admin();
        fixture.openDirectly(Feature.NF06, requester);
        holder.reload();
        mockMvc.perform(get("/import-center"))
                .andExpect(status().isOk())
                .andExpect(view().name("import-center/index"));

        // 実際の自動閉鎖の経路（NF06 の評価器 → 定期の評価 → 自動閉鎖の書込み）。名単が無いため閉じる
        evaluation.evaluateOpenUnits(com.ses.featureenablement.condition.FeatureEvaluationContext.Purpose.PERIODIC, false);
        assertThat(fixture.state(Feature.NF06)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF06)).isEqualTo("importCenter.admission.sourceCodes.missing");
        assertThat(fixture.countEvents("FEATURE", "AUTO_CLOSED")).isEqualTo(1);
        assertThat(fixture.countAudit("FEATURE_AUTO_CLOSED")).isEqualTo(1);
        mockMvc.perform(get("/import-center")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/import-center/sources")).andExpect(status().isNotFound());
    }
}
