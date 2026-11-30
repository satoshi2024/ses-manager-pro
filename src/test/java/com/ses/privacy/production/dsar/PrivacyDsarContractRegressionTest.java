package com.ses.privacy.production.dsar;

import com.ses.common.exception.BusinessException;
import com.ses.entity.privacy.PrivacyRequest;
import com.ses.privacy.production.ProductionPrivacyProviderRegistry;
import com.ses.privacy.production.provider.DsarDeliveryClass;
import com.ses.privacy.production.provider.PrivacyRecord;
import com.ses.privacy.production.provider.PrivacySubjectRef;
import com.ses.privacy.production.provider.ProductionPrivacyProvider;
import com.ses.privacy.production.provider.ProviderDataElement;
import com.ses.privacy.production.provider.ProviderTable;
import com.ses.privacy.production.retention.catalog.SubjectAttribution;
import com.ses.privacy.production.redaction.ThirdPartyRedactor;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 本人請求（DSAR）の記録・外部への契約を固定する（ENT-FE-C3）。署名・決定の束縛を撤去しても、既に書いた行の照合（範囲 snapshot の hash）と
 * 本人へ交付する JSON の栏位は変わらない。値は実装と別に計算した定数で照合する。
 */
class PrivacyDsarContractRegressionTest {

    private static final LocalDateTime AS_OF = LocalDateTime.of(2026, 11, 16, 10, 0, 0, 123_456_000);

    @Test
    void 範囲snapshotのhashは既存の行と同じ正規形で決定IDの行のkey名も変わらない() {
        // 1行目が版、以降 key=value を LF 終端。key 名 d06.decision-id を変えると、確定済みの case の再計算が合わなくなる
        assertThat(snapshot("D06-NF07-2026-0006").hash())
                .isEqualTo("d71c108a683e36756e34ea07b659ad7cba56c0caf796358405119532c34a7774");
        assertThat(PrivacyDsarScopeSnapshot.FORMAT_VERSION).isEqualTo("nf07-dsar-scope-snapshot-v1");
        assertThat(snapshot("D06-NF07-2026-0006").elementCount()).isEqualTo(2);
        assertThat(snapshot("D06-NF07-2026-0006").providerCount()).isEqualTo(2);
    }

    @Test
    void 範囲snapshotのhashは日本語の手順書の名称でもUTF8の同じ正規形で決まる() {
        assertThat(snapshot("本人確認手順書 第3版").hash())
                .isEqualTo("1e81718662f9da482766b661cf280cc3618b8bf387ad60f1b474e2f9e78b5b5f");
    }

    @Test
    void 範囲snapshotのhashはcaseに記録した基準だけで決まり今の設定を読まない() {
        assertThat(snapshot("D06-NF07-2026-0006")).isEqualTo(snapshot("D06-NF07-2026-0006"));
        assertThat(snapshot("D06-NF07-2026-0006").hash()).isNotEqualTo(snapshot("D06-NF07-2026-0007").hash());
    }

    @Test
    void 開示JSONの栏位と順序は変わらずidentityRuleRefはcaseの値のまま出す() {
        ThirdPartyRedactor noRules = redactor(null, "本人確認手順書 第3版");
        PrivacyExportPackageContent.Built built = PrivacyExportPackageContent.build(
                new PrivacyExportPackageContent.Header("DSAR-20261116-AAAAAAAA", "ACCESS", "ENGINEER:101",
                        "本人確認手順書 第3版", AS_OF, LocalDateTime.of(2026, 11, 17, 9, 30)),
                new PrivacySearchService.SearchResult("default", "ENGINEER:101", List.of(), List.of()), noRules,
                new ProductionPrivacyProviderRegistry(List.of()));

        assertThat(new String(built.bytes(), StandardCharsets.UTF_8)).isEqualTo(
                "{\"format\":\"nf07-dsar-export-package-v1\",\"requestNo\":\"DSAR-20261116-AAAAAAAA\","
                        + "\"requestType\":\"ACCESS\",\"subject\":\"ENGINEER:101\","
                        + "\"identityRuleRef\":\"本人確認手順書 第3版\",\"scopeAsOf\":\"2026-11-16T10:00:00\","
                        + "\"generatedAt\":\"2026-11-17T09:30:00\",\"redaction\":\"REDACTION_RULES_UNSET\","
                        + "\"providers\":[],\"autoReleased\":[],\"manualReview\":[],\"withheldThirdParty\":[]}");
    }

    @Test
    void 本人確認で適用した基準が今の値と違えば409のまま() {
        PrivacyRequest request = new PrivacyRequest();
        request.setIdentityRuleRef("D06-NF07-2026-0006");
        assertThatThrownBy(() -> PrivacyRequestService.requireSameIdentityRule(request, null))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.privacy.dsarDecisionChanged");
                });
        // 今の設定が別の値・未設定なら 409、同じ値なら通る（値の比較そのもの）
        PrivacyDsarDecisions.Readiness same = readiness("D06-NF07-2026-0006");
        assertThatCode(() -> PrivacyRequestService.requireSameIdentityRule(request, same)).doesNotThrowAnyException();
        for (String changed : new String[]{"D06-NF07-2026-0007", "d06-nf07-2026-0006", null}) {
            assertThatThrownBy(() -> PrivacyRequestService.requireSameIdentityRule(request, readiness(changed))).as("%s", changed)
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getCode()).isEqualTo(409);
                        assertThat(e.getMessageKey()).isEqualTo("error.privacy.dsarDecisionChanged");
                    });
        }
        request.setIdentityRuleRef(null);
        assertThatThrownBy(() -> PrivacyRequestService.requireSameIdentityRule(request, null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PrivacyRequestService.requireSameIdentityRule(request, same))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 第三者の規則は基準の名称が一致する時だけ適用し一致しなければ1件も自動で出さない() {
        ThirdPartyRedactor.Rules rules = new ThirdPartyRedactor.Rules("本人確認手順書 第3版", Set.of("t_engineer.phone"));
        ThirdPartyRedactor.Field phone = new ThirdPartyRedactor.Field("t_engineer.phone", "03-0000-0000",
                ThirdPartyRedactor.Ownership.SUBJECT);
        assertThat(redactor(rules, "本人確認手順書 第3版").redact(DsarDeliveryClass.SELF, List.of(phone)).autoReleased())
                .hasSize(1);
        for (String bound : new String[]{"本人確認手順書 第4版", "", " ", null}) {
            ThirdPartyRedactor.Outcome outcome = redactor(rules, bound).redact(DsarDeliveryClass.SELF, List.of(phone));
            assertThat(outcome.autoReleased()).as("束縛: %s", bound).isEmpty();
            assertThat(outcome.manualReview()).hasSize(1);
            assertThat(outcome.reason()).isEqualTo(ThirdPartyRedactor.RULES_UNSET);
        }
        // 規則の Bean が無い今の本番は、基準の名称に関係なく全て要手動確認
        assertThat(redactor(null, "本人確認手順書 第3版").redact(DsarDeliveryClass.SELF, List.of(phone)).autoReleased())
                .isEmpty();
    }

    private static PrivacyDsarDecisions.Readiness readiness(String identityRule) {
        return new PrivacyDsarDecisions.Readiness(identityRule != null, List.of(), identityRule, 30);
    }

    private static PrivacyDsarScopeSnapshot.Snapshot snapshot(String identityRule) {
        return PrivacyDsarScopeSnapshot.of("default", 4711L, "ENGINEER:101", identityRule, AS_OF,
                List.of(new FixedProvider("ENGINEER_PROFILE",
                                new ProviderDataElement("ENGINEER_PROFILE", false, Set.of(),
                                        SubjectAttribution.NOT_ATTRIBUTABLE, DsarDeliveryClass.SELF, List.of())),
                        new FixedProvider("DOCUMENT_FILE",
                                new ProviderDataElement("DOCUMENT:", true, Set.of("DOCUMENT:B", "DOCUMENT:A"),
                                        SubjectAttribution.NOT_ATTRIBUTABLE, DsarDeliveryClass.MIXED_THIRD_PARTY,
                                        List.of()))));
    }

    private static ThirdPartyRedactor redactor(ThirdPartyRedactor.Rules rules, String bound) {
        try {
            Constructor<ThirdPartyRedactor> constructor =
                    ThirdPartyRedactor.class.getDeclaredConstructor(Supplier.class, Supplier.class);
            constructor.setAccessible(true);
            return constructor.newInstance((Supplier<ThirdPartyRedactor.Rules>) () -> rules, (Supplier<String>) () -> bound);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private record FixedProvider(String providerId, ProviderDataElement element) implements ProductionPrivacyProvider {

        @Override
        public List<ProviderDataElement> dataElements() {
            return List.of(element);
        }

        @Override
        public List<ProviderTable> tables() {
            return List.of();
        }

        @Override
        public List<PrivacyRecord> findBySubject(String tenantId, PrivacySubjectRef subject) {
            return List.of();
        }
    }
}
