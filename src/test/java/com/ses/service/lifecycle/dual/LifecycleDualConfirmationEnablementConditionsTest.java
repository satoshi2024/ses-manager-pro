package com.ses.service.lifecycle.dual;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.service.FeatureEnablementCloseWarningSource;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.LifecycleTemplateTaskMapper;
import com.ses.service.lifecycle.impl.LifecycleTemplateServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FE-B01（feature-enablement-console design §8.2、requirements §6.2）: NF01 二者確認の開放の条件。
 *
 * <ul>
 *   <li>証跡種別の許可値の外の行（テンプレートのタスク定義・案件のタスク。FS 4.9.5 の (1)(2)）があれば不成立。H2 でも同じ SQL で
 *       大文字小文字・全角英字・NBSP・末尾の NUL の揺れを検出し、全ての許可値は検出しない。照会の失敗は評価できない類。</li>
 *   <li>閉鎖の警告は二者確認を含む有効なテンプレートの件数（FS 4.9.5 の (3)）。</li>
 * </ul>
 * 行は試験の transaction の中で入れ、rollback で消す（件数は試験の前の値からの増分で比べる）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LifecycleDualConfirmationEnablementConditionsTest {

    private static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired
    private LifecycleTemplateTaskMapper templateTaskMapper;
    @Autowired
    private LifecycleTaskMapper taskMapper;
    @Autowired
    private JdbcTemplate jdbc;

    /** ENT-FE-C1（requirements §2 の D-12）: 条件は証跡種別だけで、Privacy 署名の参照を見ない。 */
    @Test
    void 条件は証跡種別だけで署名の参照を見ない() {
        List<FeatureConditionCheck> checks = conditions().evaluate(Feature.NF01_DUAL_CONFIRMATION, context());
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).code()).startsWith(LifecycleDualConfirmationEnablementConditions.CODE_EVIDENCE_TYPES + ".");
    }

    @Test
    void 全ての許可値は検出せず照合順序で同一視される揺れはテンプレートとタスクの両方で検出する() {
        long baseTemplateTasks = templateTaskMapper.countEvidenceTypesOutsideAllowed();
        long baseTasks = taskMapper.countEvidenceTypesOutsideAllowed();
        long template = template("ACTIVE");
        long caseId = lifecycleCase(template);
        for (String allowed : LifecycleTemplateServiceImpl.EVIDENCE_TYPES) {
            templateTask(template, allowed);
            task(caseId, allowed);
        }
        LifecycleDualConfirmationEnablementConditions conditions = conditions();
        assertThat(templateTaskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTemplateTasks);
        assertThat(taskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTasks);

        // 小文字・全角英字・NBSP・ゼロ幅空白・末尾の NUL（BINARY(N) の 0x00 の埋めと同じ byte）
        // 見えない文字は escape で書く（編集・整形で正規化されて case が消えないように。復審 rb-fe-b P3-7）
        List<String> variants = List.of("dual_confirmation", "ＮＯＮＥ", "NONE\u00A0",
                "DOCUMENT\u200B_LINK", "NONE\u0000");
        for (String variant : variants) {
            templateTask(template, variant);
        }
        task(caseId, "Dual_Confirmation");
        assertThat(templateTaskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTemplateTasks + variants.size());
        assertThat(taskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTasks + 1);
        FeatureConditionCheck check = conditions.evidenceTypes();
        assertThat(check.status()).isEqualTo(FeatureConditionCheck.Status.UNSATISFIED);
        assertThat(check.code()).isEqualTo("dualConfirmation.evidenceTypes.outsideAllowed");
        assertThat(check.detailCodes()).contains("templateTasks[count=" + (baseTemplateTasks + variants.size()) + "]",
                "tasks[count=" + (baseTasks + 1) + "]");
        assertThat(String.join(",", check.detailCodes())).as("値を出さない").doesNotContain("dual_confirmation");

        // 論理削除した行は数えない
        jdbc.update("UPDATE m_lifecycle_template_task SET deleted_flag = 1 WHERE template_id = ?", template);
        jdbc.update("UPDATE t_lifecycle_task SET deleted_flag = 1 WHERE case_id = ?", caseId);
        assertThat(templateTaskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTemplateTasks);
        assertThat(taskMapper.countEvidenceTypesOutsideAllowed()).isEqualTo(baseTasks);
    }

    @Test
    void 揺れが無ければ成立し照会に失敗すれば評価できない類の不成立になる() {
        LifecycleTemplateTaskMapper templates = mock(LifecycleTemplateTaskMapper.class);
        LifecycleTaskMapper tasks = mock(LifecycleTaskMapper.class);
        when(templates.countEvidenceTypesOutsideAllowed()).thenReturn(0L);
        when(tasks.countEvidenceTypesOutsideAllowed()).thenReturn(0L);
        LifecycleDualConfirmationEnablementConditions ok = new LifecycleDualConfirmationEnablementConditions(templates,
                tasks);
        assertThat(ok.evidenceTypes().code()).isEqualTo("dualConfirmation.evidenceTypes.allowed");
        assertThat(ok.evidenceTypes().passing()).isTrue();

        when(tasks.countEvidenceTypesOutsideAllowed()).thenThrow(new IllegalStateException("db"));
        FeatureConditionCheck failed = ok.evidenceTypes();
        assertThat(failed.status()).isEqualTo(FeatureConditionCheck.Status.UNVERIFIABLE);
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(failed.code())).isTrue();

        // registry を通しても、照会の失敗は評価できない類（一度の失敗で自動閉鎖しない。review P2-1）
        FeatureEvaluation evaluation = new FeatureConditionRegistry(FeatureEnablementCatalog.standard(), List.of(ok))
                .evaluate(Feature.NF01_DUAL_CONFIRMATION, context());
        assertThat(evaluation.closingUnverifiable()).extracting(FeatureConditionCheck::code)
                .containsExactly("dualConfirmation.evidenceTypes.unverifiable");
        assertThat(evaluation.closingUnsatisfied()).isEmpty();
        assertThat(ok.features()).containsExactly(Feature.NF01_DUAL_CONFIRMATION);
    }

    @Test
    void 閉鎖の警告は二者確認を含む有効なテンプレートだけを数える() {
        long base = templateTaskMapper.countActiveTemplatesWithDualConfirmation();
        long active = template("ACTIVE");
        templateTask(active, "DUAL_CONFIRMATION");
        templateTask(active, "NONE");
        long inactive = template("INACTIVE");
        templateTask(inactive, "DUAL_CONFIRMATION");
        long variant = template("ACTIVE");
        templateTask(variant, "dual_confirmation");
        long deleted = template("ACTIVE");
        templateTask(deleted, "DUAL_CONFIRMATION");
        jdbc.update("UPDATE m_lifecycle_template SET deleted_flag = 1 WHERE id = ?", deleted);

        List<FeatureEnablementCloseWarningSource.CloseWarning> warnings = conditions()
                .closeWarnings(Feature.NF01_DUAL_CONFIRMATION);
        assertThat(warnings).containsExactly(new FeatureEnablementCloseWarningSource.CloseWarning(
                LifecycleDualConfirmationEnablementConditions.WARNING_ACTIVE_DUAL_TEMPLATES, base + 1));
    }

    // ---------------------------------------------------------------- helper

    private LifecycleDualConfirmationEnablementConditions conditions() {
        return new LifecycleDualConfirmationEnablementConditions(templateTaskMapper, taskMapper);
    }

    private static FeatureEvaluationContext context() {
        return new FeatureEvaluationContext("default", TODAY, Clock.fixed(NOW, ZoneOffset.UTC),
                new FeatureEnablementSnapshot(1L, NOW, NOW, true, Map.of(), Map.of(), Map.of(), Map.of()),
                FeatureEvaluationContext.Purpose.PERIODIC, Set.of(), true);
    }

    private long template(String status) {
        String type = "FEB01-" + SEQUENCE.incrementAndGet();
        jdbc.update("INSERT INTO m_lifecycle_template (template_type, name, version_no, status, valid_from) "
                + "VALUES (?, ?, 1, ?, ?)", type, "FE-B01 の試験", status, TODAY);
        return jdbc.queryForObject("SELECT id FROM m_lifecycle_template WHERE template_type = ?", Long.class, type);
    }

    private void templateTask(long templateId, String evidenceType) {
        jdbc.update("INSERT INTO m_lifecycle_template_task (template_id, task_code, task_name, assignee_rule, "
                + "evidence_type) VALUES (?, ?, ?, 'ROLE', ?)", templateId, "T" + SEQUENCE.incrementAndGet(), "タスク",
                evidenceType);
    }

    private long lifecycleCase(long templateId) {
        String caseNo = "LC-FEB01-" + SEQUENCE.incrementAndGet();
        jdbc.update("INSERT INTO t_lifecycle_case (tenant_id, case_no, lifecycle_type, engineer_id, template_id, "
                + "template_version, anchor_date, status, title, applicant_user_id, engineer_snapshot_json) "
                + "VALUES ('default', ?, 'JOIN', 1, ?, 1, ?, 'DRAFT', 'FE-B01', 1, '{}')", caseNo, templateId, TODAY);
        return jdbc.queryForObject("SELECT id FROM t_lifecycle_case WHERE case_no = ?", Long.class, caseNo);
    }

    private void task(long caseId, String evidenceType) {
        jdbc.update("INSERT INTO t_lifecycle_task (case_id, task_code, task_name, due_date, evidence_type) "
                + "VALUES (?, ?, 'タスク', ?, ?)", caseId, "T" + SEQUENCE.incrementAndGet(), TODAY, evidenceType);
    }
}
