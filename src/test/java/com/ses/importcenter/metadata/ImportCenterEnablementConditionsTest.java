package com.ses.importcenter.metadata;

import com.ses.config.feature.Feature;
import com.ses.entity.PermissionGroup;
import com.ses.entity.PermissionGroupAction;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.PermissionGroupActionMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FE-B02（feature-enablement-console design §8.3、requirements §6.10）: NF06 の開放の条件。
 *
 * <ul>
 *   <li>(a) 設定「取り込みを許す元のシステム」の名単が有効（1〜50件・形式が正しい）な時だけ成立する（ENT-FE-C2）。</li>
 *   <li>(b) 行参照の鍵の状態が {@code AVAILABLE} の時だけ成立。</li>
 *   <li>(c) {@code import.metadata.manage} を管理者専用の group だけが明示に許可する時に成立し、{@code import.*}・{@code '*'} の許可を
 *       持つ別の group（拒否行なし）で不成立。拒否行の無い新しい group でも許可が無ければ成立する（review P3-19）。</li>
 *   <li>(d) 法人がちょうど1つの時だけ成立（0件と2件で不成立）。照会の失敗は評価できない類。</li>
 *   <li>DB の源は設定の変更が次の読取りから効く。</li>
 * </ul>
 */
class ImportCenterEnablementConditionsTest {

    private static final Instant NOW = Instant.parse("2026-12-10T01:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final String CODES = "crm,crm-2,crm2,crm_2";
    /** prod で使える（公開済みでない）鍵の代わり。 */
    private static final String PRODUCTION_LIKE_KEY = java.util.Base64.getEncoder().encodeToString(
            "prod-like-nf06-row-reference-key-for-unit-test".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    private static final AtomicLong IDS = new AtomicLong(100);

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();
    private PermissionGroupMapper groupMapper;
    private PermissionGroupActionMapper actionMapper;
    private LegalEntityContextService legalEntities;
    private final List<PermissionGroup> groups = new ArrayList<>();
    private final List<PermissionGroupAction> actions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        groupMapper = mock(PermissionGroupMapper.class);
        actionMapper = mock(PermissionGroupActionMapper.class);
        legalEntities = mock(LegalEntityContextService.class);
        when(groupMapper.selectList(any())).thenAnswer(invocation -> List.copyOf(groups));
        when(actionMapper.selectList(any())).thenAnswer(invocation -> List.copyOf(actions));
        when(legalEntities.administratorLegalEntityCount()).thenReturn(1);
        long admin = group("role-admin");
        allow(admin, "*");
        allow(admin, ImportMetadataAuthorizationService.ACTION);
        allow(group("privacy-admin"), ImportMetadataAuthorizationService.ACTION);
        deny(group("role-sales"), ImportMetadataAuthorizationService.ACTION);
    }

    @Test
    void 有効な名単と使える鍵と管理者だけの許可と単一法人で全て成立する() {
        FeatureEvaluation evaluation = registry(PRODUCTION_LIKE_KEY).evaluate(Feature.NF06, context(snapshot(CODES)));
        List<FeatureConditionCheck> specific = evaluation.checks().stream()
                .filter(check -> check.code().startsWith("importCenter.")).toList();
        assertThat(specific).extracting(FeatureConditionCheck::code).containsExactly("importCenter.admission.complete",
                "importCenter.rowReferenceKey.available", "importCenter.identityKey.available",
                "importCenter.permission.adminOnly", "importCenter.legalEntity.single");
        assertThat(specific).allMatch(FeatureConditionCheck::passing);
        assertThat(specific.get(0).validUntil()).as("名単に期限は無い").isNull();
        assertThat(evaluation.summary()).doesNotContain("crm-2");
        assertThat(evaluation.checks()).as("署名を要しない").noneMatch(check -> check.code().startsWith("signoff."));
    }

    @Test
    void 名単が無いか形式外か多すぎれば不成立() {
        ImportCenterEnablementConditions conditions = conditions(PRODUCTION_LIKE_KEY);
        String tooMany = String.join(",", java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(i -> "src" + i).toList());
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        expected.put(null, "importCenter.admission.sourceCodes.missing");
        expected.put("9broken", "importCenter.admission.sourceCodes.format");
        expected.put(tooMany, "importCenter.admission.sourceCodes.tooMany");
        expected.forEach((value, code) -> {
            FeatureConditionCheck check = conditions.admission(context(snapshot(value)));
            assertThat(check.code()).isEqualTo(code);
            assertThat(check.passing()).isFalse();
            assertThat(FeatureEnablementCatalog.isUnverifiableCode(check.code())).isFalse();
        });
    }

    /** 違反が2つ以上ある時は、1つを直した後に次が出るのではなく、全て別の条件として出す（ENT-FE-C2b の micro review P3-2）。 */
    @Test
    void 同時に起きた違反は1つずつの条件として全て出る() {
        groups.removeIf(group -> "role-admin".equals(group.getGroupKey()));
        allow(group("custom-importer"), "import.*");
        ImportCenterEnablementConditions conditions = new ImportCenterEnablementConditions(
                new ImportAdmissionSettingSource.Database(holder(snapshot(CODES)), FeatureEnablementTenant.fixed("bad tenant")),
                new ImportSourceRowReference(PRODUCTION_LIKE_KEY, true), groupMapper, actionMapper, legalEntities,
                usableIdentityKeys());
        List<FeatureConditionCheck> checks = conditions.evaluate(Feature.NF06, context(snapshot("9broken")));
        assertThat(checks).extracting(FeatureConditionCheck::code).containsExactlyInAnyOrder(
                "importCenter.admission.tenantId.format", "importCenter.admission.sourceCodes.format",
                "importCenter.rowReferenceKey.available", "importCenter.identityKey.available",
                "importCenter.permission.adminGroup.missing[group=role-admin]",
                "importCenter.permission.otherGroupAllowed[count=1]", "importCenter.legalEntity.single");
        assertThat(checks).filteredOn(check -> !check.passing()).hasSize(4)
                .allSatisfy(check -> assertThat(check.detailCodes()).hasSize(1));
        assertThat(checks.stream().map(check -> com.ses.featureenablement.condition.FeatureConditionGuide.of(check.code()))
                .distinct()).as("画面の区分も別になる").hasSize(7);
    }

    @Test
    void 行参照の鍵はAVAILABLEの時だけ成立する() {
        assertThat(conditions(PRODUCTION_LIKE_KEY).rowReferenceKey().passing()).isTrue();
        for (String key : new String[]{null, "broken-key", ImportSourceRowReference.DEVELOPMENT_ONLY_KEY}) {
            FeatureConditionCheck check = conditions(key).rowReferenceKey();
            assertThat(check.passing()).as(String.valueOf(key)).isFalse();
            assertThat(check.code()).isEqualTo("importCenter.rowReferenceKey.notUsable");
            assertThat(check.detailCodes().get(0)).startsWith("state=");
        }
    }

    @Test
    void 権限は管理者専用のgroupだけが許可し別のgroupに実効の許可があれば不成立() {
        ImportCenterEnablementConditions conditions = conditions(PRODUCTION_LIKE_KEY);
        // 拒否行の無い新しい group でも、許可が無ければ成立する（拒否行の有無で判定しない。review P3-19）
        group("role-new-without-deny-row");
        assertThat(conditions.permission("default").code()).isEqualTo("importCenter.permission.adminOnly");

        // import.* を許可する別の group と、管理者の '*' を複製した group（拒否行なし）は実効の許可を持つ
        allow(group("custom-importer"), "import.*");
        allow(group("copied-admin"), "*");
        long denied = group("copied-admin-with-deny");
        allow(denied, "*");
        deny(denied, "import.*");
        FeatureConditionCheck others = conditions.permission("default");
        assertThat(others.passing()).isFalse();
        assertThat(others.code()).isEqualTo("importCenter.permission.otherGroupAllowed[count=2]");
    }

    @Test
    void 管理者専用のgroupが無いか明示の許可が無ければ不成立で照会の失敗は評価できない類() {
        groups.removeIf(group -> "role-admin".equals(group.getGroupKey()));
        assertThat(conditions(PRODUCTION_LIKE_KEY).permission("default").code())
                .isEqualTo("importCenter.permission.adminGroup.missing[group=role-admin]");

        groups.clear();
        actions.clear();
        allow(group("role-admin"), "*");
        assertThat(conditions(PRODUCTION_LIKE_KEY).permission("default").code())
                .as("service 層は '*' を許可根拠に数えないため明示の許可行が要る")
                .isEqualTo("importCenter.permission.adminGroup.notAllowed[group=role-admin]");

        when(groupMapper.selectList(any())).thenThrow(new IllegalStateException("db"));
        FeatureConditionCheck failed = conditions(PRODUCTION_LIKE_KEY).permission("default");
        assertThat(failed.status()).isEqualTo(FeatureConditionCheck.Status.UNVERIFIABLE);
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(failed.code())).isTrue();
    }

    @Test
    void 法人はちょうど1つの時だけ成立し照会の失敗は評価できない類() {
        ImportCenterEnablementConditions conditions = conditions(PRODUCTION_LIKE_KEY);
        when(legalEntities.administratorLegalEntityCount()).thenReturn(0, 2, 1);
        assertThat(conditions.legalEntity().detailCodes()).containsExactly("count=0");
        assertThat(conditions.legalEntity().code()).isEqualTo("importCenter.legalEntity.notSingle");
        assertThat(conditions.legalEntity().passing()).isTrue();
        when(legalEntities.administratorLegalEntityCount()).thenThrow(new IllegalStateException("db"));
        FeatureConditionCheck failed = conditions.legalEntity();
        assertThat(failed.status()).isEqualTo(FeatureConditionCheck.Status.UNVERIFIABLE);
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(failed.code())).isTrue();
    }

    @Test
    void DBの源は設定の変更が次の読取りから効きpropertyの源は配備の設定をそのまま返す() {
        ImportAdmissionProperties configured = new ImportAdmissionProperties();
        configured.setSourceCodes(List.of("from-property"));
        ImportAdmissionSettingSource.Property property = new ImportAdmissionSettingSource.Property(configured,
                FeatureEnablementTenant.fixed("default"));
        FeatureEnablementSnapshotHolder holder = holder(snapshot(CODES));
        ImportAdmissionSettingSource database = new ImportAdmissionSettingSource.Database(holder,
                FeatureEnablementTenant.fixed("default"));

        assertThat(database.current().snapshot().sourceCodes()).containsExactlyInAnyOrder("crm", "crm-2", "crm2", "crm_2");
        assertThat(database.current().snapshot().tenantId()).isEqualTo("default");
        holder.replace(snapshot("crm"));
        assertThat(database.current().snapshot().sourceCodes()).as("再起動なしに次の読取りから効く").containsExactly("crm");
        assertThat(database.fromSnapshot(null).complete()).as("読めなければ fail-closed").isFalse();

        assertThat(property.current().snapshot().sourceCodes()).containsExactly("from-property");
        assertThat(property.fromSnapshot(snapshot(CODES)).snapshot().sourceCodes()).containsExactly("from-property");
    }

    /** #381: 識別用の鍵が使えなければ NF06 を開けない（不足コードだけを出し、鍵・版の値は出さない）。 */
    @Test
    void 識別用の鍵が使えなければ不成立で使えれば成立する() {
        ImportIdentityKeyProvider missing = new ImportIdentityKeyProvider() {
            @Override public String currentLookupKeyVersion() { throw new IllegalStateException(); }
            @Override public byte[] lookupKey(String v) { throw new IllegalStateException(); }
            @Override public String currentEncryptionKeyVersion() { throw new IllegalStateException(); }
            @Override public byte[] encryptionKey(String v) { throw new IllegalStateException(); }
            @Override public java.util.List<String> configurationProblems() {
                return java.util.List.of("lookupVersion.missing", "encryptionKey.missing");
            }
        };
        ImportCenterEnablementConditions conditions = new ImportCenterEnablementConditions(
                new ImportAdmissionSettingSource.Database(holder(snapshot(CODES)),
                        FeatureEnablementTenant.fixed("default")),
                new ImportSourceRowReference(PRODUCTION_LIKE_KEY, true), groupMapper, actionMapper, legalEntities,
                missing);
        FeatureConditionCheck check = conditions.identityKey();
        assertThat(check.passing()).isFalse();
        assertThat(check.code()).isEqualTo("importCenter.identityKey.notUsable");
        assertThat(check.detailCodes()).containsExactly("lookupVersion.missing", "encryptionKey.missing");
        assertThat(com.ses.featureenablement.condition.FeatureConditionGuide.of(check.code()))
                .isEqualTo(com.ses.featureenablement.condition.FeatureConditionGuide.IMPORT_IDENTITY_KEY);
        assertThat(conditions(PRODUCTION_LIKE_KEY).identityKey().code())
                .isEqualTo("importCenter.identityKey.available");
    }

    private static ImportIdentityKeyProvider usableIdentityKeys() {
        return new ImportIdentityKeyProvider() {
            @Override public String currentLookupKeyVersion() { return "v1"; }
            @Override public byte[] lookupKey(String v) { return new byte[32]; }
            @Override public String currentEncryptionKeyVersion() { return "v1"; }
            @Override public byte[] encryptionKey(String v) { return new byte[32]; }
        };
    }

    // ---------------------------------------------------------------- helper

    private ImportCenterEnablementConditions conditions(String key) {
        return new ImportCenterEnablementConditions(new ImportAdmissionSettingSource.Database(
                holder(snapshot(CODES)), FeatureEnablementTenant.fixed("default")),
                new ImportSourceRowReference(key, true), groupMapper, actionMapper, legalEntities,
                usableIdentityKeys());
    }

    private FeatureConditionRegistry registry(String key) {
        return new FeatureConditionRegistry(catalog, List.of(conditions(key)));
    }

    private static FeatureEvaluationContext context(FeatureEnablementSnapshot snapshot) {
        return new FeatureEvaluationContext("default", TODAY, Clock.fixed(NOW, ZoneOffset.UTC), snapshot,
                FeatureEvaluationContext.Purpose.OPEN, Set.of(Feature.NF06), true);
    }

    private static FeatureEnablementSnapshot snapshot(String codes) {
        return new FeatureEnablementSnapshot(1L, NOW, NOW, true, Map.of(), codes == null ? Map.of()
                : Map.of(FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES, codes));
    }

    private static FeatureEnablementSnapshotHolder holder(FeatureEnablementSnapshot snapshot) {
        FeatureEnablementProperties properties = new FeatureEnablementProperties();
        properties.setSource(FeatureEnablementProperties.Source.DATABASE);
        FeatureEnablementSnapshotHolder holder = new FeatureEnablementSnapshotHolder(null,
                FeatureEnablementTenant.fixed("default"), properties, new FeatureEnablementOverlay(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        holder.replace(snapshot);
        return holder;
    }

    private long group(String key) {
        PermissionGroup group = new PermissionGroup();
        group.setId(IDS.incrementAndGet());
        group.setTenantId("default");
        group.setGroupKey(key);
        group.setEnabled(1);
        groups.add(group);
        return group.getId();
    }

    private void allow(long groupId, String actionKey) {
        actions.add(row(groupId, actionKey, 0));
    }

    private void deny(long groupId, String actionKey) {
        actions.add(row(groupId, actionKey, 1));
    }

    private static PermissionGroupAction row(long groupId, String actionKey, int denyFlag) {
        PermissionGroupAction action = new PermissionGroupAction();
        action.setTenantId("default");
        action.setGroupId(groupId);
        action.setActionKey(actionKey);
        action.setDenyFlag(denyFlag);
        return action;
    }
}
