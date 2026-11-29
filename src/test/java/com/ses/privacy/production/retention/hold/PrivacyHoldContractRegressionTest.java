package com.ses.privacy.production.retention.hold;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 保全（hold）の記録と gate の契約を固定する（ENT-FE-C3）。署名・決定の束縛を撤去しても、hold の gate は機能の開閉・決定・設定を読まない
 * ままで、開始の command の {@code request_hash} の正規形（項目の順と符号化）は変わらない。値は実装と別に計算した定数で照合する。
 */
class PrivacyHoldContractRegressionTest {

    @Test
    void 開始のcommandのrequest_hashは項目の順と符号化が変わらない() {
        assertThat(requestHash("D05-NF07-TEST-001"))
                .isEqualTo("433fba701d2ae027bde247720eb4f0b358f3aeada0ab8df2a96749bcfd6fa32a");
    }

    @Test
    void holdのgateと破壊的経路の入口と孤児清掃の守りは機能の開閉と決定と設定を読まない() {
        for (Class<?> type : List.of(PrivacyHoldGate.class, PrivacyHoldPathGuard.class,
                PrivacyHoldFileReferenceProvider.class)) {
            List<String> dependencies = new ArrayList<>();
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                for (Class<?> parameter : constructor.getParameterTypes()) {
                    dependencies.add(parameter.getName());
                }
            }
            for (Field field : type.getDeclaredFields()) {
                dependencies.add(field.getType().getName());
            }
            assertThat(dependencies).as(type.getSimpleName()).noneMatch(name -> name.contains("FeatureSwitch")
                    || name.contains("FeatureEnablement") || name.contains("Approval") || name.contains("Decision")
                    || name.contains("Subgate") || name.contains("PrivacyFeatureProperties")
                    || name.contains("PrivacyDsar"));
        }
    }

    private static String requestHash(String decisionId) {
        Map<String, PrivacyHoldChoice> choices = new LinkedHashMap<>();
        choices.put("INTEGRATION_HUB_AUDIT", PrivacyHoldChoice.DATA_ELEMENT_HOLD);
        choices.put("DOCUMENT:IMPORT", PrivacyHoldChoice.ACCEPT_RISK);
        return PrivacyHoldService.requestHash("default", "ph-golden", PrivacyHoldTargetType.SUBJECT,
                new PrivacyHoldService.Validated("ENGINEER:10", "ENGINEER:10", "LITIGATION",
                        PrivacyHoldService.sha256("理由"), "TICKET-1"), 1L, Instant.parse("2026-11-16T03:00:00Z"),
                decisionId, choices);
    }
}
