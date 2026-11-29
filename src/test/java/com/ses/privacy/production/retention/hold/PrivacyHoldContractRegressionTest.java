package com.ses.privacy.production.retention.hold;

import com.ses.privacy.foundation.PrivacyJournalPort;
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

    /** V1 の event に残っている request_hash（決定の ID を束縛していた。実装と別に計算した値）。 */
    private static final String V1_HASH = "433fba701d2ae027bde247720eb4f0b358f3aeada0ab8df2a96749bcfd6fa32a";

    /** 版だけを V2 に上げ、決定の ID の位置は残して値を持たない（null の符号化）。項目の順と符号化は V1 と同じ。 */
    @Test
    void 開始のcommandのrequest_hashは版だけがV2になり項目の順と符号化は変わらない() {
        assertThat(PrivacyHoldService.REQUEST_DOMAIN).isEqualTo("NF07-HOLD-REQUEST-V2");
        assertThat(requestHash(null)).isEqualTo("b8fff536dc4753f8e64bc0b4d07c48c9c0618d35e25754c22f55af214fb51a80");
        assertThat(requestHash(null)).isNotEqualTo(V1_HASH)
                .as("V1 で値を null にしただけの hash とも違う（版で区別できる）")
                .isNotEqualTo("150708e4b6fc0fb83b5f8d91d47c61aa445bfa455db8288f45f5254c134d9b4c");
    }

    /**
     * V1 の event（決定の ID を束縛した request_hash）と V2 の event が同じ Journal に混ざっても、読取り・chain の検証・追い付き・gate は
     * 変わらない（どれも request_hash を作り直さない）。
     */
    @Test
    void V1とV2のeventが混ざっても照合と追い付きとgateは変わらない() {
        PrivacyHoldTestFixture fixture = new PrivacyHoldTestFixture("nf07-hold-v1v2-" + java.util.UUID.randomUUID());
        try {
            fixture.defaultCatalog();
            PrivacyHoldStartResult v2 = fixture.service.start(
                    fixture.subjectRequest("ENGINEER:10", "ACCEPT_RISK", "ACCEPT_RISK"));
            String v2Hash = fixture.journal.events(new PrivacyJournalPort.JournalPartition(PrivacyHoldTestFixture.TENANT,
                    "ENGINEER:10")).get(0).requestHash();
            assertThat(v2Hash).matches("[0-9a-f]{64}").isNotEqualTo(V1_HASH);

            // 以前の版が書いた event（projection はまだ無い）
            PrivacyHoldPartitions.Ids old = PrivacyHoldPartitions.newIds();
            fixture.journal.append(PrivacyJournalPort.JournalCommand.create(old.commandId(),
                    new PrivacyJournalPort.JournalPartition(PrivacyHoldTestFixture.TENANT, "ENGINEER:20"), 0,
                    PrivacyJournalPort.CommandType.HOLD_STARTED, old.holdId(), null, V1_HASH, null, 0, null));
            assertThat(fixture.reconciler.reconcileTenant(PrivacyHoldTestFixture.TENANT))
                    .contains(PrivacyHoldProjectionReconciler.Outcome.CAUGHT_UP);
            assertThat(fixture.reconciler.reconcileTenant(PrivacyHoldTestFixture.TENANT))
                    .doesNotContain(PrivacyHoldProjectionReconciler.Outcome.CAUGHT_UP);

            // V1 の後に V2 をもう1件始められ、gate はどちらの対象も守る
            fixture.service.start(fixture.subjectRequest("ENGINEER:30", "ACCEPT_RISK", "ACCEPT_RISK"));
            PrivacyHoldGate.Decision decision = fixture.gate.evaluate(PrivacyHoldTestFixture.TENANT);
            assertThat(decision.state()).isEqualTo(PrivacyHoldGate.State.VERIFIED);
            assertThat(decision.heldSubjects()).containsExactlyInAnyOrder("ENGINEER:10", "ENGINEER:20", "ENGINEER:30");
            assertThat(fixture.service.overview().holds()).extracting(PrivacyHoldOverview.HoldEntry::holdId)
                    .contains(v2.holdId(), old.holdId());
            assertThat(fixture.journal.events(new PrivacyJournalPort.JournalPartition(PrivacyHoldTestFixture.TENANT,
                    "ENGINEER:20")).get(0).requestHash()).as("V1 の値を書き換えない").isEqualTo(V1_HASH);
        } finally {
            fixture.dropSchema();
        }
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
