package com.ses.featureenablement.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ses.common.util.CorrelationContext;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C1b（review P2-2）: 画面に条件の code を出さない代わりの INFO log。1回の操作に1行で、開放単位の key・成り立たない条件の code・番号
 * （要求の correlation id）だけを書く。
 */
class FeatureConditionTraceTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(FeatureConditionTrace.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level level;

    @BeforeEach
    void attach() {
        level = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
        logger.setLevel(level);
        CorrelationContext.clear();
    }

    @Test
    void 成り立たない条件のcodeだけを1行に書き番号は要求のcorrelation_idになる() {
        String reference = CorrelationContext.begin(null);
        FeatureEvaluation evaluation = new FeatureEvaluation(Feature.NF06, FeatureEvaluationContext.Purpose.OPEN, List.of(
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null),
                new FeatureConditionCheck("importCenter.permission.otherGroupAllowed[count=2]",
                        FeatureConditionCheck.Category.AUTO, null, FeatureConditionCheck.Status.UNSATISFIED, false, null,
                        List.of("importCenter.permission.otherGroupAllowed[count=2]")),
                FeatureConditionCheck.unverifiable("importCenter.legalEntity.unverifiable",
                        FeatureConditionCheck.Category.AUTO),
                FeatureConditionCheck.unsatisfied("scheduling.disabled", FeatureConditionCheck.Category.ADVISORY, false)),
                Instant.EPOCH);

        assertThat(FeatureConditionTrace.record("preview", Feature.NF06, "CONDITIONS_UNSATISFIED", evaluation))
                .isEqualTo(reference);

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage()).isEqualTo("FEATURE_ENABLEMENT_CONDITION operation=preview feature=NF06 "
                    + "outcome=CONDITIONS_UNSATISFIED failing=[importCenter.permission.otherGroupAllowed[count=2]=UNSATISFIED("
                    + "importCenter.permission.otherGroupAllowed[count=2]),importCenter.legalEntity.unverifiable=UNVERIFIABLE] "
                    + "reasons=[] reference=" + reference);
        });
    }

    @Test
    void 要求の外では新しい番号を返しMDCを変えず使えない理由のcodeも書く() {
        String first = FeatureConditionTrace.record("detail", Feature.NF03, "OPEN", List.of(), List.of("snapshot.stale"));
        String second = FeatureConditionTrace.record("detail", Feature.NF03, "OPEN", List.of(), List.of());
        assertThat(first).startsWith("corr-").isNotEqualTo(second);
        assertThat(CorrelationContext.current()).isNull();
        assertThat(appender.list).first().satisfies(event -> assertThat(event.getFormattedMessage())
                .contains("failing=[] reasons=[snapshot.stale] reference=" + first));
    }
}
