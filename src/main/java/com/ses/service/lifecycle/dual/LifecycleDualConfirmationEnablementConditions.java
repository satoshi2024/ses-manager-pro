package com.ses.service.lifecycle.dual;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.service.FeatureEnablementCloseWarningSource;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.LifecycleTemplateTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * NF01 二者確認（{@link Feature#NF01_DUAL_CONFIRMATION}）の開放の条件（feature-enablement-console design §8.2、requirements §6.2。
 * FE-B01）。profile に依らない評価器。
 *
 * <ul>
 *   <li>{@value #CODE_EVIDENCE_TYPES}: 証跡種別が許可値一覧の外にある行（テンプレートのタスク定義と案件のタスク。FS 4.9.5 の
 *       (1)(2)）が0件。照合順序で揺れを同一視しないよう、バイト列で比べる（{@link LifecycleTemplateTaskMapper}）。照会に失敗すれば
 *       評価できない類の code（一度の失敗で閉じない。review P2-1）。継続の条件で、開いた後に揺れた行が入れば自動閉鎖する。</li>
 *   <li>閉鎖の警告: 二者確認を含む有効なテンプレートの件数（FS 4.9.5 の (3)。閉じても新しい案件へ DUAL タスクが展開され、閉じて
 *       いる間は免除だけで進むため。FS 4.9.4）。</li>
 * </ul>
 * Privacy 署名の参照の検査は requirements §2 の D-12 で無くした（ENT-FE-C1）。
 */
@Slf4j
@Component
public class LifecycleDualConfirmationEnablementConditions implements FeatureConditionEvaluator,
        FeatureEnablementCloseWarningSource {

    public static final String CODE_EVIDENCE_TYPES = "dualConfirmation.evidenceTypes";
    /** 閉鎖の警告の code（{@code featureEnablement.closeWarning.dualConfirmation.activeDualTemplates}）。 */
    public static final String WARNING_ACTIVE_DUAL_TEMPLATES = "dualConfirmation.activeDualTemplates";

    private final LifecycleTemplateTaskMapper templateTaskMapper;
    private final LifecycleTaskMapper taskMapper;

    public LifecycleDualConfirmationEnablementConditions(LifecycleTemplateTaskMapper templateTaskMapper,
                                                         LifecycleTaskMapper taskMapper) {
        this.templateTaskMapper = Objects.requireNonNull(templateTaskMapper, "templateTaskMapper");
        this.taskMapper = Objects.requireNonNull(taskMapper, "taskMapper");
    }

    @Override
    public Set<Feature> features() {
        return Set.of(Feature.NF01_DUAL_CONFIRMATION);
    }

    @Override
    public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
        return List.of(evidenceTypes());
    }

    /** 証跡種別の許可値の外の行。 */
    FeatureConditionCheck evidenceTypes() {
        long templateTasks;
        long tasks;
        try {
            templateTasks = templateTaskMapper.countEvidenceTypesOutsideAllowed();
            tasks = taskMapper.countEvidenceTypesOutsideAllowed();
        } catch (RuntimeException e) {
            log.warn("[機能の開放] 証跡種別の検査を照会できません（評価できない状態として扱います）: exceptionClass={}",
                    e.getClass().getSimpleName());
            return FeatureConditionCheck.unverifiable(CODE_EVIDENCE_TYPES + ".unverifiable",
                    FeatureConditionCheck.Category.AUTO);
        }
        if (templateTasks == 0 && tasks == 0) {
            return FeatureConditionCheck.satisfied(CODE_EVIDENCE_TYPES + ".allowed", FeatureConditionCheck.Category.AUTO,
                    null);
        }
        return new FeatureConditionCheck(CODE_EVIDENCE_TYPES + ".outsideAllowed", FeatureConditionCheck.Category.AUTO,
                FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, false, null,
                List.of("templateTasks[count=" + templateTasks + "]", "tasks[count=" + tasks + "]"));
    }

    @Override
    public List<CloseWarning> closeWarnings(Feature feature) {
        long templates = templateTaskMapper.countActiveTemplatesWithDualConfirmation();
        return templates > 0 ? List.of(new CloseWarning(WARNING_ACTIVE_DUAL_TEMPLATES, templates)) : List.of();
    }
}
