package com.ses.service.security.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.util.SecurityUtils;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.PermissionGroup;
import com.ses.entity.PermissionGroupAction;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.PermissionGroupActionMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.security.AuthorizationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Set;

/** permission groupを優先し、未割当ユーザーだけlegacy role fallbackを使う。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuthorizationServiceImpl implements AuthorizationService {

    private static final String ROLE_ADMIN = "管理者";
    private static final String ROLE_HR = "HR";
    private static final String ROLE_SALES = "営業";

    /** group未割当の営業が使えない操作（#1770。V317の営業（標準）の拒否指定と同じ）。 */
    static final Set<String> SALES_DENIED_ACTIONS =
            Set.of("engineer.delete", "email.create", "email.update", "email.delete");

    /** group未割当のHRが使えない操作（#1776。V317のHR（標準）の拒否指定と同じ）。 */
    static final Set<String> HR_DENIED_ACTIONS = Set.of(
            "customer.create", "customer.update", "customer.delete",
            "project.create", "project.update", "project.delete",
            "proposal.create", "proposal.update", "proposal.delete",
            "contract.create", "contract.update", "contract.delete");
    private static final String ROLE_MANAGER = "マネージャー";
    private static final String ROLE_MEMBER = "要員";
    /** 既知inventoryのactionを旧menuとの積集合で維持するrole。 */
    private static final Set<String> INTERNAL_ROLES = Set.of("営業", ROLE_HR, "マネージャー");
    /** roleに関係なく管理者だけが実行できるaction。SecurityConfigでも重ねて制限している。 */
    private static final Set<String> ADMIN_ONLY_ACTIONS =
            Set.of("permission.manage", "audit.security.view", "file.scan.retry", "mfa.reset",
                    "user.*", "identity-provider.*", "system-config.*");
    /**
     * group の許可の行として、管理者専用の権限を与えるもの（{@link #isAdminOnlyAction} の action のほか）。全体の baseline と、
     * 管理者専用の action を含む resource wildcard、管理者の role を action と併せて要する取込センター。
     */
    private static final Set<String> ADMINISTRATOR_GRANTS =
            Set.of("*", "permission.*", "mfa.*", "import.*", "import.metadata.*", "import.metadata.manage");
    /** NF07 privacy action の接頭辞と resource wildcard（V191 の privacy-admin と、V241 の role-admin だけが許可で持つ）。 */
    private static final String PRIVACY_PREFIX = "privacy.";
    private static final String PRIVACY_WILDCARD = "privacy.*";
    /**
     * 健康情報の resource（#1260）。管理者も HR も役割だけでは見られず、全体 baseline '*' も
     * 許可根拠に数えない。指名 group（health-officer / stress-check-operator）の明示割当だけが開く。
     */
    private static final java.util.List<String> HEALTH_PREFIXES =
            java.util.List.of("health-worker.", "health-check.", "doctor-interview.", "stress-check.");

    /** 健康情報の action か。 */
    public static boolean isHealthAction(String actionKey) {
        return actionKey != null && HEALTH_PREFIXES.stream().anyMatch(actionKey::startsWith);
    }

    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final PermissionGroupActionMapper permissionGroupActionMapper;
    private final com.ses.mapper.PermissionGroupMapper permissionGroupMapper;
    private final OidcSecurityProperties oidcProperties;

    @Override
    public boolean isAllowed(Authentication authentication, String actionKey) {
        if (authentication == null || !authentication.isAuthenticated() || !StringUtils.hasText(actionKey)) {
            return false;
        }
        // 緊急の口座は、どの group でも privacy を使えない（#1017 で role-admin へ開いた後も同じ）。session の判定
        // （PrivacyAccessGuard）は prod だけなので、導線・filter も同じ結果になるようここで先に拒む。
        if ((isPrivacyAction(actionKey) || isHealthAction(actionKey)) && isBreakGlassAccount(authentication)) {
            return false;
        }
        return evaluate(SecurityUtils.currentRole(), SecurityUtils::currentUserId, actionKey);
    }

    /** 緊急の口座か。OIDC の認証の名前は IdP の subject のことがあるため、主体の username で比べる。 */
    private boolean isBreakGlassAccount(Authentication authentication) {
        String username = authentication.getPrincipal() instanceof com.ses.config.LoginUser principal
                ? principal.getUsername() : authentication.getName();
        return oidcProperties.isBreakGlassUsername(username);
    }

    /**
     * NF01（細粒度epoch計画 §4.1）: DBから読んだ明示actorで {@link #isAllowed} と同じ判定を行う。SecurityContextは読まない。
     *
     * <p>権限group表は設定tenant（{@link #tenantId()}）で引くため、actorのDB上のtenantが設定tenantと一致しない場合は
     * 拒否する（単一tenant配備の前提。計画 §9 RR-14。別tenantの利用者を設定tenantのgroupで評価しない）。</p>
     */
    @Override
    public boolean isAllowedForActor(String actorTenantId, Long userId, String role, String actionKey) {
        if (userId == null || !StringUtils.hasText(role) || !StringUtils.hasText(actionKey)
                || !StringUtils.hasText(actorTenantId) || !tenantId().equals(actorTenantId.trim())) {
            return false;
        }
        return evaluate(role, () -> userId, actionKey);
    }

    /** {@link #isAllowed} と {@link #isAllowedForActor} の共通判定。利用者IDは従来どおりDB判定の例外処理の内側で解決する。 */
    private boolean evaluate(String role, java.util.function.Supplier<Long> userIdResolver, String actionKey) {
        boolean privacyAction = isPrivacyAction(actionKey);
        boolean healthAction = isHealthAction(actionKey);
        boolean confidentialAction = "one-on-one.confidential".equals(actionKey);
        if (confidentialAction) {
            if (ROLE_HR.equals(role)) {
                return true;
            }
            if (!ROLE_ADMIN.equals(role)) {
                return false;
            }
        } else if (healthAction) {
            // #1260: 管理者・HRも短絡許可しない。group評価（deny優先）へ進み、明示割当だけを許可根拠にする。
        } else if (privacyAction) {
            // NF07 W-5（production-bridge-phased-plan.md §6.2）。管理者role以外は group に関係なく拒否する
            // （privacy-admin の誤割当を data の deny だけに任せない）。管理者でも短絡許可せず、group評価（deny優先）へ進む。
            if (!ROLE_ADMIN.equals(role)) {
                return false;
            }
        } else if (ROLE_ADMIN.equals(role)) {
            return true;
        }
        if (isAdminOnlyAction(actionKey)) {
            return false;
        }
        if (actionKey.startsWith("profile.")) {
            return true;
        }
        try {
            Long userId = userIdResolver.get();
            if (userId != null) {
                Set<Long> assignedGroupIds = userPermissionGroupMapper.selectList(new LambdaQueryWrapper<UserPermissionGroup>()
                                .eq(UserPermissionGroup::getTenantId, tenantId())
                                .eq(UserPermissionGroup::getUserId, userId))
                        .stream().map(UserPermissionGroup::getGroupId).filter(java.util.Objects::nonNull)
                        .collect(java.util.stream.Collectors.toSet());
                if (!assignedGroupIds.isEmpty()) {
                    Set<Long> enabledGroupIds = permissionGroupMapper.selectList(new LambdaQueryWrapper<PermissionGroup>()
                                    .eq(PermissionGroup::getTenantId, tenantId())
                                    .eq(PermissionGroup::getEnabled, 1)
                                    .in(PermissionGroup::getId, assignedGroupIds))
                            .stream().map(PermissionGroup::getId).filter(java.util.Objects::nonNull)
                            .collect(java.util.stream.Collectors.toSet());
                    if (enabledGroupIds.isEmpty()) {
                        return false;
                    }
                    Set<String> candidates = candidateKeys(actionKey);
                    // 明示拒否はbaseline許可（action_key='*'）より優先する。先に評価しないと
                    // baselineを与えたroleから機密actionを外せない。拒否側は privacy でも '*' を含む同じ候補で照合する
                    // （拒否を弱めない）。
                    if (matches(enabledGroupIds, candidates, 1)) {
                        return false;
                    }
                    // privacy と one-on-one.confidential の許可候補からは全体baseline '*' を外す（多重防御）。
                    // '*' を複製した group が deny を欠いても開かない。privacy の許可根拠は privacy-admin・
                    // role-admin の明示 'privacy.*' だけ、confidential の許可根拠は明示割当の 'one-on-one.confidential' だけ
                    // になる（#750。role-admin の '*' だけの一般管理者は機密メモを読めない）。
                    return matches(enabledGroupIds,
                            privacyAction || confidentialAction || healthAction
                                    ? explicitAllowCandidates(actionKey) : candidates, 0);
                }
            }
            return legacyRoleAllows(role, actionKey);
        } catch (RuntimeException e) {
            if (com.ses.common.util.InfrastructureFailures.isInfrastructureFailure(e)) {
                // #1244: 接続pool枯渇等の基盤障害を「権限なし」に化けさせない。
                // 呼び出し側（MenuPermissionFilter）が503で返し、アクセスは許可しない。
                log.warn("action権限のDB判定が基盤障害で失敗しました: action={}", actionKey, e);
                throw e;
            }
            log.warn("action権限のDB判定に失敗したため拒否します: action={}", actionKey, e);
            return false;
        }
    }

    /**
     * group未割当ユーザーのfallback。inventory登録済みactionだけを旧menu層へ渡す。
     * 未知actionを追加コードなしで許可しないことが境界である。
     */
    private boolean legacyRoleAllows(String role, String actionKey) {
        if (role == null) {
            return false;
        }
        // group未割当のユーザーは privacy 管理者になれない。privacy は RESOURCE_NAMES の既知resourceなので、
        // ここで拒否しないと管理者・既知action扱いで通ってしまう（break-glass も同じ commit で拒否する）。
        if (isPrivacyAction(actionKey)) {
            return false;
        }
        // #1260: groupの無い利用者は健康情報を見られない（管理者・HRも同じ）。
        if (isHealthAction(actionKey)) {
            return false;
        }
        if ("one-on-one.confidential".equals(actionKey)) {
            return ROLE_HR.equals(role);
        }
        if (ROLE_ADMIN.equals(role)) {
            return true;
        }
        // 要員はSecurityConfigのanyRequest().hasAnyRole(...)から除外されており、
        // 到達できる経路自体が本人向けに限定されている。baselineは与えず許可listで表す。
        if (ROLE_MEMBER.equals(role)) {
            // #1173: 自分宛タスクの閲覧・ステータス更新（task.view/task.update）も許可。
            // 作成・削除は与えない（SecurityConfigのmethod制限と二重に閉じる）。
            return actionKey.equals("file.download") || actionKey.startsWith("profile.")
                    || actionKey.startsWith("my.") || actionKey.startsWith("notifications.")
                    || actionKey.equals("task.view") || actionKey.equals("task.update");
        }
        if (!INTERNAL_ROLES.contains(role)
                || !com.ses.service.security.ActionPermissionResolver.isKnownAction(actionKey)) {
            return false;
        }
        if (actionKey.startsWith("user.")
                || actionKey.startsWith("identity-provider.")
                || actionKey.startsWith("system-config.")) {
            return false;
        }
        // payroll menuはV21で管理者とHRにだけ付与されている。
        if (actionKey.equals("payroll.view")) {
            return ROLE_HR.equals(role);
        }
        // 派遣管理（#1020）は賃金・待遇・苦情を扱うため管理者とHRだけ。
        // group割当済みはrole-hrへのdispatch-management.* seed（V242）で決まり、
        // 営業・マネージャーのgroupにはseedしない。groupの無い利用者もここで同じ結論にする
        // （管理者は上の短絡で許可済みのため、ここではHRだけを通す）。
        if (actionKey.startsWith("dispatch-management.")) {
            return ROLE_HR.equals(role);
        }
        // 労働条件（#1257）は賃金等を扱うため管理者・HR・マネージャーだけ。
        // group割当済みは role-hr / role-manager への labor-condition.* seed（V266）で決まり、
        // 営業のgroupにはseedしない。groupの無い利用者もここで営業を拒む。
        if (actionKey.startsWith("labor-condition.")) {
            return ROLE_HR.equals(role) || ROLE_MANAGER.equals(role);
        }
        // #1770・#1776: 標準group（V317の拒否指定）と同じ結論にする。
        if (ROLE_SALES.equals(role) && SALES_DENIED_ACTIONS.contains(actionKey)
                || ROLE_HR.equals(role) && HR_DENIED_ACTIONS.contains(actionKey)) {
            return false;
        }
        // R3.3の原価マスキング。HRは原価を参照しない。
        if (actionKey.equals("contract.cost.view")) {
            return !ROLE_HR.equals(role);
        }
        // 会計帳簿（AC-02 #1566）は管理者・マネージャーのみ（営業・HR・要員は403）。
        if (actionKey.startsWith("general-ledger.")) {
            return ROLE_MANAGER.equals(role);
        }
        return true;
    }

    /**
     * actionKey本体・resource wildcard・baselineの3種を1回のSQLで突き合わせる。
     *
     * <p>ドットを含まないkeyではwildcardがactionKey自身と一致するため、
     * {@code Set.of}（重複で例外）ではなく重複を許す集合で組み立てる。
     */
    public static Set<String> candidateKeys(String actionKey) {
        int separator = actionKey.indexOf('.');
        Set<String> candidates = new java.util.LinkedHashSet<>();
        candidates.add(actionKey);
        if (separator > 0) {
            candidates.add(actionKey.substring(0, separator + 1) + "*");
        }
        candidates.add("*");
        return candidates;
    }

    /**
     * 明示割当だけを許可根拠にする action の許可候補（全体baseline '*' は含めない）。
     *
     * <p>privacy は action 本体と resource wildcard（{@code privacy.*}。privacy-admin と role-admin だけが持つ）。
     * {@code one-on-one.confidential} は action 本体だけとし、{@code one-on-one.*} は数えない
     * （営業・HR・マネージャーの既定 group に seed 済みのため、resource wildcard を数えると
     * その group を併せ持つ管理者へ機密メモが開いてしまう。HR は role で許可済み）。</p>
     */
    private static Set<String> explicitAllowCandidates(String actionKey) {
        Set<String> candidates = new java.util.LinkedHashSet<>();
        candidates.add(actionKey);
        if (isPrivacyAction(actionKey)) {
            candidates.add(PRIVACY_WILDCARD);
        }
        if (isHealthAction(actionKey)) {
            int separator = actionKey.indexOf('.');
            candidates.add(actionKey.substring(0, separator + 1) + "*");
        }
        return candidates;
    }

    /** NF07 privacy action（{@code privacy.} 接頭辞。{@code privacy-x} 等の別resourceは含めない）。 */
    private static boolean isPrivacyAction(String actionKey) {
        return actionKey.startsWith(PRIVACY_PREFIX);
    }

    /**
     * group の許可の行（{@code deny_flag = 0}）が、管理者専用の権限を与えるか。割当ての画面が、role が管理者でない利用者へこの行を持つ
     * group を割り当てないために使う（group の key ではなく行で判定する）。正は {@link #isAdminOnlyAction}。
     *
     * <p>{@code work-calendar.*} は HR の参照のための resource の行（V210）なので除く（登録・変更は action の側で管理者以外を拒む）。
     * DB の照合は大文字小文字を区別しないため、同じく区別しない。</p>
     */
    public static boolean isAdministratorGrant(String actionKey) {
        if (!StringUtils.hasText(actionKey)) {
            return false;
        }
        String key = actionKey.trim().toLowerCase(java.util.Locale.ROOT);
        return ADMINISTRATOR_GRANTS.contains(key) || isPrivacyAction(key)
                || (isAdminOnlyAction(key) && !"work-calendar.*".equals(key));
    }

    private static boolean isAdminOnlyAction(String actionKey) {
        return ADMIN_ONLY_ACTIONS.contains(actionKey)
                || actionKey.startsWith("user.")
                || actionKey.startsWith("identity-provider.")
                || actionKey.startsWith("system-config.")
                // 全ての組織への法人の割当て（候補・件数の確認を含む）は管理者だけ
                || actionKey.startsWith("organization.legal-entity.")
                // 隔離中のファイル（V210）は管理者だけ
                || actionKey.startsWith("file-quarantine.")
                // 休日の設定（V210）の登録・変更は管理者だけ。参照（view）だけを HR の group（work-calendar.*）と menu に任せる
                || (actionKey.startsWith("work-calendar.") && !"work-calendar.view".equals(actionKey));
    }

    private boolean matches(Set<Long> enabledGroupIds, Set<String> candidates, int denyFlag) {
        return permissionGroupActionMapper.selectCount(new LambdaQueryWrapper<PermissionGroupAction>()
                .eq(PermissionGroupAction::getTenantId, tenantId())
                .in(PermissionGroupAction::getGroupId, enabledGroupIds)
                .eq(PermissionGroupAction::getDenyFlag, denyFlag)
                .in(PermissionGroupAction::getActionKey, candidates)) > 0;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
