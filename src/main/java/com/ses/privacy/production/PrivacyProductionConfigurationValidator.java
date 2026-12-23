package com.ses.privacy.production;

import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.IdentityProvider;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.PrivacyAccessGuard.Capability;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 本番の NF07（保持・保全）の起動時の条件の検査（W3-14b、production-bridge-phased-plan.md §3.1.1・§5.1）。署名の登録は条件にしない
 * （requirements §2 の D-12）。業務の中の二人の確認は既定では求めず、1名で最後まで行える（2026-12-17 の利用者決定。設定
 * {@code privacy.two-person-rule.enabled=true} で従来の別人が必要な規則に戻る）。
 *
 * <p>検査の内容（固定の違反コードだけを列挙し、設定値・username は出さない）:</p>
 * <ol>
 *   <li>{@code privacy-admin}・{@code role-admin}（#1017）の group の少なくとも1つが有効で {@code privacy.*} を許可し、privacy の拒否行を
 *       持たない。</li>
 *   <li>その group に所属する有効な管理者（{@link UserPermissionGroupMapper#selectEffectivePrivacyAdminUsernames}。
 *       OIDC でログインできる管理者だけを数え、break-glass username は大文字小文字を区別せず除く。LOCAL の方式は local でログインできる
 *       管理者を数え、緊急の口座と {@code admin} を除く。{@link UserPermissionGroupMapper#selectEffectiveLocalPrivacyAdminUsernames}。
 *       ENT-AUTH-F1 裁定8）が
 *       {@value #MIN_PRIVACY_ADMINISTRATORS} 名以上（1名で運用できる。2026-12-17 の利用者決定）。
 *       アカウントロックは数え方に影響しない（review P2-1）。</li>
 *   <li>{@code privacy-admin}・{@code role-admin} 以外の有効な group が {@code privacy.} 接頭辞の許可行を持たない（review P3-2）。</li>
 * </ol>
 *
 * <p>起動時の {@link #validate} は prod でも起動を止めない（WARN の log だけ。画面「機能の開放」と開放単位の評価は撤去した）。
 * 開いている capability は {@code privacy.retention.enabled} から読む。Journal の検査は {@code PrivacyJournalStartupVerifier} が別に行い、
 * hold の開始だけを止める。</p>
 *
 * <p>{@link SmartInitializingSingleton} で全 singleton 生成後・Tomcat の connector 開始前に実行する。読むだけで DB へは書かない。</p>
 */
@Component
@Profile("prod")
public class PrivacyProductionConfigurationValidator implements SmartInitializingSingleton,
        AdministratorStartupConditions, PrivacyAdministratorCounter {

    private static final Logger log = LoggerFactory.getLogger(PrivacyProductionConfigurationValidator.class);

    /** NF07 保持・保全を使うのに要る privacy の管理者（{@code privacy-admin}・{@code role-admin} の所属者）の人数（1名でよい。2026-12-17 の利用者決定）。 */
    public static final int MIN_PRIVACY_ADMINISTRATORS = 1;

    /** 開いている NF07 の開放単位の条件を満たさないまま起動したことを示す固定コード（監視のlog検索用）。 */
    public static final String LOG_CODE_STOPPED = "NF07_PRIVACY_STOPPED_AT_STARTUP";

    /** privacy-admin の所属者を照会できなかったことを示す違反コード（評価できない類。guard へは照会失敗として伝える）。 */
    private static final String UNVERIFIABLE_PRIVACY_ADMINS = "privacyAdmins.unverifiable";

    private static final String ADMIN_ROLE = "管理者";
    private static final String OIDC_PROVIDER_TYPE = "OIDC";

    private final PrivacyFeatureProperties featureProperties;
    private final OidcSecurityProperties oidcProperties;
    private final PermissionGroupMapper permissionGroupMapper;
    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final IdentityProviderMapper identityProviderMapper;
    /** ログインの方式（ENT-AUTH-F1 裁定8。無ければ OIDC の数え方）。 */
    private volatile LoginModePolicy loginModePolicy;

    /**
     * @param featureProperties NF07 の機能スイッチ（{@code privacy.retention.enabled}。{@code FeatureSwitches} を経由しない）
     */
    @Autowired
    public PrivacyProductionConfigurationValidator(PrivacyFeatureProperties featureProperties,
                                                   OidcSecurityProperties oidcProperties,
                                                   PermissionGroupMapper permissionGroupMapper,
                                                   UserPermissionGroupMapper userPermissionGroupMapper,
                                                   IdentityProviderMapper identityProviderMapper) {
        this.featureProperties = featureProperties;
        this.oidcProperties = oidcProperties;
        this.permissionGroupMapper = permissionGroupMapper;
        this.userPermissionGroupMapper = userPermissionGroupMapper;
        this.identityProviderMapper = identityProviderMapper;
    }

    @Autowired(required = false)
    public void setLoginModePolicy(LoginModePolicy loginModePolicy) {
        this.loginModePolicy = loginModePolicy;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validate();
    }

    /**
     * 開いている capability の条件を検査し、結果を log に出す（prod でも起動を止めない）。
     * 満たさなければ WARN（{@value #LOG_CODE_STOPPED}。違反の固定コードだけ）を出す。
     */
    public void validate() {
        Report report = report();
        if (report.enabled().isEmpty()) {
            log.info("[privacy] NF07の保持・保全が開いていないため、privacyの管理者の起動検査を行いません");
            return;
        }
        if (!report.satisfied()) {
            log.warn("{}: {}（起動は続けます）: privacyAdmins={}", LOG_CODE_STOPPED,
                    report.message(), report.administrators());
            return;
        }
        log.info("[privacy] NF07の開放の条件を確認しました: capabilities={} privacyAdmins={}",
                flagNames(report.enabled()), report.administrators());
    }

    /**
     * 開いている capability の条件の検査の結果（起動時の log と試験）。開いていなければ違反は空。違反は条件の不足と照会の失敗の全て。
     */
    public Report report() {
        Set<Capability> enabled = enabledCapabilities();
        if (enabled.isEmpty()) {
            return new Report(enabled, List.of(), -1);
        }
        String tenantId = authorizationTenantId();
        List<String> violations = new ArrayList<>();
        validatePrivacyAdminGroup(tenantId, violations);
        int administrators = validatePrivacyAdministrators(tenantId, violations);
        validateNoPrivacyAllowOutsidePrivacyAdmin(tenantId, violations);
        return new Report(enabled, violations, administrators);
    }

    /**
     * 起動時の検査の結果。
     *
     * @param enabled        開いている capability
     * @param violations     違反の固定コード
     * @param administrators privacy-admin の有効な管理者の人数（数えていなければ -1）
     */
    public record Report(Set<Capability> enabled, List<String> violations, int administrators) {

        public Report {
            enabled = Set.copyOf(enabled);
            violations = List.copyOf(violations);
        }

        /** 開いている capability の条件を全て満たすか。 */
        public boolean satisfied() {
            return violations.isEmpty();
        }

        /** 違反の説明（固定コードだけ）。 */
        public String message() {
            return "本番でNF07の開放単位（" + flagNames(enabled) + "）を開く条件を満たしません: " + String.join(",", violations);
        }
    }

    /**
     * 管理者の継続性guard（{@code AdministratorContinuityGuard}。RB-ADMIN-GUARD）向け: {@link #validate} と同じ照会
     * （{@code validatePrivacyAdministrators}）で privacy の有効な管理者（privacy-admin・role-admin の所属者）を数える。
     *
     * <p>NF07 保持・保全が開いている（{@code privacy.retention.enabled}）時だけ判定し、閉じている間は
     * {@link AdministratorConditionCheck#notEvaluated}（privacy-admin の人数は起動を止める条件ではなく保持・保全を使う条件のため。
     * feature-enablement-console design §14・J-17 の判定を、画面の撤去の後も保つ）。</p>
     *
     * <p>provider が無い場合は {@link #validate} と同じく満たさない扱いにする。照会に失敗した場合（{@code validatePrivacyAdministrators}
     * が例外を握って {@code privacyAdmins.unverifiable} にする場合）は、人数を比べられないことを guard へ伝えるため
     * {@link AdministratorConditionCheck#unverifiable} で返す（guard は拒否する）。業務の行は書かない。</p>
     */
    @Override
    public List<AdministratorConditionCheck> checkAdministratorConditions() {
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS;
        if (enabledCapabilities().isEmpty()) {
            return List.of(AdministratorConditionCheck.notEvaluated(condition, MIN_PRIVACY_ADMINISTRATORS));
        }
        List<String> missing = new ArrayList<>();
        int administrators = validatePrivacyAdministrators(authorizationTenantId(), missing);
        if (missing.contains(UNVERIFIABLE_PRIVACY_ADMINS)) {
            return List.of(AdministratorConditionCheck.unverifiable(condition, MIN_PRIVACY_ADMINISTRATORS));
        }
        return List.of(AdministratorConditionCheck.evaluated(condition, administrators, MIN_PRIVACY_ADMINISTRATORS,
                missing.isEmpty()));
    }

    /**
     * 権限グループの割当の画面向け: 起動時の検査と同じ照会（{@code validatePrivacyAdministrators}）で、NF07 の開閉に関わらず今の人数を
     * 数える（{@link #checkAdministratorConditions} は NF07 が閉じている間は判定しないため、開く前の案内に使えない）。参照の画面から
     * 呼ぶ。
     */
    @Override
    public AdministratorConditionCheck currentPrivacyAdministrators() {
        List<String> missing = new ArrayList<>();
        int administrators = validatePrivacyAdministrators(authorizationTenantId(), missing);
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS;
        if (missing.contains(UNVERIFIABLE_PRIVACY_ADMINS)) {
            return AdministratorConditionCheck.unverifiable(condition, MIN_PRIVACY_ADMINISTRATORS);
        }
        if (administrators < 0) {
            // シングルサインオンの接続（有効な OIDC の IdP）が未登録で数えられない。0 名として返すと、画面が理由を示せない。
            return AdministratorConditionCheck.notEvaluated(condition, MIN_PRIVACY_ADMINISTRATORS);
        }
        return AdministratorConditionCheck.evaluated(condition, administrators, MIN_PRIVACY_ADMINISTRATORS,
                missing.isEmpty());
    }

    private void validatePrivacyAdminGroup(String tenantId, List<String> missing) {
        Long count;
        try {
            count = permissionGroupMapper.countPrivacyAdminGroupsGrantingPrivacy(tenantId);
        } catch (RuntimeException e) {
            log.error("[privacy] privacyを許可するgroup（privacy-admin・role-admin）の状態を照会できません", e);
            missing.add("privacyAdminGroup.unverifiable");
            return;
        }
        if (count == null || count < 1L) {
            missing.add("privacyAdminGroup.notGrantingPrivacy");
        }
    }

    /**
     * privacy の有効な管理者の人数（OIDC でログインできる管理者。break-glass username を除く）を返す。数えられなければ -1。
     * 「OIDC でログインできる」は {@code ProductionSecurityConfigurationValidator#validateOidcAdministrators} と同じ判定
     * （設定tenant・issuer の有効な OIDC provider に APPROVED の外部identity link を持つ）。
     */
    private int validatePrivacyAdministrators(String tenantId, List<String> missing) {
        LoginModePolicy mode = loginModePolicy;
        if (mode != null && mode.isLocal()) {
            return validateLocalPrivacyAdministrators(tenantId, missing);
        }
        String identityTenantId = trimmed(oidcProperties == null ? null : oidcProperties.getTenantId());
        String issuer = trimmed(oidcProperties == null ? null : oidcProperties.getIssuerUri());
        if (identityTenantId == null || issuer == null) {
            missing.add("privacyAdmins.oidcProviderUnavailable");
            return -1;
        }
        List<String> usernames;
        try {
            IdentityProvider provider = identityProviderMapper == null ? null
                    : identityProviderMapper.selectEnabledByTenantAndIssuer(identityTenantId, issuer);
            if (provider == null || provider.getId() == null
                    || !OIDC_PROVIDER_TYPE.equalsIgnoreCase(provider.getProviderType())) {
                missing.add("privacyAdmins.oidcProviderUnavailable");
                return -1;
            }
            usernames = userPermissionGroupMapper.selectEffectivePrivacyAdminUsernames(
                    tenantId, ADMIN_ROLE, identityTenantId, provider.getId());
        } catch (RuntimeException e) {
            log.error("[privacy] privacyの管理者を照会できません", e);
            missing.add(UNVERIFIABLE_PRIVACY_ADMINS);
            return -1;
        }
        return countPrivacyAdministrators(usernames, Set.of(), missing);
    }

    /**
     * LOCAL の方式（ENT-AUTH-F1 裁定8）: privacy の有効な管理者のうち local でログインできる管理者（パスワードを持つ）を数える。緊急の口座と、
     * 本番初回の bootstrap の口座 {@code admin} は数えない（日常の管理者の数え方 {@code ProductionSecurityConfigurationValidator} と同じ）。
     */
    private int validateLocalPrivacyAdministrators(String tenantId, List<String> missing) {
        List<String> usernames;
        try {
            usernames = userPermissionGroupMapper.selectEffectiveLocalPrivacyAdminUsernames(tenantId, ADMIN_ROLE);
        } catch (RuntimeException e) {
            log.error("[privacy] privacyの管理者を照会できません", e);
            missing.add(UNVERIFIABLE_PRIVACY_ADMINS);
            return -1;
        }
        return countPrivacyAdministrators(usernames,
                Set.of(com.ses.config.ProductionBootstrapMode.BOOTSTRAP_USERNAME.toLowerCase(Locale.ROOT)), missing);
    }

    private int countPrivacyAdministrators(List<String> usernames, Set<String> excluded, List<String> missing) {
        if (usernames == null) {
            missing.add(UNVERIFIABLE_PRIVACY_ADMINS);
            return -1;
        }
        // break-glass username は incident 外の OIDC session が失効させられ、break-glass session では privacy が
        // DENY_SCOPE になるため数えない。DB の照合順序が大文字小文字を区別しないため、比較も区別しない（SecurityConfig と同じ）。
        Set<String> breakGlass = breakGlassUsernames();
        Set<String> administrators = new TreeSet<>();
        usernames.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .map(username -> username.toLowerCase(Locale.ROOT))
                .filter(username -> !breakGlass.contains(username) && !excluded.contains(username))
                .forEach(administrators::add);
        if (administrators.size() < MIN_PRIVACY_ADMINISTRATORS) {
            missing.add("privacyAdmins.insufficient[current=" + administrators.size()
                    + ";required=" + MIN_PRIVACY_ADMINISTRATORS + "]");
        }
        return administrators.size();
    }

    private void validateNoPrivacyAllowOutsidePrivacyAdmin(String tenantId, List<String> missing) {
        List<String> groupKeys;
        try {
            groupKeys = permissionGroupMapper.selectGroupKeysAllowingPrivacyOutsidePrivacyAdmin(tenantId);
        } catch (RuntimeException e) {
            log.error("[privacy] privacy-admin・role-admin以外のgroupのprivacy許可行を照会できません", e);
            missing.add("privacyAllow.unverifiable");
            return;
        }
        if (groupKeys == null) {
            missing.add("privacyAllow.unverifiable");
            return;
        }
        if (!groupKeys.isEmpty()) {
            // group key は設定識別子であり利用者情報を含まない（既存の '*' 検査と同じく出す）。
            missing.add("privacyAllow.outsidePrivacyAdmin[" + String.join(";", new TreeSet<>(groupKeys)) + "]");
        }
    }

    /**
     * 開いている capability（{@code privacy.retention.enabled} を直接読む）。
     */
    private Set<Capability> enabledCapabilities() {
        Set<Capability> enabled = EnumSet.noneOf(Capability.class);
        if (featureProperties == null) {
            return enabled;
        }
        if (featureProperties.getRetention().isEnabled()) {
            enabled.add(Capability.RETENTION);
        }
        return enabled;
    }

    /** {@code AuthorizationServiceImpl}・{@code PermissionGroupManagementServiceImpl} が group を評価する tenant。 */
    private String authorizationTenantId() {
        String configured = oidcProperties == null ? null : oidcProperties.getTenantId();
        return StringUtils.hasText(configured) ? configured : "default";
    }

    /** break-glass username（前後空白を除き小文字化）。 */
    private Set<String> breakGlassUsernames() {
        Set<String> result = new LinkedHashSet<>();
        if (oidcProperties != null && oidcProperties.getBreakGlassUsernames() != null) {
            oidcProperties.getBreakGlassUsernames().stream()
                    .filter(StringUtils::hasText)
                    .map(name -> name.trim().toLowerCase(Locale.ROOT))
                    .forEach(result::add);
        }
        return result;
    }

    private static String trimmed(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String flagNames(Set<Capability> enabled) {
        List<String> names = new ArrayList<>();
        for (Capability capability : enabled) {
            names.add("privacy." + capability.name().toLowerCase(Locale.ROOT) + ".enabled");
        }
        return String.join(",", names);
    }
}
