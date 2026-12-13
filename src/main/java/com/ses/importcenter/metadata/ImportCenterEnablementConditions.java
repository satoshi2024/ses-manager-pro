package com.ses.importcenter.metadata;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.config.feature.Feature;
import com.ses.entity.PermissionGroup;
import com.ses.entity.PermissionGroupAction;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.mapper.PermissionGroupActionMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.security.impl.AuthorizationServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * NF-06（{@link Feature#NF06}）の開放の条件（feature-enablement-console design §8.3、requirements §6.10。FE-B02）。profile に依らない
 * 評価器で、起動を止めていた2つの起動時検査の判定（{@link ImportAdmissionPolicy#evaluate}・{@link ImportSourceRowReference#state()}）を
 * そのまま使う（条件の写しを持たない。design §4.4）。
 *
 * <ul>
 *   <li>(a) {@value #CODE_ADMISSION}: 評価に使う snapshot の設定「取り込みを許す元のシステム」（property の源は
 *       {@code app.import-center.admission.source-codes}）が有効（1〜50件・形式が正しい。ENT-FE-C2）。</li>
 *   <li>(b) {@value #CODE_ROW_REFERENCE_KEY}: 行参照の HMAC 鍵が使える（{@code state=AVAILABLE}）。</li>
 *   <li>(b2) {@value #CODE_IDENTITY_KEY}: 取込の識別用の鍵（{@code import-center.identity-crypto.*}。照合用・暗号用の
 *       現在の版と鍵）が使える（#381。無いと取込元の登録ができないため、開く前に止める）。</li>
 *   <li>(c) {@value #CODE_PERMISSION}: {@code import.metadata.manage} を管理者専用の group（{@code role-admin}・{@code privacy-admin}）
 *       が明示の許可行で許可し、それ以外の有効な group には group の許可・拒否を評価した結果として実効の許可が無い
 *       （{@link AuthorizationServiceImpl#groupAllows}。拒否行の有無で判定しないため、今後の migration で拒否行の無い group が増えても、
 *       許可が無ければ NF06 を閉じない。review P3-19）。{@code role-admin} は必須、{@code privacy-admin} は有効な group があれば許可を要する。</li>
 *   <li>(d) {@value #CODE_LEGAL_ENTITY}: 単一法人（{@link LegalEntityContextService#administratorLegalEntityCount()} がちょうど1）。</li>
 * </ul>
 * 照会の失敗は評価できない類の code（{@code *.unverifiable}。一度の失敗で閉じない。review P2-1）。code は固定の文字列と件数だけで、
 * source code を含めない。
 */
@Slf4j
@Component
public class ImportCenterEnablementConditions implements FeatureConditionEvaluator {

    public static final String CODE_ADMISSION = "importCenter.admission";
    public static final String CODE_ROW_REFERENCE_KEY = "importCenter.rowReferenceKey";
    public static final String CODE_IDENTITY_KEY = "importCenter.identityKey";
    public static final String CODE_PERMISSION = "importCenter.permission";
    public static final String CODE_LEGAL_ENTITY = "importCenter.legalEntity";
    /** 管理者専用の group（V193 で明示の許可行を持つ）。 */
    static final String ADMIN_GROUP = "role-admin";
    static final String PRIVACY_ADMIN_GROUP = "privacy-admin";

    private final ImportAdmissionSettingSource settingSource;
    private final ImportSourceRowReference rowReference;
    private final ImportIdentityKeyProvider identityKeys;
    private final PermissionGroupMapper groupMapper;
    private final PermissionGroupActionMapper actionMapper;
    private final LegalEntityContextService legalEntityContextService;

    public ImportCenterEnablementConditions(ImportAdmissionSettingSource settingSource,
                                            ImportSourceRowReference rowReference, PermissionGroupMapper groupMapper,
                                            PermissionGroupActionMapper actionMapper,
                                            LegalEntityContextService legalEntityContextService,
                                            ImportIdentityKeyProvider identityKeys) {
        this.settingSource = Objects.requireNonNull(settingSource, "settingSource");
        this.rowReference = Objects.requireNonNull(rowReference, "rowReference");
        this.identityKeys = Objects.requireNonNull(identityKeys, "identityKeys");
        this.groupMapper = Objects.requireNonNull(groupMapper, "groupMapper");
        this.actionMapper = Objects.requireNonNull(actionMapper, "actionMapper");
        this.legalEntityContextService = Objects.requireNonNull(legalEntityContextService, "legalEntityContextService");
    }

    @Override
    public Set<Feature> features() {
        return Set.of(Feature.NF06);
    }

    @Override
    public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
        List<FeatureConditionCheck> checks = new ArrayList<>(each(admission(context), CODE_ADMISSION + "."));
        checks.add(rowReferenceKey());
        checks.add(identityKey());
        checks.addAll(each(permission(context.tenantId()), ""));
        checks.add(legalEntity());
        return List.copyOf(checks);
    }

    /** 違反が2つ以上ある条件は、1つずつの条件にする（1つを直した後に次が出るのでは、何が足りないか分からない。ENT-FE-C3）。 */
    private static List<FeatureConditionCheck> each(FeatureConditionCheck check, String prefix) {
        if (check.status() != FeatureConditionCheck.Status.UNSATISFIED || check.detailCodes().size() < 2) {
            return List.of(check);
        }
        return check.detailCodes().stream().map(violation -> new FeatureConditionCheck(prefix + violation, check.category(),
                check.scope(), check.status(), check.validUntil(), List.of(violation))).toList();
    }

    /** (a) 取り込みを許す元のシステムの名単。 */
    FeatureConditionCheck admission(FeatureEvaluationContext context) {
        ImportAdmissionPolicy.Evaluation evaluation = settingSource.fromSnapshot(context.snapshot());
        if (!evaluation.complete()) {
            List<String> violations = evaluation.violations();
            return new FeatureConditionCheck(CODE_ADMISSION + "." + violations.get(0), FeatureConditionCheck.Category.SETTING,
                    FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, null, violations);
        }
        return FeatureConditionCheck.satisfied(CODE_ADMISSION + ".complete", FeatureConditionCheck.Category.SETTING, null);
    }

    /** (b) 行参照の鍵。 */
    FeatureConditionCheck rowReferenceKey() {
        ImportSourceRowReference.KeyState state = rowReference.state();
        if (state == ImportSourceRowReference.KeyState.AVAILABLE) {
            return FeatureConditionCheck.satisfied(CODE_ROW_REFERENCE_KEY + ".available",
                    FeatureConditionCheck.Category.AUTO, null);
        }
        return new FeatureConditionCheck(CODE_ROW_REFERENCE_KEY + ".notUsable", FeatureConditionCheck.Category.AUTO,
                FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, null,
                List.of("state=" + state));
    }

    /** (b2) 取込の識別用の鍵（#381）。不足コードは固定値だけで、鍵・版の値は出さない。 */
    FeatureConditionCheck identityKey() {
        List<String> problems;
        try {
            problems = identityKeys.configurationProblems();
        } catch (RuntimeException e) {
            log.warn("[機能の開放] NF06 の識別用の鍵の条件を照会できません（評価できない状態として扱います）: exceptionClass={}",
                    e.getClass().getSimpleName());
            return FeatureConditionCheck.unverifiable(CODE_IDENTITY_KEY + ".unverifiable",
                    FeatureConditionCheck.Category.AUTO);
        }
        if (problems == null || problems.isEmpty()) {
            return FeatureConditionCheck.satisfied(CODE_IDENTITY_KEY + ".available",
                    FeatureConditionCheck.Category.AUTO, null);
        }
        return new FeatureConditionCheck(CODE_IDENTITY_KEY + ".notUsable", FeatureConditionCheck.Category.AUTO,
                FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, null,
                List.copyOf(problems));
    }

    /** (c) {@code import.metadata.manage} の実効の許可。 */
    FeatureConditionCheck permission(String tenantId) {
        List<PermissionGroup> groups;
        Map<Long, List<PermissionGroupAction>> rowsByGroup;
        try {
            groups = groupMapper.selectList(new LambdaQueryWrapper<PermissionGroup>()
                    .eq(PermissionGroup::getTenantId, tenantId)
                    .eq(PermissionGroup::getEnabled, 1));
            rowsByGroup = actionMapper.selectList(new LambdaQueryWrapper<PermissionGroupAction>()
                            .eq(PermissionGroupAction::getTenantId, tenantId)
                            .in(PermissionGroupAction::getActionKey,
                                    AuthorizationServiceImpl.candidateKeys(ImportMetadataAuthorizationService.ACTION)))
                    .stream().filter(row -> row.getGroupId() != null)
                    .collect(Collectors.groupingBy(PermissionGroupAction::getGroupId));
        } catch (RuntimeException e) {
            log.warn("[機能の開放] NF06 の権限の条件を照会できません（評価できない状態として扱います）: exceptionClass={}",
                    e.getClass().getSimpleName());
            return FeatureConditionCheck.unverifiable(CODE_PERMISSION + ".unverifiable", FeatureConditionCheck.Category.AUTO);
        }
        List<String> violations = new ArrayList<>();
        boolean adminGroupFound = false;
        int otherAllowed = 0;
        for (PermissionGroup group : groups == null ? List.<PermissionGroup>of() : groups) {
            List<PermissionGroupAction> rows = rowsByGroup.getOrDefault(group.getId(), List.of());
            boolean effective = AuthorizationServiceImpl.groupAllows(rows, ImportMetadataAuthorizationService.ACTION);
            if (ADMIN_GROUP.equals(group.getGroupKey()) || PRIVACY_ADMIN_GROUP.equals(group.getGroupKey())) {
                adminGroupFound |= ADMIN_GROUP.equals(group.getGroupKey());
                // service 層（ImportMetadataAuthorizationService）は全体baseline '*' を許可根拠に数えないため、明示の許可行も要る
                boolean explicit = rows.stream().anyMatch(row -> Integer.valueOf(0).equals(row.getDenyFlag())
                        && ImportMetadataAuthorizationService.ACTION.equals(row.getActionKey()));
                if (!effective || !explicit) {
                    violations.add(CODE_PERMISSION + ".adminGroup.notAllowed[group=" + group.getGroupKey() + "]");
                }
            } else if (effective) {
                otherAllowed++;
            }
        }
        if (!adminGroupFound) {
            violations.add(0, CODE_PERMISSION + ".adminGroup.missing[group=" + ADMIN_GROUP + "]");
        }
        if (otherAllowed > 0) {
            violations.add(CODE_PERMISSION + ".otherGroupAllowed[count=" + otherAllowed + "]");
        }
        if (violations.isEmpty()) {
            return FeatureConditionCheck.satisfied(CODE_PERMISSION + ".adminOnly", FeatureConditionCheck.Category.AUTO,
                    null);
        }
        return new FeatureConditionCheck(violations.get(0), FeatureConditionCheck.Category.AUTO,
                FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, null, violations);
    }

    /** (d) 単一法人。 */
    FeatureConditionCheck legalEntity() {
        int count;
        try {
            count = legalEntityContextService.administratorLegalEntityCount();
        } catch (RuntimeException e) {
            log.warn("[機能の開放] NF06 の単一法人の条件を照会できません（評価できない状態として扱います）: exceptionClass={}",
                    e.getClass().getSimpleName());
            return FeatureConditionCheck.unverifiable(CODE_LEGAL_ENTITY + ".unverifiable",
                    FeatureConditionCheck.Category.AUTO);
        }
        if (count == 1) {
            return FeatureConditionCheck.satisfied(CODE_LEGAL_ENTITY + ".single", FeatureConditionCheck.Category.AUTO, null);
        }
        return new FeatureConditionCheck(CODE_LEGAL_ENTITY + ".notSingle", FeatureConditionCheck.Category.AUTO,
                FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.UNSATISFIED, null,
                List.of("count=" + count));
    }
}
