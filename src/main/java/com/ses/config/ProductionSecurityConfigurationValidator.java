package com.ses.config;

import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.entity.SysUser;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import com.ses.mapper.UserMfaMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.net.URI;
import java.net.URISyntaxException;

/**
 * 本番起動時に、ログインの方式（{@link LoginMode}）・OIDC・緊急の口座・暗号鍵のfail-closed設定を検証する。
 *
 * <p>ログインの方式（ENT-AUTH-F1）: {@code LOGIN_MODE} が必須。OIDC の方式は IdP の固定 metadata と多要素の保証の許可値を求め、LOCAL の方式は
 * OIDC の設定を置かせない（{@link LoginModePolicy#configurationProblems}）。日常の管理者は2名以上（OIDC は APPROVED の外部 ID、LOCAL は
 * 有効でパスワードを持ち、初回の設定を終えた管理者（認証アプリを一度でも登録した記録がある。F1b P3-1・F1c P2-N1）。今の認証アプリの登録は
 * 条件にせず、未登録の数を WARN と metric と画面の帯で出す）、緊急の口座はちょうど1つで
 * {@code admin} と別の口座。初回の bootstrap の完了の後は、人数の不足では起動を止めず（日常の管理者が0名の時だけ止める）、ERROR の log・
 * metric・画面の帯・管理者への通知で知らせる（{@link AdministratorReadinessMonitor}）。</p>
 *
 * <p>本番初回の期限付きbootstrap mode（{@link ProductionBootstrapMode}）の有効期間中だけ、break-glass管理者の
 * 登録検査（ちょうど1件・有効な管理者・MFA登録済み）と、日常の管理者の人数検査を省略し、
 * 代わりにbootstrapの前提を検査する。通常local loginの無効化を含むその他の検査は常に行い、
 * bootstrapを無効にすれば完全な検査へ戻る。
 *
 * <p>bootstrapを無効にした起動で完全な検査が通ったら、初回bootstrapの完了marker
 * （{@link ProductionBootstrapCompletionLatch}）を書く（冪等。review P2-A）。書けなければ起動を拒否する（fail-closed）。
 */
@Component
@Profile("prod")
@RequiredArgsConstructor
public class ProductionSecurityConfigurationValidator implements ApplicationRunner, AdministratorStartupConditions {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ProductionSecurityConfigurationValidator.class);

    private static final String DEFAULT_MFA_KEY = "dev-only-change-this-mfa-key";
    private static final String DEFAULT_SESSION_KEY = "dev-only-change-this-session-key";
    private static final String ADMIN_ROLE = "管理者";
    private static final String OIDC_PROVIDER_TYPE = "OIDC";
    /**
     * break-glass username に許す文字（ASCII の英数字と {@code . _ -}）。実行時の判定は ASCII の大文字小文字だけを
     * 同一視するため、ASCII 以外の名前は DB の照合順序（UCA 4.0.0）との細かな差に依存してしまう（DOC-FINAL delta review P3-b）。
     */
    private static final java.util.regex.Pattern BREAK_GLASS_USERNAME_CHARS =
            java.util.regex.Pattern.compile("[A-Za-z0-9._-]+");

    /**
     * 日常の管理者の人数（2026-11-29 の利用者の決定。break-glass incident の起票1名と、起票者と別の承認1名。{@code BreakGlassServiceImpl}）。
     * 緊急の口座と初期管理者 {@code admin} は数えない。
     */
    static final int MIN_DAILY_ADMINISTRATORS = 2;

    /** 緊急の口座（break-glass username）の件数（ちょうどこの件数を要求する）。 */
    static final int BREAK_GLASS_ADMINISTRATORS = 1;

    /**
     * MFA assuranceの許可値として受けない {@code amr}（RFC 8176 で、1つの要素・認証の要素でないもの・環境の判定だけを表す値）。
     * {@code otp}・{@code fido}・{@code hwk}・{@code sms} 等はIdPによっては多要素の一部として返るため拒否しない
     * （返す条件を確かめるのは人の作業。deploy-runbook §1.0）。{@code validate-task-definition.ps1} の一覧と揃える。
     */
    static final Set<String> NON_MULTI_FACTOR_AMR = Set.of("pwd", "pin", "kba", "user", "rba", "geo", "wia");
    /** 許可値として受けない {@code acr}（OpenID Connect Core で、どの保証の水準も満たさないことを表す値）。 */
    static final Set<String> NON_MULTI_FACTOR_ACR = Set.of("0");

    /** Gemini APIの許可ホスト（GeminiTextServiceImplと同一のallowlist） */
    private static final Set<String> ALLOWED_AI_HOSTS = Set.of("generativelanguage.googleapis.com");

    private final OidcSecurityProperties oidcProperties;
    private final MfaSecurityProperties mfaProperties;
    private final PersistentSessionProperties sessionProperties;
    private final SysUserMapper sysUserMapper;
    private final UserMfaMapper userMfaMapper;
    private final com.ses.mapper.PermissionGroupMapper permissionGroupMapper;
    private final AiConfig aiConfig;
    private final OutboundUrlGuard outboundUrlGuard;

    /**
     * 本番初回の期限付きbootstrap mode。有効期間中だけbreak-glass登録の検査を省略する。
     * 不在・無効・期限切れなら完全な検査を行う（fail-closed）。
     */
    private ProductionBootstrapMode productionBootstrapMode;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProductionBootstrapMode(ProductionBootstrapMode productionBootstrapMode) {
        this.productionBootstrapMode = productionBootstrapMode;
    }

    /** 初回bootstrapの完了marker。不在なら完全な検査が通っても起動を拒否する（fail-closed）。 */
    private ProductionBootstrapCompletionLatch bootstrapCompletionLatch;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBootstrapCompletionLatch(ProductionBootstrapCompletionLatch bootstrapCompletionLatch) {
        this.bootstrapCompletionLatch = bootstrapCompletionLatch;
    }

    /** OIDCでログインできる管理者の人数検査に使う。不在なら完全な検査で拒否する（fail-closed）。 */
    private IdentityProviderMapper identityProviderMapper;
    private UserExternalIdentityMapper userExternalIdentityMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIdentityProviderMapper(IdentityProviderMapper identityProviderMapper) {
        this.identityProviderMapper = identityProviderMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUserExternalIdentityMapper(UserExternalIdentityMapper userExternalIdentityMapper) {
        this.userExternalIdentityMapper = userExternalIdentityMapper;
    }

    /** 節流と保存期間の範囲。単体の生成（試験等）では未配線で、検査しない。 */
    private LoginThrottleProperties loginThrottleProperties;
    private AccountRecordProperties accountRecordProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginProtection(LoginThrottleProperties loginThrottleProperties, AccountRecordProperties accountRecordProperties) {
        this.loginThrottleProperties = loginThrottleProperties;
        this.accountRecordProperties = accountRecordProperties;
    }

    /** 端末を覚える機能の値（#1527）。単体の生成（試験等）では未配線で、検査しない。 */
    private RememberedDeviceProperties rememberedDeviceProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRememberedDeviceProperties(RememberedDeviceProperties rememberedDeviceProperties) {
        this.rememberedDeviceProperties = rememberedDeviceProperties;
    }

    /** ログインの方式。単体の生成（試験等）で未配線なら OIDC の方式として検査する（従来の検査）。 */
    private LoginModePolicy loginModePolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginModePolicy(LoginModePolicy loginModePolicy) {
        this.loginModePolicy = loginModePolicy;
    }

    /** 人数の不足を起動の後に知らせる部品。未配線なら知らせない（起動の可否は変えない）。 */
    private AdministratorReadinessMonitor readinessMonitor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReadinessMonitor(AdministratorReadinessMonitor readinessMonitor) {
        this.readinessMonitor = readinessMonitor;
    }

    /** 鍵と登録の照合（ENT-AUTH-E B17）。単体の生成（試験等）では未配線で、照合しない。 */
    private com.ses.service.security.impl.MfaKeyInventory mfaKeyInventory;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMfaKeyInventory(com.ses.service.security.impl.MfaKeyInventory mfaKeyInventory) {
        this.mfaKeyInventory = mfaKeyInventory;
    }

    @Override
    public void run(ApplicationArguments args) {
        validate();
    }

    public void validate() {
        // 完了済みのbootstrapの再開は、必須監査を書いてから有効になる（ProductionBootstrapMode の runner。冪等）。
        // runner の順に依らず、有効・無効を判定する前に書かせる（RB-QUIESCE 2a review P1-1）
        if (productionBootstrapMode != null) {
            productionBootstrapMode.completePendingReopen();
        }
        boolean bootstrap = productionBootstrapMode != null && productionBootstrapMode.isActive();
        List<String> errors = new ArrayList<>();
        boolean local = loginModePolicy != null && loginModePolicy.isLocal();
        if (loginModePolicy != null) {
            errors.addAll(loginModePolicy.configurationProblems(oidcProperties.isEnabled(), oidcProperties.isLocalLoginEnabled()));
        }
        if (!local && !oidcProperties.isEnabled()) {
            errors.add("OIDCを有効化してください");
        }
        // OIDC login（OidcLoginUserService）・外部identityの登録と承認・MFAとsessionのtenantは、全てこの値で照合する。
        // 未設定でも従来は "default" と見なして検査が通ったが、実際のOIDC loginはproviderを解決できず全員が
        // ログインできなくなる（break-glassの起票もできない）。初回だけでなく常に必須（review P2-B）。
        if (!StringUtils.hasText(oidcProperties.getTenantId())) {
            errors.add("OIDCのtenant-id（OIDC_TENANT_ID）を設定してください（OIDC login・外部identity・MFAの照合に常に必要）");
        }
        if (local) {
            validateNoOidcMetadata(errors);
        } else {
            validateOidcMetadata(errors);
            // OIDC の方式は、bootstrap中も通常local loginの無効化が必須。初期管理者adminのlocal loginだけは
            // ProductionBootstrapModeが期限付きで開ける（他のユーザーのlocal loginは開かない）。
            if (oidcProperties.isLocalLoginEnabled()) {
                errors.add("通常local loginを無効化してください");
            }
        }
        if (!oidcProperties.isBreakGlassLoginEnabled()) {
            errors.add("break-glass login入口を有効化してください");
        }
        List<AdministratorConditionCheck> administrators = List.of();
        List<String> shortages = new ArrayList<>();
        if (bootstrap) {
            validateBootstrap(errors);
        } else {
            administrators = List.of(validateDailyAdministrators(errors, shortages), validateBreakGlassUsers(errors, shortages));
        }
        validateDefaultPermissionGroups(errors);
        // NF07 W-5: bootstrapでも通常でも、privacy flag の状態に関係なく常に検査する（V191 と同じ commit）。
        validatePrivacyDenyInvariant(errors);
        if (!mfaProperties.isEnabled() || !mfaProperties.isRequiredForBreakGlass()) {
            errors.add("break-glass MFAを必須化してください");
        }
        if (!local) {
            if (!oidcProperties.isRequireMfaAssurance()) {
                errors.add("OIDCのMFA assurance claim検証を有効化してください");
            }
            // 許可値が amr・acr とも空だと、IdPがMFAを確かめたloginも全て保証なしになり、誰もOIDCでログインできない。
            // bootstrapの間に作る管理者もOIDCでログインするため、bootstrapの起動でも検査する。
            if (!hasAcceptedValue(oidcProperties.getAcceptedMfaAmr()) && !hasAcceptedValue(oidcProperties.getAcceptedMfaAcr())) {
                errors.add("OIDCのMFA assurance claimの許可値（OIDC_ACCEPTED_MFA_AMRかOIDC_ACCEPTED_MFA_ACR）を1つ以上設定してください");
            }
            rejectNonMultiFactor(errors, oidcProperties.getAcceptedMfaAmr(), NON_MULTI_FACTOR_AMR, "OIDC_ACCEPTED_MFA_AMR");
            rejectNonMultiFactor(errors, oidcProperties.getAcceptedMfaAcr(), NON_MULTI_FACTOR_ACR, "OIDC_ACCEPTED_MFA_ACR");
        }
        if (sessionProperties.isAllowUntrackedSessions()) {
            errors.add("本番では未追跡sessionを許可しないでください");
        }
        // 永続sessionが無効だと、全ての要求が失効の照合なしで通る（PersistentSessionServiceImpl.validateAndTouch）。パスワードの変更・
        // 利用者の無効化・MFAのreset・break-glassの終了によるsessionの失効が全て効かなくなるため、bootstrapの起動でも拒否する。
        if (!sessionProperties.isEnabled()) {
            errors.add("永続session（PERSISTENT_SESSION_ENABLED）を無効にしないでください");
        }
        validateMfaKeyring(errors);
        validateMfaRanges(errors);
        validateLoginProtectionRanges(errors);
        requireRange(errors, "SESSION_EMPLOYEE_IDLE_TIMEOUT_MINUTES", sessionProperties.getEmployeeIdleTimeoutMinutes(), 30, 120);
        validateRememberedDevice(errors);
        if (mfaKeyInventory != null) {
            errors.addAll(mfaKeyInventory.problems());
        }
        validateSecret(errors, sessionProperties.getHashKey(), DEFAULT_SESSION_KEY, "session hash key");
        validateAiApiUrl(errors);
        // 初回の bootstrap の完了の後は、人数の不足（日常の管理者が1名以上いる時）で起動を止めない。止めると、認証アプリの登録し直しの
        // 途中の再起動などで企業の全員が使えなくなり、復旧に bootstrap の再開が要る。不足は ERROR・metric・帯・通知で知らせる（裁定4）
        boolean completed = !bootstrap && !shortages.isEmpty() && bootstrapCompleted();
        if (!completed) {
            errors.addAll(shortages);
        } else {
            log.error("[管理者] 本番の管理者の人数が足りません（起動は続けます。直してください）: {}", String.join("; ", shortages));
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException("本番security configurationが安全な既定値を満たしません: "
                    + String.join("; ", errors));
        }
        if (readinessMonitor != null && !bootstrap) {
            readinessMonitor.reportStartup(administrators, completed ? shortages : List.of(), unenrolledAdministrators(local));
        }
        if (productionBootstrapMode == null || !productionBootstrapMode.isRequested()) {
            markBootstrapCompleted();
        }
    }

    /** 確認コードの省略の日数とロール（管理者には、どの設定でも省略させない。知らないロールは書き間違いとして拒む）。 */
    private void validateRememberedDevice(List<String> errors) {
        if (rememberedDeviceProperties == null) {
            return;
        }
        requireRange(errors, "REMEMBERED_DEVICE_DAYS", rememberedDeviceProperties.getDays(), 1, RememberedDeviceProperties.MAX_DAYS);
        List<String> roles = rememberedDeviceProperties.getRoles() == null ? List.of() : rememberedDeviceProperties.getRoles();
        if (!com.ses.service.security.SessionIdlePolicy.EMPLOYEE_ROLES.containsAll(roles)) {
            errors.add("REMEMBERED_DEVICE_ROLESには営業・HR・マネージャー・要員だけを書いてください（管理者は対象にできません）");
        }
    }

    /** 管理者の画面の帯（{@link AdministratorReadinessMonitor}）: 認証アプリを登録していない日常の管理者の人数（LOCAL の方式だけ）。 */
    public int countUnenrolledAdministrators() {
        boolean local = loginModePolicy != null && loginModePolicy.isLocal();
        if (!local || productionBootstrapMode != null && productionBootstrapMode.isActive()) {
            return 0;
        }
        return unenrolledAdministrators(true);
    }

    /** 初回の bootstrap の完了の印があるか（読めなければ無いものとして、厳しい側の検査にする）。 */
    private boolean bootstrapCompleted() {
        try {
            return bootstrapCompletionLatch != null && bootstrapCompletionLatch.findCompletedAt().isPresent();
        } catch (RuntimeException e) {
            log.error("[bootstrap] 初回bootstrapの完了markerを読めないため、管理者の人数の不足で起動を止めます", e);
            return false;
        }
    }

    /** LOCAL の方式で、認証アプリを登録していない日常の管理者の人数（OIDC の方式・数えられない時は0。WARN と帯に使う）。 */
    private int unenrolledAdministrators(boolean local) {
        if (!local) {
            return 0;
        }
        try {
            Set<String> daily = localDailyAdministrators();
            daily.removeAll(normalizedNames(userMfaMapper.selectEnrolledActiveUsernamesByRole(tenantId(), ADMIN_ROLE)));
            if (!daily.isEmpty()) {
                log.warn("[管理者] 認証アプリを登録していない日常の管理者が{}名います（この人はログインできません）", daily.size());
            }
            return daily.size();
        } catch (RuntimeException e) {
            log.warn("[管理者] 認証アプリの登録の状態を数えられません: exceptionClass={}", e.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * 管理者の継続性guard（{@code AdministratorContinuityGuard}。RB-ADMIN-GUARD）向け: {@link #validate} と同じ分岐・
     * 同じ照会で、OIDCでログインできる管理者とbreak-glass管理者の条件を判定する。bootstrap中は {@link #validate} と同じく
     * どちらも判定しない。DBへは書かず、bootstrapの再開（{@code completePendingReopen}）も進めない。
     */
    @Override
    public List<AdministratorConditionCheck> checkAdministratorConditions() {
        if (productionBootstrapMode != null && productionBootstrapMode.isActive()) {
            return List.of(
                    AdministratorConditionCheck.notEvaluated(AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS,
                            MIN_DAILY_ADMINISTRATORS),
                    AdministratorConditionCheck.notEvaluated(
                            AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS,
                            BREAK_GLASS_ADMINISTRATORS));
        }
        List<String> errors = new ArrayList<>();
        List<String> shortages = new ArrayList<>();
        return List.of(validateDailyAdministrators(errors, shortages), validateBreakGlassUsers(errors, shortages));
    }

    /** 日常の管理者の条件（方式で数え方を分ける）。 */
    private AdministratorConditionCheck validateDailyAdministrators(List<String> errors, List<String> shortages) {
        return loginModePolicy != null && loginModePolicy.isLocal()
                ? validateLocalAdministrators(errors, shortages) : validateOidcAdministrators(errors, shortages);
    }

    /**
     * LOCAL の方式の日常の管理者: 設定の tenant の有効な管理者で、パスワード（の hash）を持ち、初回の設定を終え（ENT-AUTH-F1b P3-1。
     * {@code SysUserMapper#selectLocalDailyAdministratorUsernames}）、緊急の口座と初期管理者 {@code admin} でない人。
     * 認証アプリの登録は数えない（登録し直しの途中で人数を割り、guard が登録し直しそのものを拒むことになるため。裁定4・inventory §4.3）。
     */
    private AdministratorConditionCheck validateLocalAdministrators(List<String> errors, List<String> shortages) {
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS;
        int count;
        try {
            count = localDailyAdministrators().size();
        } catch (RuntimeException e) {
            log.error("[管理者] 日常の管理者の人数を照会できません: exceptionClass={}", e.getClass().getSimpleName());
            errors.add("日常の管理者の人数を確認できません");
            return AdministratorConditionCheck.unverifiable(condition, MIN_DAILY_ADMINISTRATORS);
        }
        return dailyResult(condition, count, errors, shortages);
    }

    private Set<String> localDailyAdministrators() {
        Set<String> administrators = normalizedNames(sysUserMapper.selectLocalDailyAdministratorUsernames(tenantId(), ADMIN_ROLE));
        administrators.removeAll(normalizedNames(oidcProperties.getBreakGlassUsernames()));
        administrators.remove(ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        return administrators;
    }

    /** 0名は設定の誤りとして常に止め、1名は人数の不足（初回の bootstrap の完了の後は起動を続ける）。 */
    private AdministratorConditionCheck dailyResult(AdministratorConditionCheck.Condition condition, int count, List<String> errors,
                                                    List<String> shortages) {
        boolean satisfied = count >= MIN_DAILY_ADMINISTRATORS;
        String message = "ログインできる有効な日常の管理者（緊急の口座とadminを除く）が" + MIN_DAILY_ADMINISTRATORS
                + "名以上必要です（break-glass incidentの起票1名・承認1名。現在" + count + "名）";
        if (count == 0) {
            errors.add(message);
        } else if (!satisfied) {
            shortages.add(message);
        }
        return AdministratorConditionCheck.evaluated(condition, count, MIN_DAILY_ADMINISTRATORS, satisfied);
    }

    private static Set<String> normalizedNames(java.util.Collection<String> names) {
        Set<String> result = new java.util.TreeSet<>();
        if (names != null) {
            names.stream().filter(StringUtils::hasText).map(name -> name.trim().toLowerCase(java.util.Locale.ROOT)).forEach(result::add);
        }
        return result;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId().trim() : "default";
    }

    /** LOCAL の方式で OIDC の metadata・client が設定に残っていないか（名前の検査は {@link LoginModePolicy}、ここは実効値）。 */
    private void validateNoOidcMetadata(List<String> errors) {
        if (StringUtils.hasText(oidcProperties.getIssuerUri()) || StringUtils.hasText(oidcProperties.getAuthorizationUri())
                || StringUtils.hasText(oidcProperties.getTokenUri()) || StringUtils.hasText(oidcProperties.getJwkSetUri())
                || StringUtils.hasText(oidcProperties.getUserInfoUri()) || StringUtils.hasText(oidcProperties.getClientId())
                || StringUtils.hasText(oidcProperties.getClientSecret())) {
            errors.add("ログインの方式が LOCAL の時は OIDC の provider metadata と client credential を設定しないでください");
        }
    }

    /**
     * bootstrapを無効にした起動で完全な検査が通った時点を、初回bootstrapの完了として記録する（冪等）。
     * 記録できなければ起動を拒否する。理由: 記録が無いままだと、本番稼働後のbootstrap再開（承認不要のbreak-glassに等しい）が
     * 承認ticketも監査も無く行えてしまい、しかも誰も気づけない。書込は初回だけで、以後の起動は1回の参照で済む。
     */
    private void markBootstrapCompleted() {
        if (bootstrapCompletionLatch == null) {
            throw new IllegalStateException("[bootstrap] 初回bootstrapの完了markerを記録できないため起動しません"
                    + "（ProductionBootstrapCompletionLatchが利用できません）");
        }
        try {
            bootstrapCompletionLatch.markCompletedIfAbsent();
        } catch (RuntimeException e) {
            log.error("[bootstrap] 初回bootstrapの完了marker（m_system_config: {}）を記録できないため起動を中止します",
                    ProductionBootstrapCompletionLatch.CONFIG_KEY, e);
            bootstrapCompletionLatch.recordCompletionFailure();
            throw new IllegalStateException("[bootstrap] 初回bootstrapの完了markerを記録できないため起動しません", e);
        }
    }

    /**
     * break-glass incidentを起票・承認できる管理者が居ることを検査する（完全な検査だけ）。
     * 「OIDCでログインできる」は {@code OidcLoginUserService} のDB側の照合条件（設定tenant・issuerの有効なOIDC providerに
     * 対するAPPROVEDの外部identity linkを持つ、有効な管理者）で判定する。IdP側のaccount状態やMFA assuranceは起動時に
     * 確認できないため見ない（必要条件の検査）。break-glass usernameはOIDC sessionが失効させられるため数えない。
     * 結果は管理者の継続性guardも使う（{@link #checkAdministratorConditions}）。
     */
    private AdministratorConditionCheck validateOidcAdministrators(List<String> errors, List<String> shortages) {
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS;
        String tenantId = trimmed(oidcProperties.getTenantId());
        String issuer = trimmed(oidcProperties.getIssuerUri());
        if (tenantId == null || issuer == null) {
            // tenant-id・issuer-uriの未設定は別の検査でエラーにしている
            return AdministratorConditionCheck.notEvaluated(condition, MIN_DAILY_ADMINISTRATORS);
        }
        if (identityProviderMapper == null || userExternalIdentityMapper == null) {
            errors.add("OIDCでログインできる管理者の人数を確認できません");
            return AdministratorConditionCheck.unverifiable(condition, MIN_DAILY_ADMINISTRATORS);
        }
        com.ses.entity.IdentityProvider provider = identityProviderMapper.selectEnabledByTenantAndIssuer(tenantId, issuer);
        if (provider == null || provider.getId() == null || !OIDC_PROVIDER_TYPE.equalsIgnoreCase(provider.getProviderType())) {
            errors.add("設定tenant・issuerの有効なOIDC providerが登録されていません（m_identity_provider）");
            return AdministratorConditionCheck.evaluated(condition, 0, MIN_DAILY_ADMINISTRATORS, false);
        }
        List<String> linked = userExternalIdentityMapper.selectApprovedActiveUsernamesByRole(
                tenantId, provider.getId(), ADMIN_ROLE);
        Set<String> administrators = new java.util.TreeSet<>();
        if (linked != null) {
            linked.stream().filter(StringUtils::hasText).map(String::trim).forEach(administrators::add);
        }
        administrators.removeAll(normalizedUsernames(oidcProperties.getBreakGlassUsernames()));
        administrators.remove(ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        return dailyResult(condition, administrators.size(), errors, shortages);
    }

    /** 空白以外の値を1つでも持つか（カンマの連続・末尾のカンマは空の値として束縛される）。 */
    private static boolean hasAcceptedValue(Set<String> values) {
        return values != null && values.stream().anyMatch(StringUtils::hasText);
    }

    /** 多要素を意味しない値が許可値に有れば起動を拒否する（大文字小文字と前後の空白を問わない。値は出さない）。 */
    private static void rejectNonMultiFactor(List<String> errors, Set<String> values, Set<String> refused, String variable) {
        if (values != null && values.stream().filter(StringUtils::hasText)
                .anyMatch(value -> refused.contains(value.trim().toLowerCase(java.util.Locale.ROOT)))) {
            errors.add("OIDCのMFA assurance claimの許可値（" + variable + "）に多要素を意味しない値を設定しないでください");
        }
    }

    private static String trimmed(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /**
     * ai.provider=gemini かつ ai.api-url が指定されている場合、
     * 本番起動時にallowlist（HTTPS/ホスト完全一致/443）へ適合するか検証する（送信時と同一規則でfail-closed）。
     */
    private void validateAiApiUrl(List<String> errors) {
        if (aiConfig == null) {
            return;
        }
        String apiUrl = aiConfig.getApiUrl();
        if ("openai-compatible".equalsIgnoreCase(aiConfig.getProvider())) {
            // #657 既定宛先を持たない。URL・許可ホスト・モデルが揃い、完全一致する場合だけ起動する。
            if (!StringUtils.hasText(apiUrl) || !StringUtils.hasText(aiConfig.getAllowedHost())
                    || !StringUtils.hasText(aiConfig.getModel())) {
                errors.add("ai.provider=openai-compatible では ai.api-url / ai.allowed-host / ai.model が必要です");
                return;
            }
            try {
                outboundUrlGuard.validateExactHostHttpsUrl(apiUrl.strip(), Set.of(aiConfig.getAllowedHost().strip()));
            } catch (OutboundUrlException e) {
                errors.add("ai.api-urlは ai.allowed-host と完全一致するHTTPSエンドポイントでなければなりません: " + e.getMessage());
            }
            return;
        }
        if (!"gemini".equalsIgnoreCase(aiConfig.getProvider())) {
            return;
        }
        if (!StringUtils.hasText(apiUrl)) {
            // 未指定なら既定のGeminiエンドポイントを使うため検証不要。
            return;
        }
        try {
            outboundUrlGuard.validateExactHostHttpsUrl(apiUrl, ALLOWED_AI_HOSTS);
        } catch (OutboundUrlException e) {
            errors.add("ai.api-urlは許可されたGeminiエンドポイントでなければなりません: " + e.getMessage());
        }
    }

    private void validateDefaultPermissionGroups(List<String> errors) {
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
        List<String> requiredGroupKeys = List.of("role-admin", "role-sales", "role-hr", "role-manager", "role-member");
        for (String groupKey : requiredGroupKeys) {
            Long count = permissionGroupMapper.selectCount(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.PermissionGroup>()
                    .eq(com.ses.entity.PermissionGroup::getTenantId, tenantId)
                    .eq(com.ses.entity.PermissionGroup::getGroupKey, groupKey)
                    .eq(com.ses.entity.PermissionGroup::getEnabled, 1));
            if (count == null || count == 0) {
                errors.add("設定tenant(" + tenantId + ")にdefault permission groupが存在しません: " + groupKey);
            }
        }
    }

    /**
     * NF07 W-5 の privacy deny 不変条件（production-bridge-phased-plan.md §3.1.3）。
     *
     * <p>設定tenantの有効なgroupのうち、全体baseline {@code '*'} の許可を持つもの（{@code privacy-admin} と、#1017 で
     * privacy.* を許可した {@code role-admin} 以外）は、
     * 全て {@code privacy.*} の拒否行を持たなければならない。1件でも欠ければ起動を止め、group keyだけを出す
     * （action行の内容や利用者は出さない）。{@code AuthorizationServiceImpl} は privacy の許可候補から {@code '*'} を
     * 外しているため欠けても privacy は開かないが、運用上の誤り（V191 の後に '*' を複製したgroup等）を早期に知らせる。
     * {@code privacy-admin}・{@code role-admin} の privacy の許可行の欠落・無効は起動を止めない（flag OFF なら使わないため）。
     * 照会できない場合は確認できないとして起動を止める（fail-closed）。
     */
    private void validatePrivacyDenyInvariant(List<String> errors) {
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
        List<String> missing;
        try {
            missing = permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny(tenantId);
        } catch (RuntimeException e) {
            log.error("[privacy] permission groupのprivacy deny不変条件を照会できません", e);
            errors.add("permission groupのprivacy deny不変条件を確認できません");
            return;
        }
        if (missing == null) {
            errors.add("permission groupのprivacy deny不変条件を確認できません");
            return;
        }
        if (!missing.isEmpty()) {
            errors.add("全体baseline('*')を持つpermission groupにprivacy.*の拒否行がありません（privacy-admin・role-admin以外は必須）: "
                    + String.join(",", new java.util.TreeSet<>(missing)));
        }
    }

    /**
     * MFAの鍵の検査。現行version（{@code MFA_CURRENT_KEY_VERSION}。既定 {@code v1}）の鍵は必須で、輪番の鍵（{@code MFA_KEYRING_V2}・
     * {@code MFA_KEYRING_V3}）は与えられたversionだけを検査する。空の値は「無い」と同じに扱う（placeholderの既定が空のため。
     * {@code MfaServiceImpl} も空の鍵を使わない）。
     */
    private void validateMfaKeyring(List<String> errors) {
        String version = StringUtils.hasText(mfaProperties.getCurrentKeyVersion())
                ? mfaProperties.getCurrentKeyVersion() : "v1";
        String currentKey = mfaProperties.getKeyring() == null ? null : mfaProperties.getKeyring().get(version);
        if ("v1".equals(version) && !StringUtils.hasText(currentKey)) {
            currentKey = mfaProperties.getEncryptionKey();
        }
        validateSecret(errors, currentKey, DEFAULT_MFA_KEY, "MFA current encryption key");
        if (mfaProperties.getKeyring() != null) {
            mfaProperties.getKeyring().forEach((keyVersion, key) -> {
                if (StringUtils.hasText(key) && (!StringUtils.hasText(keyVersion) || key.length() < 32)) {
                    errors.add("MFA keyringの各versionは32文字以上の鍵が必要です");
                }
            });
        }
    }

    /**
     * MFAの値の範囲（ENT-AUTH-D2 B8）。値の誤り（桁数0・無限に近い許容・回数の上限なし）で第二要素が形だけにならないよう、起動を拒否する。
     * 桁数は、画面と認証アプリの前提の6だけを認める。
     */
    private void validateMfaRanges(List<String> errors) {
        requireRange(errors, "MFA_DIGITS", mfaProperties.getDigits(), 6, 6);
        requireRange(errors, "MFA_PERIOD_SECONDS", mfaProperties.getPeriodSeconds(), 30, 60);
        requireRange(errors, "MFA_CLOCK_SKEW_STEPS", mfaProperties.getClockSkewSteps(), 0, 1);
        requireRange(errors, "MFA_RECOVERY_CODE_COUNT", mfaProperties.getRecoveryCodeCount(), 5, 20);
        requireRange(errors, "app.security.mfa.max-attempts", mfaProperties.getMaxAttempts(), 1, 10);
        requireRange(errors, "app.security.mfa.attempt-window-seconds", mfaProperties.getAttemptWindowSeconds(), 60, 3600);
        requireRange(errors, "app.security.mfa.lock-seconds", mfaProperties.getLockSeconds(), 300, 86400);
        // 1日に試せる回数は長い窓で決まる（短い窓の値の組合せに依らない。ENT-AUTH-E N9・B16）
        requireRange(errors, "app.security.mfa.long-window-max-attempts", mfaProperties.getLongWindowMaxAttempts(), 5, 50);
        if (mfaProperties.getMaxAttempts() > mfaProperties.getLongWindowMaxAttempts()) {
            errors.add("MFAの設定 app.security.mfa.max-attempts は long-window-max-attempts 以下にしてください");
        }
    }

    /** 節流と、口座の安全の記録の保存期間の範囲（緩めすぎて効かない・厳しすぎて全員が止まる値で起動しない。ENT-AUTH-E2 P3-11）。 */
    private void validateLoginProtectionRanges(List<String> errors) {
        if (loginThrottleProperties != null) {
            String prefix = "app.security.login-throttle.";
            requireRange(errors, prefix + "window-seconds", loginThrottleProperties.getWindowSeconds(), 60, 3600);
            requireRange(errors, prefix + "block-seconds", loginThrottleProperties.getBlockSeconds(), 60, 3600);
            requireRange(errors, prefix + "account-per-source", loginThrottleProperties.getAccountPerSource(), 5, 20);
            requireRange(errors, prefix + "per-source", loginThrottleProperties.getPerSource(), 50, 5000);
            requireRange(errors, prefix + "per-source-restricted", loginThrottleProperties.getPerSourceRestricted(), 10, 300);
            requireRange(errors, prefix + "known-source-days", loginThrottleProperties.getKnownSourceDays(), 1, 365);
        }
        if (accountRecordProperties != null) {
            requireRange(errors, "ACCOUNT_RECORD_RETENTION_DAYS", accountRecordProperties.getRetentionDays(),
                    AccountRecordProperties.MIN_RETENTION_DAYS, AccountRecordProperties.MAX_RETENTION_DAYS);
        }
    }

    private static void requireRange(List<String> errors, String name, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) {
            errors.add("設定 " + name + " は " + (minimum == maximum ? String.valueOf(minimum)
                    : minimum + "〜" + maximum) + " にしてください");
        }
    }

    /**
     * bootstrap中の代替検査。break-glass管理者（2件・MFA登録済み）の検査は省略するが、
     * <ul>
     *   <li>break-glass usernameは未設定であること（初期管理者のbootstrap loginがbreak-glass扱いになる衝突と、
     *       OIDCでMFAを登録する予定の管理者のsessionがincident未束縛として失効させられることを防ぐ。
     *       break-glass usernameはbootstrapを無効にする再起動で設定する）</li>
     *   <li>bootstrap用の初期管理者が、設定tenantの有効な管理者として存在すること</li>
     * </ul>
     * を要求する。
     */
    private void validateBootstrap(List<String> errors) {
        log.warn("[bootstrap] 期限付きbootstrap mode中のため、break-glass管理者の登録検査とOIDC管理者の人数検査を"
                + "省略します（期限: {}、再開ticket: {}）", productionBootstrapMode.getExpiresAt(),
                productionBootstrapMode.getReopenTicket() == null ? "なし（初回）" : productionBootstrapMode.getReopenTicket());
        if (!normalizedUsernames(oidcProperties.getBreakGlassUsernames()).isEmpty()) {
            errors.add("bootstrap中はbreak-glass usernameを設定しないでください（bootstrapを無効にする再起動で設定します）");
        }
        SysUser bootstrapUser = sysUserMapper.selectByUsername(ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        if (bootstrapUser == null || !ProductionBootstrapMode.BOOTSTRAP_USERNAME.equals(bootstrapUser.getUsername())
                || !ADMIN_ROLE.equals(bootstrapUser.getRole()) || !Integer.valueOf(1).equals(bootstrapUser.getStatus())) {
            errors.add("bootstrap用の初期管理者(" + ProductionBootstrapMode.BOOTSTRAP_USERNAME
                    + ")が有効な管理者として存在しません");
            return;
        }
        // local loginは設定tenantと違う利用者を照合の前に拒否する（CustomUserDetailsService）。bootstrapのloginは /login?error しか
        // 出さず原因を辿れないため、起動時に検出する（tenant-idの未設定は別の検査でエラーにしている）。
        String tenantId = trimmed(oidcProperties.getTenantId());
        if (tenantId != null && !tenantId.equals(trimmed(bootstrapUser.getTenantId()))) {
            errors.add("bootstrap用の初期管理者(" + ProductionBootstrapMode.BOOTSTRAP_USERNAME
                    + ")のtenant_idがOIDC_TENANT_IDと一致しません（一致しない利用者はbootstrapでもloginできません）");
        }
    }

    /**
     * break-glass管理者の検査（完全な検査だけ）。条件を満たすbreak-glass管理者の人数を返す（管理者の継続性guardも使う。
     * {@link #checkAdministratorConditions}）。満たすのは、ちょうど1件で、その口座が以下の検査を全て通る場合だけ。
     */
    private AdministratorConditionCheck validateBreakGlassUsers(List<String> errors, List<String> shortages) {
        AdministratorConditionCheck.Condition condition = AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS;
        Set<String> usernames = normalizedUsernames(oidcProperties.getBreakGlassUsernames());
        if (usernames.size() != BREAK_GLASS_ADMINISTRATORS) {
            errors.add("緊急の口座（break-glass管理者username）をちょうど1件設定してください");
            return AdministratorConditionCheck.evaluated(condition, 0, BREAK_GLASS_ADMINISTRATORS, false);
        }
        if (usernames.stream().anyMatch(ProductionBootstrapMode::namesBootstrapAccount)) {
            // admin は初回と再開の bootstrap だけの口座。緊急の口座にすると、admin の資格情報を失った時に緊急の入口と bootstrap の再開が
            // 同時に使えなくなる（裁定3）
            errors.add("緊急の口座（BREAK_GLASS_USERNAMES）には初期管理者adminと別の口座を設定してください");
            return AdministratorConditionCheck.evaluated(condition, 0, BREAK_GLASS_ADMINISTRATORS, false);
        }
        int valid = 0;
        String tenantId = StringUtils.hasText(oidcProperties.getTenantId())
                ? oidcProperties.getTenantId().trim() : "default";
        for (String username : usernames) {
            if (!BREAK_GLASS_USERNAME_CHARS.matcher(username).matches()) {
                errors.add("break-glass usernameはASCIIの英数字と「.」「_」「-」だけにしてください: " + username);
                continue;
            }
            SysUser user = sysUserMapper.selectByUsername(username);
            // selectByUsernameは大文字小文字を区別しないcollationで一致し、実行時のbreak-glass判定
            // （OidcSecurityProperties.isBreakGlassUsername）もASCIIの大文字小文字は区別しない（X3-2）。それでも設定値はDBのusernameとの
            // 完全一致を要求する（D1 review N-1）。validateOidcAdministratorsはDBの表記の集合からbreak-glass名を
            // 区別ありで除くため、表記違いの設定ではOIDCのlinkを持つbreak-glass口座（deploy-runbook §5.4のB）を数え、人数を多く見積もる。
            if (user == null || !username.equals(user.getUsername())
                    || !ADMIN_ROLE.equals(user.getRole()) || !Integer.valueOf(1).equals(user.getStatus())) {
                shortages.add("break-glass usernameは有効な管理者ユーザーのusername（大文字小文字も一致）でなければなりません: "
                        + username);
                continue;
            }
            if (userMfaMapper.countEnrolled(tenantId, user.getId()) != 1) {
                shortages.add("break-glass usernameはMFA enrollment完了済みでなければなりません: " + username);
                continue;
            }
            valid++;
        }
        return AdministratorConditionCheck.evaluated(condition, valid, BREAK_GLASS_ADMINISTRATORS,
                valid == BREAK_GLASS_ADMINISTRATORS);
    }

    private void validateOidcMetadata(List<String> errors) {
        if (!StringUtils.hasText(oidcProperties.getIssuerUri())
                || !StringUtils.hasText(oidcProperties.getAuthorizationUri())
                || !StringUtils.hasText(oidcProperties.getTokenUri())
                || !StringUtils.hasText(oidcProperties.getJwkSetUri())
                || !StringUtils.hasText(oidcProperties.getUserInfoUri())
                || !StringUtils.hasText(oidcProperties.getClientId())
                || !StringUtils.hasText(oidcProperties.getClientSecret())) {
            errors.add("OIDCの固定provider metadataとclient credentialを設定してください");
        }
        validateHttpsUri(errors, oidcProperties.getIssuerUri(), "issuer-uri");
        validateHttpsUri(errors, oidcProperties.getAuthorizationUri(), "authorization-uri");
        validateHttpsUri(errors, oidcProperties.getTokenUri(), "token-uri");
        validateHttpsUri(errors, oidcProperties.getJwkSetUri(), "jwk-set-uri");
        validateHttpsUri(errors, oidcProperties.getUserInfoUri(), "user-info-uri");
    }

    private void validateHttpsUri(List<String> errors, String value, String name) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !StringUtils.hasText(uri.getHost())
                    || uri.getUserInfo() != null) {
                errors.add("OIDC " + name + "はuserinfoを含まない有効なHTTPS URLでなければなりません");
            }
        } catch (URISyntaxException e) {
            errors.add("OIDC " + name + "はuserinfoを含まない有効なHTTPS URLでなければなりません");
        }
    }

    private Set<String> normalizedUsernames(Set<String> usernames) {
        Set<String> result = new LinkedHashSet<>();
        if (usernames != null) {
            usernames.stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .forEach(result::add);
        }
        return result;
    }

    private void validateSecret(List<String> errors, String value, String defaultValue, String name) {
        if (!StringUtils.hasText(value) || defaultValue.equals(value) || value.length() < 32) {
            errors.add(name + "を32文字以上の非開発用値へ変更してください");
        }
    }
}
