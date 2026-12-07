package com.ses.privacy.production;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitchProperties;
import com.ses.entity.IdentityProvider;
import com.ses.entity.privacy.RetentionPolicy;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpeningInformation;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.PropertyFeatureEnablementStateSource;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.mapper.privacy.RetentionPolicyMapper;
import com.ses.privacy.production.PrivacyAccessGuard.Capability;
import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;
import com.ses.privacy.production.dsar.PrivacyDsarSettings;
import com.ses.privacy.production.retention.hold.PrivacyHoldDecisions;
import com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier;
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
 * 本番の NF07（保持・保全・DSAR）の開放の条件の検査と、その評価器（W3-14b、production-bridge-phased-plan.md §3.1.1・§5.1、
 * feature-enablement-console design §4.4・§8.5 の 6。FE-C05・ENT-FE-C3）。署名の登録は条件にしない（requirements §2 の D-12）。機能の
 * 開閉は privacy-admin の管理者1名で行い、業務の中の二人の確認（解除の2つの claim・規則の登録者と有効化者・開示の作成者と承認者）は
 * それぞれの業務の側で変わらずに守る。
 *
 * <p>検査の内容（固定の違反コードだけを列挙し、設定値・username は出さない）:</p>
 * <ol>
 *   <li>{@code privacy-admin} group が有効で {@code privacy.*} を許可し、privacy の拒否行を持たない。</li>
 *   <li>{@code privacy-admin} の有効な管理者（{@link UserPermissionGroupMapper#selectEffectivePrivacyAdminUsernames}。
 *       OIDC でログインできる管理者だけを数え、break-glass username は大文字小文字を区別せず除く。LOCAL の方式は local でログインできる
 *       管理者を数え、緊急の口座と {@code admin} を除く。{@link UserPermissionGroupMapper#selectEffectiveLocalPrivacyAdminUsernames}。
 *       ENT-AUTH-F1 裁定8）が
 *       {@value #MIN_PRIVACY_ADMINISTRATORS} 名以上（業務の中の二人の確認の前提）。アカウントロックは数え方に影響しない（review P2-1）。</li>
 *   <li>{@code privacy-admin} 以外の有効な group が {@code privacy.} 接頭辞の許可行を持たない（review P3-2）。</li>
 *   <li>{@code dsar}: 画面で管理者が入れる設定（{@code PrivacyDsarRules}）: 請求への回答の日数が 1〜366（{@code dsar.dueDaysUnset}）、
 *       開示する資料を保存する期間が1時間〜366日（{@code dsar.packageMaxAgeUnset}）、本人確認の手順書の名称と版
 *       （{@code dsar.identityRuleUnset}）。F2 provider が1件以上（{@code dsar.providersUnregistered}）。</li>
 *   <li>{@code retention}: Journal の開放の条件の結果（appender の権限。{@link PrivacyJournalStartupVerifier#enablementResult}）。</li>
 * </ol>
 *
 * <p>評価器（{@link FeatureConditionEvaluator}。NF07 の2件）は {@link #validate} と同じ method を呼ぶ（条件の写しを作らない。PR #130 の形）。
 * 照会の失敗（{@code *.unverifiable}・{@code journal.unreachable}）は評価できない類で、一度の失敗では閉じない（review P2-1）。</p>
 *
 * <p>起動時の {@link #validate} は prod でも機能の条件では起動を止めない（log だけ。開いている NF07 の開放単位を閉じるのは
 * {@code FeatureEnablementStartupEvaluator} の起動時の評価）。開いている capability は開放状態の源から読む。</p>
 *
 * <p>{@link SmartInitializingSingleton} で全 singleton 生成後・Tomcat の connector 開始前に実行する。読むだけで DB へは書かない
 * （継続性 guard の判定だけは、開放状態を読む前に機能の開放の世代の行を lock する。{@link PrivacyEnablementStateReader}）。</p>
 */
@Component
@Profile("prod")
public class PrivacyProductionConfigurationValidator implements SmartInitializingSingleton,
        AdministratorStartupConditions, FeatureConditionEvaluator, PrivacyAdministratorCounter {

    private static final Logger log = LoggerFactory.getLogger(PrivacyProductionConfigurationValidator.class);

    /** 登録者と有効化者の分離（NF07-REG）等の SoD に要る privacy-admin の人数（§5.1）。 */
    public static final int MIN_PRIVACY_ADMINISTRATORS = 2;

    /** 開いている NF07 の開放単位の条件を満たさないまま起動したことを示す固定コード（監視のlog検索用）。 */
    public static final String LOG_CODE_STOPPED = "NF07_PRIVACY_STOPPED_AT_STARTUP";

    /** privacy-admin の所属者を照会できなかったことを示す違反コード（評価できない類。guard へは照会失敗として伝える）。 */
    private static final String UNVERIFIABLE_PRIVACY_ADMINS = "privacyAdmins.unverifiable";

    private static final String ADMIN_ROLE = "管理者";
    private static final String OIDC_PROVIDER_TYPE = "OIDC";
    /** 確認画面に出す今の状態の文言の key（{@code featureEnablement.information.} の後に続く）。 */
    public static final List<String> INFORMATION_KEYS = List.of("privacyAdministrators", "privacyAdministratorsUnknown",
            "retentionPolicies", "retentionPoliciesUnknown", "unknownStarterAccepted");
    /** 有効な保存期間の規則の状態（{@code PrivacyPolicyRegistrationService} の {@code CURRENT}）。 */
    private static final String POLICY_STATUS_CURRENT = "CURRENT";

    private final FeatureEnablementStateSource stateSource;
    private final PrivacyDsarSettingSource dsarSettings;
    private final OidcSecurityProperties oidcProperties;
    private final PermissionGroupMapper permissionGroupMapper;
    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final IdentityProviderMapper identityProviderMapper;
    private final ProductionPrivacyProviderRegistry providerRegistry;
    /** Journal の起動時検査（保持・保全の開放の条件。無ければ評価できない）。 */
    private volatile PrivacyJournalStartupVerifier journalVerifier;
    /** 登録済みの保存期間の規則の件数（確認画面に出す。無ければ出さない）。 */
    private volatile RetentionPolicyMapper retentionPolicyMapper;
    /** 保全の解除の規則（確認画面に出す。無ければ出さない）。 */
    private volatile PrivacyHoldDecisions holdDecisions;
    /** ログインの方式（ENT-AUTH-F1 裁定8。無ければ OIDC の数え方）。 */
    private volatile LoginModePolicy loginModePolicy;
    /** 継続性 guard が NF07 の開放状態を DB から読む部品（無ければ従来どおり常に判定する）。 */
    private volatile PrivacyEnablementStateReader enablementStateReader;

    /** property の源（{@code privacy.*}）で包む（既存の試験のため）。 */
    public PrivacyProductionConfigurationValidator(PrivacyFeatureProperties featureProperties,
                                                   OidcSecurityProperties oidcProperties,
                                                   PermissionGroupMapper permissionGroupMapper,
                                                   UserPermissionGroupMapper userPermissionGroupMapper,
                                                   IdentityProviderMapper identityProviderMapper,
                                                   ProductionPrivacyProviderRegistry providerRegistry) {
        this(propertyStateSource(featureProperties), new PrivacyDsarSettingSource.Property(featureProperties), oidcProperties,
                permissionGroupMapper, userPermissionGroupMapper, identityProviderMapper, providerRegistry);
    }

    /**
     * @param stateSource  開放状態の源（NF07 の開いている capability を読む。{@code FeatureSwitches} を経由しない）
     * @param dsarSettings 本人請求の設定の源
     */
    @Autowired
    public PrivacyProductionConfigurationValidator(FeatureEnablementStateSource stateSource,
                                                   PrivacyDsarSettingSource dsarSettings,
                                                   OidcSecurityProperties oidcProperties,
                                                   PermissionGroupMapper permissionGroupMapper,
                                                   UserPermissionGroupMapper userPermissionGroupMapper,
                                                   IdentityProviderMapper identityProviderMapper,
                                                   ProductionPrivacyProviderRegistry providerRegistry) {
        this.stateSource = stateSource;
        this.dsarSettings = dsarSettings;
        this.oidcProperties = oidcProperties;
        this.permissionGroupMapper = permissionGroupMapper;
        this.userPermissionGroupMapper = userPermissionGroupMapper;
        this.identityProviderMapper = identityProviderMapper;
        this.providerRegistry = providerRegistry;
    }

    /** {@code privacy.*} の flag を property の開放状態の源で読む（{@code FeatureSwitchProperties#toggle} と同じ値）。 */
    private static FeatureEnablementStateSource propertyStateSource(PrivacyFeatureProperties featureProperties) {
        FeatureSwitchProperties properties = new FeatureSwitchProperties();
        properties.usePrivacyFeatureProperties(featureProperties);
        return new PropertyFeatureEnablementStateSource(properties);
    }

    @Autowired(required = false)
    public void setJournalVerifier(PrivacyJournalStartupVerifier journalVerifier) {
        this.journalVerifier = journalVerifier;
    }

    @Autowired(required = false)
    public void setRetentionPolicyMapper(RetentionPolicyMapper retentionPolicyMapper) {
        this.retentionPolicyMapper = retentionPolicyMapper;
    }

    @Autowired(required = false)
    public void setHoldDecisions(PrivacyHoldDecisions holdDecisions) {
        this.holdDecisions = holdDecisions;
    }

    @Autowired(required = false)
    public void setEnablementStateReader(PrivacyEnablementStateReader enablementStateReader) {
        this.enablementStateReader = enablementStateReader;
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
     * 開いている capability の条件を検査し、結果を log に出す（prod でも起動を止めない。feature-enablement-console design §4.4）。
     * 満たさなければ WARN（{@value #LOG_CODE_STOPPED}。違反の固定コードだけ）を出す。開いている開放単位を閉じるのは起動時の評価。
     */
    public void validate() {
        Report report = report();
        if (report.enabled().isEmpty()) {
            log.info("[privacy] NF07の保持・保全・DSARが開いていないため、privacy-adminの起動検査を行いません");
            return;
        }
        if (!report.satisfied()) {
            log.warn("{}: {}（起動は続けます。開いている開放単位は起動時の評価で閉じます）: privacyAdmins={}", LOG_CODE_STOPPED,
                    report.message(), report.administrators());
            return;
        }
        log.info("[privacy] NF07の開放の条件を確認しました: capabilities={} privacyAdmins={}",
                flagNames(report.enabled()), report.administrators());
        if (report.enabled().contains(Capability.DSAR)) {
            // 値は個人情報の管理者だけに見せるため、log には設定済みか否かだけを出す（ENT-FE-C3b の P3-4）
            PrivacyDsarSettings settings = dsarSettings == null ? PrivacyDsarSettings.NONE : dsarSettings.current();
            log.info("[privacy] DSARの設定: dueDays={} packageMaxAge={} identityRule={}", setOrNot(settings.dueDays()),
                    setOrNot(settings.packageMaxAge()), setOrNot(settings.identityRuleRef()));
        }
    }

    private static String setOrNot(Object value) {
        return value == null ? "未設定" : "設定済み";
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
        if (enabled.contains(Capability.DSAR)) {
            validateDsarPrerequisites(dsarSettings == null ? null : dsarSettings.current(), violations);
        }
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

    // ---------------------------------------------------------------- 評価器（FE-C05）

    @Override
    public Set<Feature> features() {
        return EnumSet.of(Feature.NF07_RETENTION, Feature.NF07_DSAR);
    }

    /**
     * NF07 の開放単位の条件（requirements §6.11・§6.12）。本人請求の設定は評価に渡された snapshot から読む（書込みの transaction の
     * 中では読み直した snapshot。design §3.2）。Journal は {@code remoteChecksAllowed} なら再検査し、そうでなければ最後の結果を使う。
     */
    @Override
    public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
        Capability capability = feature == Feature.NF07_DSAR ? Capability.DSAR : Capability.RETENTION;
        String tenantId = authorizationTenantId();
        List<FeatureConditionCheck> checks = new ArrayList<>();
        if (capability == Capability.DSAR) {
            List<String> dsar = new ArrayList<>();
            validateDsarPrerequisites(dsarSettings == null ? null : dsarSettings.fromSnapshot(context.snapshot()), dsar);
            addAll(checks, dsar, "dsar.prerequisites");
        }
        List<String> administrators = new ArrayList<>();
        validatePrivacyAdminGroup(tenantId, administrators);
        validatePrivacyAdministrators(tenantId, administrators);
        validateNoPrivacyAllowOutsidePrivacyAdmin(tenantId, administrators);
        addAll(checks, administrators, "privacyAdmins.valid");
        if (capability == Capability.RETENTION) {
            checks.addAll(journalChecks(context.remoteChecksAllowed()));
        }
        return checks;
    }

    /**
     * 開く操作の世代の行の lock の前に Journal を再検査する（間隔の下限は再検査の側が守る。lock の中の評価は最後の結果を読む。
     * review rb-fe-c P2-6）。保持・保全だけ。
     */
    @Override
    public void refreshRemote(Feature feature) {
        PrivacyJournalStartupVerifier verifier = journalVerifier;
        if (feature == Feature.NF07_RETENTION && verifier != null) {
            verifier.reverify();
        }
    }

    /**
     * Journal の開放の条件の結果（appender の権限。requirements §6.11 の (e)）。外部への検査（再検査）は {@code remoteChecksAllowed}
     * の評価（起動時・定期・画面の再評価。lock を持たない）だけで行い、開く操作（lock の中）は {@link #refreshRemote} の後の最後の
     * 結果を読む。
     */
    private List<FeatureConditionCheck> journalChecks(boolean remoteChecksAllowed) {
        PrivacyJournalStartupVerifier verifier = journalVerifier;
        if (verifier == null) {
            return List.of(FeatureConditionCheck.unverifiable("journal.verifier.unverifiable",
                    FeatureConditionCheck.Category.AUTO));
        }
        PrivacyJournalStartupVerifier.Result result = remoteChecksAllowed ? verifier.reverify()
                : verifier.enablementResult();
        if (result == null) {
            return List.of(FeatureConditionCheck.unverifiable("journal.verifier.unverifiable",
                    FeatureConditionCheck.Category.AUTO));
        }
        return switch (result.availability()) {
            case AVAILABLE -> List.of(FeatureConditionCheck.satisfied("journal.appender",
                    FeatureConditionCheck.Category.AUTO, null));
            case NOT_CONFIGURED -> List.of(FeatureConditionCheck.unsatisfied("journal.notConfigured",
                    FeatureConditionCheck.Category.AUTO));
            case UNAVAILABLE -> {
                List<FeatureConditionCheck> checks = new ArrayList<>();
                for (String code : result.violations()) {
                    checks.add(FeatureConditionCheck.unsatisfied(code.startsWith("journal.") ? code : "journal." + code,
                            FeatureConditionCheck.Category.AUTO));
                }
                if (checks.isEmpty()) {
                    checks.add(FeatureConditionCheck.unverifiable("journal.unverifiable",
                            FeatureConditionCheck.Category.AUTO));
                }
                yield checks;
            }
        };
    }

    /**
     * 確認画面に出す今の状態: 個人情報の管理者の人数（必要な人数を添える。数えられなければその旨）と、保持・保全は登録済みの保存期間の
     * 規則の件数、開始者の分からない保全の解除を認める設定ならその旨（配備の設定だけで緩められるため、開く人が気付けるように出す）。人数は条件と
     * 同じ照会で数える。
     */
    @Override
    public List<FeatureOpeningInformation> openingInformation(Feature feature, FeatureEvaluationContext context) {
        List<FeatureOpeningInformation> information = new ArrayList<>();
        int administrators = validatePrivacyAdministrators(authorizationTenantId(), new ArrayList<>());
        String required = Integer.toString(MIN_PRIVACY_ADMINISTRATORS);
        information.add(administrators < 0
                ? new FeatureOpeningInformation("privacyAdministratorsUnknown", List.of(required))
                : new FeatureOpeningInformation("privacyAdministrators", List.of(Integer.toString(administrators), required)));
        RetentionPolicyMapper policies = retentionPolicyMapper;
        if (feature == Feature.NF07_RETENTION && policies != null) {
            information.add(retentionPolicies(policies));
        }
        PrivacyHoldDecisions decisions = holdDecisions;
        if (feature == Feature.NF07_RETENTION && decisions != null && decisions.unknownStarterAccepted()) {
            information.add(new FeatureOpeningInformation("unknownStarterAccepted", List.of()));
        }
        return information;
    }

    private FeatureOpeningInformation retentionPolicies(RetentionPolicyMapper policies) {
        try {
            Long current = policies.selectCount(new LambdaQueryWrapper<RetentionPolicy>()
                    .eq(RetentionPolicy::getTenantId, authorizationTenantId())
                    .eq(RetentionPolicy::getStatus, POLICY_STATUS_CURRENT));
            return new FeatureOpeningInformation("retentionPolicies", List.of(Long.toString(current == null ? 0L : current)));
        } catch (RuntimeException e) {
            log.warn("[privacy] 保存期間の規則の件数を照会できません: exceptionClass={}", e.getClass().getSimpleName());
            return new FeatureOpeningInformation("retentionPoliciesUnknown", List.of());
        }
    }

    private static void addAll(List<FeatureConditionCheck> checks, List<String> violations, String satisfiedCode) {
        if (violations.isEmpty()) {
            checks.add(FeatureConditionCheck.satisfied(satisfiedCode, FeatureConditionCheck.Category.AUTO, null));
            return;
        }
        for (String code : violations) {
            checks.add(FeatureConditionCheck.unsatisfied(code, FeatureConditionCheck.Category.AUTO));
        }
    }
    /**
     * 管理者の継続性guard（{@code AdministratorContinuityGuard}。RB-ADMIN-GUARD）向け: {@link #validate} と同じ照会
     * （{@code validatePrivacyAdministrators}）で privacy-admin の有効な管理者を数える。
     *
     * <p>NF07 を DB の開放状態で管理する間（feature-enablement-console design §14。J-17）は、NF07 保持・保全か DSAR が開いている
     * （{@code OPEN}）時だけ判定し、それ以外は {@link AdministratorConditionCheck#notEvaluated}（privacy-admin の人数は
     * 起動を止める条件ではなく NF07 の開放の条件になったため、閉じている間に人数を割っても NF07 が閉じたままになるだけ）。開放状態を
     * DB から読めなければ {@link AdministratorConditionCheck#unverifiable}（guard は利用者の管理の変更を全て拒否する）。NF07 を DB で
     * 管理していない間は、従来どおり開閉に関わらず判定する。</p>
     *
     * <p>provider が無い場合は {@link #validate} と同じく満たさない扱いにする。照会に失敗した場合（{@code validatePrivacyAdministrators}
     * が例外を握って {@code privacyAdmins.unverifiable} にする場合）は、人数を比べられないことを guard へ伝えるため
     * {@link AdministratorConditionCheck#unverifiable} で返す（guard は拒否する）。業務の行は書かないが、開放状態を読む前に機能の開放の
     * 世代の行を X lock する（行が無ければ作る。{@link PrivacyEnablementStateReader#read}）。</p>
     */
    @Override
    public List<AdministratorConditionCheck> checkAdministratorConditions() {
        AdministratorConditionCheck.Condition privacyCondition =
                AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS;
        PrivacyEnablementStateReader reader = enablementStateReader;
        if (reader != null) {
            switch (reader.read()) {
                case INACTIVE -> {
                    return List.of(AdministratorConditionCheck.notEvaluated(privacyCondition, MIN_PRIVACY_ADMINISTRATORS));
                }
                case UNREADABLE -> {
                    return List.of(AdministratorConditionCheck.unverifiable(privacyCondition, MIN_PRIVACY_ADMINISTRATORS));
                }
                default -> {
                    // ACTIVE（開いている）と NOT_DATABASE_MANAGED は判定する
                }
            }
        }
        List<String> missing = new ArrayList<>();
        int administrators = validatePrivacyAdministrators(authorizationTenantId(), missing);
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS;
        if (missing.contains(UNVERIFIABLE_PRIVACY_ADMINS)) {
            return List.of(AdministratorConditionCheck.unverifiable(condition, MIN_PRIVACY_ADMINISTRATORS));
        }
        return List.of(AdministratorConditionCheck.evaluated(condition, administrators, MIN_PRIVACY_ADMINISTRATORS,
                missing.isEmpty()));
    }

    /**
     * 権限グループの割当の画面向け: 開放の条件と同じ照会（{@code validatePrivacyAdministrators}）で、NF07 の開閉に関わらず今の人数を
     * 数える（{@link #checkAdministratorConditions} は NF07 が閉じている間は判定しないため、開く前の案内に使えない）。参照の画面から
     * 呼ぶため、開放状態（{@link PrivacyEnablementStateReader#read}。世代の行を lock する）は読まず、lock を取らない。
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

    /**
     * DSAR を開く追加の前提（§5.1 の表。NF07-A2b・ENT-FE-C3）: 画面で管理者が入れる設定（回答の日数・開示する資料を保存する期間・本人
     * 確認の手順書の名称と版。既定の値は無い。未設定・使えない値は不足）と F2 provider の登録。
     */
    private void validateDsarPrerequisites(PrivacyDsarSettings values, List<String> missing) {
        if (values == null || values.dueDays() == null) {
            missing.add("dsar.dueDaysUnset");
        }
        if (values == null || values.packageMaxAge() == null) {
            missing.add("dsar.packageMaxAgeUnset");
        }
        if (values == null || values.identityRuleRef() == null) {
            missing.add("dsar.identityRuleUnset");
        }
        int providers;
        try {
            providers = providerRegistry == null ? 0 : providerRegistry.providers().size();
        } catch (RuntimeException e) {
            log.error("[privacy] F2 providerの登録を確認できません", e);
            providers = 0;
        }
        if (providers < 1) {
            missing.add("dsar.providersUnregistered");
        }
    }

    private void validatePrivacyAdminGroup(String tenantId, List<String> missing) {
        Long count;
        try {
            count = permissionGroupMapper.countPrivacyAdminGroupsGrantingPrivacy(tenantId);
        } catch (RuntimeException e) {
            log.error("[privacy] privacy-admin groupの状態を照会できません", e);
            missing.add("privacyAdminGroup.unverifiable");
            return;
        }
        if (count == null || count != 1L) {
            missing.add("privacyAdminGroup.notGrantingPrivacy");
        }
    }

    /**
     * 有効な privacy-admin の人数（OIDC でログインできる管理者。break-glass username を除く）を返す。数えられなければ -1。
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
            log.error("[privacy] privacy-adminの所属者を照会できません", e);
            missing.add(UNVERIFIABLE_PRIVACY_ADMINS);
            return -1;
        }
        return countPrivacyAdministrators(usernames, Set.of(), missing);
    }

    /**
     * LOCAL の方式（ENT-AUTH-F1 裁定8）: 有効な privacy-admin のうち local でログインできる管理者（パスワードを持つ）を数える。緊急の口座と、
     * 本番初回の bootstrap の口座 {@code admin} は数えない（日常の管理者の数え方 {@code ProductionSecurityConfigurationValidator} と同じ）。
     */
    private int validateLocalPrivacyAdministrators(String tenantId, List<String> missing) {
        List<String> usernames;
        try {
            usernames = userPermissionGroupMapper.selectEffectiveLocalPrivacyAdminUsernames(tenantId, ADMIN_ROLE);
        } catch (RuntimeException e) {
            log.error("[privacy] privacy-adminの所属者を照会できません", e);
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
            log.error("[privacy] privacy-admin以外のgroupのprivacy許可行を照会できません", e);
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
     * 開いている capability（開放状態の源を直接読む。feature-enablement-console design §8.5 の 2）。
     */
    private Set<Capability> enabledCapabilities() {
        Set<Capability> enabled = EnumSet.noneOf(Capability.class);
        if (stateSource == null) {
            return enabled;
        }
        if (stateSource.isOpen(Feature.NF07_RETENTION)) {
            enabled.add(Capability.RETENTION);
        }
        if (stateSource.isOpen(Feature.NF07_DSAR)) {
            enabled.add(Capability.DSAR);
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
