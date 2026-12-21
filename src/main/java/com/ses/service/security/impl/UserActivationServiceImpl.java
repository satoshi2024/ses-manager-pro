package com.ses.service.security.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PasswordPolicyValidator;
import com.ses.common.util.TotpUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.MyBatisPlusConfig;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.AuditLog;
import com.ses.entity.SysUser;
import com.ses.entity.UserActivation;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserActivationMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.AuthenticationMetrics.SecondFactorOperation;
import com.ses.service.security.LocalAccountPolicy;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaAttemptLimit;
import com.ses.service.security.MfaAttemptService;
import com.ses.service.security.MfaEnrollmentOrigin;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSetupMaterial;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** {@link UserActivationService} の実装。lock の順は常に「利用者行 → コードの行」。 */
@Slf4j
@Service
public class UserActivationServiceImpl implements UserActivationService {

    static final String SESSION_REVOKE_REASON = "ACTIVATION_COMPLETED";
    private static final String AUDIT_METHOD = "ACTIVATION";
    private static final String AUDIT_URI = "/api/users/activation";
    private static final int EXPIRE_BATCH = 200;

    private final UserActivationMapper activationMapper;
    private final SysUserMapper sysUserMapper;
    private final LocalAccountPolicy localAccountPolicy;
    private final MfaService mfaService;
    private final MfaAttemptService mfaAttemptService;
    private final PasswordEncoder passwordEncoder;
    private final PersistentSessionService persistentSessionService;
    private final AccountLockService accountLockService;
    private final SecurityNotifier securityNotifier;
    private final AuthenticationMetrics authenticationMetrics;
    private final LoginThrottle loginThrottle;
    private final AccountSecurityEventMapper eventMapper;
    private final AuditLogService auditLogService;
    private final OidcSecurityProperties oidcProperties;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;
    private final MfaKeyMaterial keyMaterial;

    public UserActivationServiceImpl(UserActivationMapper activationMapper, SysUserMapper sysUserMapper,
                                     LocalAccountPolicy localAccountPolicy, MfaService mfaService,
                                     MfaAttemptService mfaAttemptService, PasswordEncoder passwordEncoder,
                                     PersistentSessionService persistentSessionService,
                                     AccountLockService accountLockService, SecurityNotifier securityNotifier,
                                     AuthenticationMetrics authenticationMetrics, LoginThrottle loginThrottle,
                                     AccountSecurityEventMapper eventMapper,
                                     AuditLogService auditLogService,
                                     OidcSecurityProperties oidcProperties,
                                     MfaSecurityProperties mfaProperties, PlatformTransactionManager transactionManager,
                                     Clock clock) {
        this.activationMapper = activationMapper;
        this.sysUserMapper = sysUserMapper;
        this.localAccountPolicy = localAccountPolicy;
        this.mfaService = mfaService;
        this.mfaAttemptService = mfaAttemptService;
        this.passwordEncoder = passwordEncoder;
        this.persistentSessionService = persistentSessionService;
        this.accountLockService = accountLockService;
        this.securityNotifier = securityNotifier;
        this.authenticationMetrics = authenticationMetrics;
        this.loginThrottle = loginThrottle;
        this.eventMapper = eventMapper;
        this.auditLogService = auditLogService;
        this.oidcProperties = oidcProperties;
        this.transactionManager = transactionManager;
        this.clock = clock;
        this.keyMaterial = new MfaKeyMaterial(mfaProperties);
    }

    /** 本番初回の bootstrap。未配線（単体の生成）なら、初回の bootstrap の間として扱わない。 */
    private ProductionBootstrapMode bootstrapMode;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBootstrapMode(ProductionBootstrapMode bootstrapMode) {
        this.bootstrapMode = bootstrapMode;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Issued issue(Long operatorId, String operatorName, Long userId, UserActivationPurpose purpose, boolean bootstrap) {
        // 緊急の口座の登録し直しは、コードだけでパスワードと認証アプリの両方を替えられる。二人の確認の経路（issueBreakGlassReset）の外では
        // 出さない（ENT-BREAKGLASS-UI B2）
        if (purpose == UserActivationPurpose.BREAK_GLASS_RESET) {
            throw BusinessException.of(409, "error.activation.breakGlassRequiresApproval");
        }
        SysUser user = lockUser(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        if (!localAccountPolicy.isManaged(user)) {
            throw BusinessException.of(409, "error.activation.notLocalUser");
        }
        boolean enrolled = mfaService.isConfigured(userId);
        // 設定済みの人に初めての設定のコードを出すと、コードだけでパスワードと認証アプリの両方を替えられる。再設定のコードは、残っている
        // もう一方（認証アプリか今のパスワード）を求める
        if (purpose == UserActivationPurpose.INITIAL && enrolled) {
            throw BusinessException.of(409, "error.activation.alreadyEnrolled");
        }
        return insertCode(operatorId, operatorName, user, purpose, bootstrap);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Issued issueBreakGlassReset(Long operatorId, String operatorName, Long userId) {
        SysUser user = lockUser(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        if (!localAccountPolicy.isBreakGlassResettable(user)) {
            throw BusinessException.of(409, "error.breakGlassReset.notTarget");
        }
        return insertCode(operatorId, operatorName, user, UserActivationPurpose.BREAK_GLASS_RESET, false);
    }

    private Issued insertCode(Long operatorId, String operatorName, SysUser user, UserActivationPurpose purpose, boolean bootstrap) {
        Long userId = user.getId();
        LocalDateTime now = now();
        boolean reissued = closeActive(user, purpose, "REISSUED", operatorId, now);
        String code = TotpUtil.generateActivationCode();
        UserActivation activation = new UserActivation();
        activation.setTenantId(tenantId());
        activation.setUserId(userId);
        activation.setPurpose(purpose.name());
        activation.setActivePurpose(purpose.name());
        activation.setHashKeyVersion(keyMaterial.currentKeyVersion());
        activation.setCodeHash(keyMaterial.activationCodeHash(keyMaterial.currentKeyVersion(), tenantId(), normalize(code)));
        activation.setIssuedBy(operatorId);
        activation.setBootstrap(bootstrap ? 1 : 0);
        activation.setIssuedAt(now);
        activation.setExpiresAt(now.plus(purpose.lifetime()));
        try {
            activationMapper.insert(activation);
        } catch (DuplicateKeyException concurrent) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        audit(reissued ? "ACCOUNT_ACTIVATION_REISSUED" : "ACCOUNT_ACTIVATION_ISSUED", operatorId, operatorName, user, purpose, null, now);
        return new Issued(code, purpose, activation.getExpiresAt());
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean revoke(Long operatorId, String operatorName, Long userId, UserActivationPurpose purpose) {
        SysUser user = lockUser(userId);
        if (user == null) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        LocalDateTime now = now();
        if (!closeActive(user, purpose, "REVOKED", operatorId, now)) {
            return false;
        }
        audit("ACCOUNT_ACTIVATION_REVOKED", operatorId, operatorName, user, purpose, null, now);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void revokeAll(Long operatorId, String operatorName, Long userId, String reason) {
        LocalDateTime now = now();
        for (UserActivation active : activationMapper.selectActive(tenantId(), userId)) {
            if (activationMapper.close(active.getId(), "REVOKED", operatorId, now) == 1) {
                SysUser user = new SysUser();
                user.setId(userId);
                audit("ACCOUNT_ACTIVATION_REVOKED", operatorId, operatorName, user,
                        UserActivationPurpose.valueOf(active.getPurpose()), reason, now);
            }
        }
    }

    @Override
    public List<Summary> active(Long userId) {
        LocalDateTime now = now();
        return activationMapper.selectActive(tenantId(), userId).stream().filter(row -> row.getExpiresAt().isAfter(now))
                .map(row -> new Summary(UserActivationPurpose.valueOf(row.getPurpose()), row.getIssuedBy(), row.getIssuedAt(),
                        row.getExpiresAt())).toList();
    }

    @Override
    public boolean exists(String code) {
        return find(code) != null;
    }

    @Override
    public State inspect(String code) {
        UserActivation activation = findUsable(code);
        SysUser user = sysUserMapper.selectByIdAndTenant(activation.getUserId(), tenantId());
        requireUsableUser(user, activation);
        return state(activation, user.getUsername(), mfaService.isConfigured(activation.getUserId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public MfaSetupMaterial prepareAuthenticator(String code) {
        UserActivation found = findUsable(code);
        SysUser user = lockUser(found.getUserId());
        UserActivation activation = requireUsable(activationMapper.selectByIdForUpdate(found.getId()));
        requireUsableUser(user, activation);
        if (!state(activation, null, mfaService.isConfigured(user.getId())).needsEnrollment()) {
            throw invalid();
        }
        MfaSetupMaterial material = mfaService.newSetupMaterial(user.getId());
        if (activationMapper.savePending(activation.getId(), material.encrypted(), material.keyVersion(), now()) != 1) {
            throw invalid();
        }
        return material;
    }

    /**
     * 本人が持つもう一方（今のパスワードか認証アプリ）の照合の試行は、主の transaction の前に払う（利用者行を lock したまま別の
     * transaction で払うと、外部 key の lock で自分を待つ）。照合が済んだら、その後の入力の誤り（前と同じパスワード等）では払った分を戻す。
     */
    @Override
    public List<String> complete(String code, String currentPassword, String newPassword, String confirmationCode,
                                 HttpServletRequest request) {
        UserActivation found = findUsable(code);
        State expected = state(found, null, mfaService.isConfigured(found.getUserId()));
        if (expected.needsNewPassword()) {
            SysUser user = sysUserMapper.selectByIdAndTenant(found.getUserId(), tenantId());
            requireUsableUser(user, found);
            PasswordPolicyValidator.validateLocal(newPassword, user.getUsername());
        }
        boolean guarded = expected.needsConfirmationCode() || expected.needsCurrentPassword();
        MfaAttemptLimit limit = guarded ? mfaAttemptService.reserve(found.getUserId(), request) : null;
        AtomicBoolean proved = new AtomicBoolean();
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            List<String> recoveryCodes = template.execute(status -> completeLocked(found.getId(), found.getUserId(),
                    currentPassword, newPassword, confirmationCode, expected, proved));
            afterwards(() -> mfaAttemptService.release(found.getUserId()));
            return recoveryCodes;
        } catch (InvalidProofException e) {
            mfaAttemptService.recordFailure(found.getUserId(), request);
            notifyLimit(found.getUserId(), limit);
            if (expected.needsConfirmationCode()) {
                // 設定コードを持つ者が確認コードを推測した場合も、本人の履歴で気づけるようにする（#888）
                recordConfirmationCodeFailure(found.getUserId());
            }
            throw expected.needsConfirmationCode() ? BusinessException.of(401, "error.mfa.invalidCode")
                    : BusinessException.of("error.password.currentInvalid");
        } catch (BusinessException e) {
            // 登録時の確認コードの誤り（enrollFromActivation）。試行回数の数え方は変えず、履歴の行だけ残す
            if ("error.mfa.invalidCode".equals(e.getMessageKey())) {
                recordConfirmationCodeFailure(found.getUserId());
            }
            throw e;
        } finally {
            if (guarded && proved.get()) {
                afterwards(() -> mfaAttemptService.recordSuccess(found.getUserId(), request));
            }
        }
    }

    /** 設定が済んだ後の後始末。失敗しても、1回しか出せない回復コードを失わせない。 */
    private static void afterwards(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("[設定コード] 確認の回数を戻せません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    /** 確認コードの誤りを本人の「最近のログイン」に残す監査（応答は変えない best-effort。#888）。 */
    private void recordConfirmationCodeFailure(Long userId) {
        // 利用者検索も含めてbest-effortにする。検索の例外で401の応答を500に変えない。
        try {
            SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId());
            if (user != null) {
                auditLogService.record(user.getUsername(), "AUTH", AUDIT_URI, 401, "MFA_CONFIRMATION_CODE_FAILED", false);
            }
        } catch (RuntimeException e) {
            log.warn("[設定コード] 確認コードの誤りを履歴に残せません: exceptionClass={}",
                    e.getClass().getSimpleName());
        }
    }

    private void notifyLimit(Long userId, MfaAttemptLimit limit) {
        authenticationMetrics.secondFactorFailed(SecondFactorOperation.VERIFY);
        if (limit != null) {
            authenticationMetrics.locked(AuthenticationMetrics.LockKind.SECOND_FACTOR);
        }
        if (limit != null && limit.stopped()) {
            securityNotifier.secondFactorStopped(userId, limit.until());
        } else if (limit != null) {
            securityNotifier.secondFactorLocked(userId, limit.until());
        }
    }

    private List<String> completeLocked(Long activationId, Long userId, String currentPassword, String newPassword,
                                        String confirmationCode, State expected, AtomicBoolean proved) {
        SysUser user = lockUser(userId);
        UserActivation activation = requireUsable(activationMapper.selectByIdForUpdate(activationId));
        requireUsableUser(user, activation);
        State state = state(activation, null, mfaService.isConfigured(userId));
        if (!state.equals(expected)) {
            // 払った試行の種類（登録の有無）が変わった。始めからやり直させる
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 本人が持つもう一方の照合を先に行う。前のパスワードと同じかの答えを、照合の前に返さない
        if (state.needsCurrentPassword() && (currentPassword == null
                || !passwordEncoder.matches(currentPassword, user.getPassword()))
                || state.needsConfirmationCode() && !mfaService.verifyTotp(userId, confirmationCode)) {
            throw new InvalidProofException();
        }
        proved.set(true);
        if (state.needsNewPassword()) {
            PasswordPolicyValidator.validateLocal(newPassword, user.getUsername());
            if (passwordEncoder.matches(newPassword, user.getPassword())) {
                throw BusinessException.of("error.password.sameAsCurrent");
            }
        }
        LocalDateTime now = now();
        List<String> recoveryCodes = List.of();
        if (state.needsEnrollment()) {
            if (!StringUtils.hasText(activation.getPendingTotpSecret()) || activation.getPendingCreatedAt() == null
                    || !activation.getPendingCreatedAt().plus(MfaService.SETUP_LIFETIME).isAfter(now)) {
                throw BusinessException.of("error.mfa.setupExpired");
            }
            recoveryCodes = mfaService.enrollFromActivation(userId, activation.getPendingTotpSecret(), confirmationCode,
                    state.purpose() == UserActivationPurpose.INITIAL ? MfaEnrollmentOrigin.INITIAL : MfaEnrollmentOrigin.ADMIN_RESET);
        }
        // 認証アプリの確認まで成功して初めてコードを消費する。以降の失敗は、パスワード・認証アプリの切替えと一緒に取り消される
        if (activationMapper.close(activation.getId(), "CONSUMED", null, now) != 1) {
            throw invalid();
        }
        if (state.needsNewPassword()) {
            // password・初回変更要求だけを書く列限定の更新（認可列ではないため epoch は進めない）
            sysUserMapper.update(null, new UpdateWrapper<SysUser>().eq("id", userId)
                    .set("password", passwordEncoder.encode(newPassword)).set("password_change_required", 0));
        }
        accountLockService.release(userId);
        loginThrottle.forgetTrust(userId);
        persistentSessionService.revokeAllForUser(userId, SESSION_REVOKE_REASON);
        audit("ACCOUNT_ACTIVATION_USED", userId, user.getUsername(), user, state.purpose(), null, now);
        // 残っている他の目的のコードも終える（もう一方の要素を替えるコードを、替えた後に残さない。ENT-AUTH-E2 P2-6）
        revokeAll(userId, user.getUsername(), userId, "ACTIVATION_COMPLETED");
        // 冷却は、発行からではなく使用から数える（発行から25時間待って使えば過ぎる、としない。ENT-AUTH-E2 P2-4）。操作者は発行した管理者。
        // 免除するのは、初回の bootstrap の間に発行し、初回の bootstrap の間に使った時だけ（終わった後に使えば冷却する。E3 P3-1）
        eventMapper.insert(tenantId(), userId, AccountSecurityEventType.ACTIVATION_COMPLETED.name(), activation.getIssuedBy(), null,
                Integer.valueOf(1).equals(activation.getBootstrap()) && isInitialBootstrap() ? 1 : 0, now);
        securityNotifier.activationCompleted(userId, now);
        if (StatusConstants.ROLE_ADMIN.equals(user.getRole())) {
            securityNotifier.administratorAccountChanged(userId, AccountSecurityEventType.ACTIVATION_COMPLETED, now);
        }
        return recoveryCodes;
    }

    @Override
    public Integer expireDue() {
        int expired = 0;
        for (UserActivation due : activationMapper.selectExpired(tenantId(), now(), EXPIRE_BATCH)) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            expired += Boolean.TRUE.equals(template.execute(status -> {
                SysUser user = lockUser(due.getUserId());
                LocalDateTime now = now();
                if (activationMapper.close(due.getId(), "EXPIRED", null, now) != 1) {
                    return false;
                }
                SysUser target = user;
                if (target == null) {
                    target = new SysUser();
                    target.setId(due.getUserId());
                }
                audit("ACCOUNT_ACTIVATION_EXPIRED", null, null, target, UserActivationPurpose.valueOf(due.getPurpose()), null, now);
                return true;
            })) ? 1 : 0;
        }
        return expired;
    }

    /** 初回の bootstrap の間か（完了した bootstrap の再開は含まない）。 */
    private boolean isInitialBootstrap() {
        return bootstrapMode != null && bootstrapMode.isActive() && bootstrapMode.getReopenTicket() == null;
    }

    private boolean closeActive(SysUser user, UserActivationPurpose purpose, String reason, Long operatorId, LocalDateTime now) {
        boolean closed = false;
        for (UserActivation active : activationMapper.selectActive(tenantId(), user.getId())) {
            if (purpose.name().equals(active.getPurpose())) {
                closed |= activationMapper.close(active.getId(), reason, operatorId, now) == 1;
            }
        }
        return closed;
    }

    private static State state(UserActivation activation, String username, boolean enrolled) {
        UserActivationPurpose purpose = UserActivationPurpose.valueOf(activation.getPurpose());
        return switch (purpose) {
            case INITIAL -> new State(purpose, username, false, true, true, false, activation.getExpiresAt());
            // 認証アプリを登録済みの人は、その確認も求める。未登録の人は同じ画面で登録する（パスワードだけで登録する道を残さない）
            case PASSWORD_RESET -> new State(purpose, username, false, true, !enrolled, enrolled, activation.getExpiresAt());
            case MFA_RESET -> new State(purpose, username, true, false, true, false, activation.getExpiresAt());
            // 緊急の口座の登録し直し: 端末を失った人も、新しい保持者も、パスワードと認証アプリの両方を設定する（今の要素の確認は求めない。
            // 二人の確認がその代わり。今の登録とパスワードは使い終えるまで残り、緊急の口座が使えない間を作らない）
            case BREAK_GLASS_RESET -> new State(purpose, username, false, true, true, false, activation.getExpiresAt());
        };
    }

    private UserActivation findUsable(String code) {
        UserActivation found = find(code);
        if (found == null) {
            throw invalid();
        }
        return found;
    }

    /**
     * 今使えるコードの行（無ければ null）。見つかった版で止めず、鍵の全ての版を必ず引いてから判定する。コードが有るか無いかで照会の
     * 回数を変えないため（MFA の鍵の版が複数ある間も。ENT-BREAKGLASS-UI の独立 review（6f7cab34）P3-2）。
     */
    private UserActivation find(String code) {
        String normalized = normalize(code);
        if (normalized.length() < 16 || normalized.length() > 64) {
            return null;
        }
        UserActivation found = null;
        for (String version : keyMaterial.keyVersions()) {
            UserActivation row = activationMapper.selectByCodeHash(tenantId(),
                    keyMaterial.activationCodeHash(version, tenantId(), normalized));
            if (found == null && row != null) {
                found = row;
            }
        }
        return found != null && usable(found) ? found : null;
    }

    /**
     * 今使えるコードの行か。この構成で受け付けない目的のコード（シングルサインオンの方式の一般の目的）は、終わったコードと同じに扱う
     * （照会の回数・応答・節流の数え方を、存在しないコード・終わったコードと変えない。ENT-BREAKGLASS-UI の OIDC の登録し直し）。
     * この判定は DB を引かない。
     */
    private boolean usable(UserActivation activation) {
        return activation != null && activation.getActivePurpose() != null && activation.getExpiresAt().isAfter(now())
                && localAccountPolicy.acceptsActivationPurpose(purposeOf(activation));
    }

    private static UserActivationPurpose purposeOf(UserActivation activation) {
        try {
            return activation.getPurpose() == null ? null : UserActivationPurpose.valueOf(activation.getPurpose());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private UserActivation requireUsable(UserActivation activation) {
        if (!usable(activation)) {
            throw invalid();
        }
        return activation;
    }

    /**
     * 停止中・削除済み・別 tenant・設定コードで管理しなくなった利用者のコードは使えない。設定済みになった人の初期設定も使えない。
     * 緊急の口座の登録し直しのコードは、その口座が今も緊急の口座（有効な管理者）の時だけ使え、他の目的のコードは緊急の口座では使えない。
     */
    private void requireUsableUser(SysUser user, UserActivation activation) {
        boolean breakGlassReset = UserActivationPurpose.BREAK_GLASS_RESET.name().equals(activation.getPurpose());
        if (user == null || !Integer.valueOf(1).equals(user.getStatus()) || !tenantId().equals(user.getTenantId())
                || (breakGlassReset ? !localAccountPolicy.isBreakGlassResettable(user) : !localAccountPolicy.isManaged(user))
                || UserActivationPurpose.INITIAL.name().equals(activation.getPurpose()) && mfaService.isConfigured(user.getId())) {
            throw invalid();
        }
    }

    private SysUser lockUser(Long userId) {
        SysUser user = userId == null ? null : sysUserMapper.selectByIdForUpdate(userId);
        return user != null && tenantId().equals(user.getTenantId()) ? user : null;
    }

    private void audit(String applicationCode, Long actorId, String actorName, SysUser target, UserActivationPurpose purpose,
                       String reason, LocalDateTime now) {
        AuditLog entry = new AuditLog();
        entry.setUsername(actorName == null ? "SYSTEM" : actorName);
        entry.setMethod(AUDIT_METHOD);
        entry.setUri(AUDIT_URI);
        entry.setStatus(200);
        entry.setApplicationCode(applicationCode);
        entry.setSuccessFlag(true);
        entry.setReferenceType("SYS_USER");
        entry.setReferenceId(target.getId());
        entry.setActorType(actorId == null ? ActorType.SYSTEM.name() : ActorType.HUMAN.name());
        entry.setConfirmationSource(actorId == null ? ConfirmationSource.SCHEDULER_POLL.name() : ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(actorId);
        entry.setAfterState("{\"purpose\":\"" + purpose.name() + "\"" + (reason == null ? "" : ",\"cause\":\"" + reason + "\"") + "}");
        entry.setCorrelationId(UUID.randomUUID().toString());
        entry.setCreatedAt(MyBatisPlusConfig.AutoFillMetaObjectHandler.rowTimestamp(clock));
        auditLogService.recordDomainEventRequired(entry);
    }

    private static BusinessException invalid() {
        return BusinessException.of(404, INVALID_CODE);
    }

    /** 空白・ハイフンを除き大文字で比べる。 */
    private static String normalize(String code) {
        return code == null ? "" : code.replaceAll("[\\s\\u3000-]", "").toUpperCase(Locale.ROOT);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    private static final class InvalidProofException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
