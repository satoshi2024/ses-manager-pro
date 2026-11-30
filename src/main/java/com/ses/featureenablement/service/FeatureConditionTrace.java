package com.ses.featureenablement.service;

import com.ses.common.util.CorrelationContext;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureEvaluation;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 画面に条件の code を出さない（requirements §2 の D-13）代わりに、システムの管理担当が、画面の番号から足りない条件を追えるように残す
 * INFO log（ENT-FE-C1b）。1回の操作に1行で、開放単位の key と成り立たない条件の code だけを書く（値・氏名・理由を含めない）。
 *
 * <p>番号は要求の correlation id（応答の header {@code X-Correlation-ID}・他の log と同じ値）。画面は「システムの管理担当に伝える番号」として
 * 出す。log は {@code FEATURE_ENABLEMENT_CONDITION} と番号で引く。</p>
 */
@Slf4j
public final class FeatureConditionTrace {

    /** log の先頭の語（検索に使う）。 */
    public static final String EVENT = "FEATURE_ENABLEMENT_CONDITION";

    private FeatureConditionTrace() {
    }

    /**
     * 記録して番号を返す。
     *
     * @param operation 操作（{@code preview}・{@code open}・{@code detail}）
     * @param outcome   結果（{@code ALLOWED}・{@code CONDITIONS_UNSATISFIED}・{@code CONTENT_CHANGED} 等の固定の語）
     * @param failing   成り立たない条件（ADVISORY を除く）
     * @param reasons   開いているのに使えない理由の code（無ければ空）
     */
    static String record(String operation, Feature feature, String outcome, List<FeatureConditionCheck> failing,
                         Collection<String> reasons) {
        String reference = reference();
        log.info("{} operation={} feature={} outcome={} failing=[{}] reasons=[{}] reference={}", EVENT, operation,
                feature.name(), outcome, failing.stream().map(FeatureConditionTrace::text).collect(Collectors.joining(",")),
                String.join(",", reasons), reference);
        return reference;
    }

    static String record(String operation, Feature feature, String outcome, FeatureEvaluation evaluation) {
        return record(operation, feature, outcome, evaluation.blocking(), List.of());
    }

    /** 条件の code・成否と、複数の違反をまとめた条件の内訳の code。 */
    private static String text(FeatureConditionCheck check) {
        return check.code() + "=" + check.status().name()
                + (check.detailCodes().isEmpty() ? "" : "(" + String.join("|", check.detailCodes()) + ")");
    }

    /** 要求の番号（要求の外では新しい番号。MDC は変えない）。 */
    private static String reference() {
        String current = CorrelationContext.current();
        return current == null ? "corr-" + UUID.randomUUID() : current;
    }
}
