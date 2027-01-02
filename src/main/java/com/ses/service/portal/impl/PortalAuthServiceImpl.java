package com.ses.service.portal.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.PasswordPolicyValidator;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.PortalSecurityProperties;
import com.ses.dto.portal.PortalAcceptInvitationRequest;
import com.ses.dto.portal.PortalLoginRequest;
import com.ses.dto.portal.PortalLoginResponse;
import com.ses.dto.portal.PortalMfaCompleteDto;
import com.ses.dto.portal.PortalMfaSetupDto;
import com.ses.entity.PortalInvitation;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalTermsConsent;
import com.ses.entity.PortalUser;
import com.ses.mapper.PortalInvitationMapper;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalTermsConsentMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalAuthService;
import com.ses.service.portal.PortalMfaService;
import com.ses.service.portal.PortalPasswordResetService;
import com.ses.service.portal.PortalSessionService;
import com.ses.service.portal.PortalTermsService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * portal認証実装。招待tokenの一回性はDB CAS（WHERE used_at IS NULL）で保証する（design §6.3）。
 * パスワードはBCrypt（portalは外部公開のためprofile切替encoderに依存しない）。
 */
@Slf4j
@Service
public class PortalAuthServiceImpl implements PortalAuthService {

    private static final BCryptPasswordEncoder PASSWORD_ENCODER = new BCryptPasswordEncoder();
    /** 照合できるhashが無いときに照合する相手。登録の有無が応答時間に出ないようにする（どのパスワードでも受理しない）。 */
    private static final String DUMMY_PASSWORD_HASH = PASSWORD_ENCODER.encode(java.util.UUID.randomUUID().toString());
    /** MFA設定完了までの短命ticket cookie（login MFA_SETUP時に発行。S13-P1-02） */
    static final String MFA_SETUP_COOKIE = "PORTAL_MFA_SETUP";
    private static final long MFA_SETUP_TICKET_TTL_MILLIS = 10 * 60_000L;
    /** 組織管理者としての招待（t_portal_invitation.role）。 */
    private static final String INVITE_ROLE_ADMIN = "ADMIN";

    private final PortalUserMapper userMapper;
    private final PortalOrganizationMapper organizationMapper;
    private final PortalInvitationMapper invitationMapper;
    private final PortalTermsConsentMapper termsConsentMapper;
    private final com.ses.mapper.PortalUserPermissionMapper portalUserPermissionMapper;
    private final PortalMfaService mfaService;
    private final PortalSessionService sessionService;
    private final SystemConfigService systemConfigService;
    private final PortalMfaAttemptGuard mfaAttemptGuard;
    private final PortalSecurityProperties portalSecurityProperties;
    private final ClientIpResolver clientIpResolver;
    private final com.ses.mapper.PortalPasswordResetMapper passwordResetMapper;
    private final PortalPasswordResetService passwordResetService;
    private final PortalTermsService termsService;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public PortalAuthServiceImpl(
            PortalUserMapper userMapper,
            PortalOrganizationMapper organizationMapper,
            PortalInvitationMapper invitationMapper,
            PortalTermsConsentMapper termsConsentMapper,
            com.ses.mapper.PortalUserPermissionMapper portalUserPermissionMapper,
            PortalMfaService mfaService,
            PortalSessionService sessionService,
            SystemConfigService systemConfigService,
            PortalMfaAttemptGuard mfaAttemptGuard,
            PortalSecurityProperties portalSecurityProperties,
            ClientIpResolver clientIpResolver,
            com.ses.mapper.PortalPasswordResetMapper passwordResetMapper,
            PortalPasswordResetService passwordResetService,
            PortalTermsService termsService,
            Clock clock) {
        this.userMapper = userMapper;
        this.organizationMapper = organizationMapper;
        this.invitationMapper = invitationMapper;
        this.termsConsentMapper = termsConsentMapper;
        this.portalUserPermissionMapper = portalUserPermissionMapper;
        this.mfaService = mfaService;
        this.sessionService = sessionService;
        this.systemConfigService = systemConfigService;
        this.mfaAttemptGuard = mfaAttemptGuard;
        this.portalSecurityProperties = portalSecurityProperties;
        this.clientIpResolver = clientIpResolver;
        this.passwordResetMapper = passwordResetMapper;
        this.passwordResetService = passwordResetService;
        this.termsService = termsService;
        this.clock = clock;
    }

    public PortalAuthServiceImpl(
            PortalUserMapper userMapper,
            PortalOrganizationMapper organizationMapper,
            PortalInvitationMapper invitationMapper,
            PortalTermsConsentMapper termsConsentMapper,
            PortalMfaService mfaService,
            PortalSessionService sessionService,
            SystemConfigService systemConfigService,
            PortalMfaAttemptGuard mfaAttemptGuard,
            PortalSecurityProperties portalSecurityProperties,
            ClientIpResolver clientIpResolver,
            Clock clock) {
        this(userMapper, organizationMapper, invitationMapper, termsConsentMapper, null,
                mfaService, sessionService, systemConfigService, mfaAttemptGuard,
                portalSecurityProperties, clientIpResolver, null, null, null, clock);
    }

    /** setup ticket hash → (userId, expiresAtEpochMs)。単一インスタンス運用向けインメモリ。 */
    private final Map<String, MfaSetupTicket> setupTickets = new ConcurrentHashMap<>();
    /** email → login失敗ガード（単一インスタンス。S13-XFF-01） */
    private final Map<String, LoginFailureGuard> loginFailureGuards = new ConcurrentHashMap<>();
    /** 再設定リンクの再送間隔ガード（email hash → 最終発行epoch ms。単一インスタンス。#1202） */
    private final Map<String, Long> passwordResetLastSentAt = new ConcurrentHashMap<>();
    private static final long PASSWORD_RESET_RESEND_INTERVAL_MILLIS = 60_000L;

    @Value("${app.security.require-https:false}")
    private boolean requireHttps;

    private record MfaSetupTicket(long userId, long expiresAtEpochMs) {
    }

    private record LoginFailureGuard(int failedCount, long lockedUntilEpochMs) {
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalLoginResponse login(PortalLoginRequest request, HttpServletRequest httpRequest,
                                     HttpServletResponse httpResponse) {
        String email = normalizeEmail(request.getEmail());
        assertLoginNotLocked(email);
        PortalUser user = userMapper.selectByEmail(email);
        boolean hasPassword = user != null && StringUtils.hasText(user.getPasswordHash());
        boolean passwordMatched = PASSWORD_ENCODER.matches(request.getPassword(),
                hasPassword ? user.getPasswordHash() : DUMMY_PASSWORD_HASH);
        if (!hasPassword || !passwordMatched) {
            recordLoginFailure(email);
            throw BusinessException.of(401, "error.portal.login.invalid");
        }
        // 失敗回数はコードまで合ったあとに消す。ここで消すと、パスワードを知る者がコードを試すたびに0へ戻る。
        if (!"ACTIVE".equals(user.getStatus())) {
            throw BusinessException.of(403, "error.portal.user.suspended");
        }
        PortalOrganization org = organizationMapper.selectById(user.getPortalOrgId());
        if (org == null || !"ACTIVE".equals(org.getStatus())) {
            throw BusinessException.of(403, "error.portal.org.suspended");
        }
        if (user.getMfaEnabledAt() == null) {
            PortalMfaSetupDto setup = mfaService.setup(user.getId());
            issueMfaSetupTicket(user.getId(), httpResponse);
            return PortalLoginResponse.builder().status("MFA_SETUP").mfaSetup(setup).build();
        }
        if (!StringUtils.hasText(request.getMfaCode())) {
            return PortalLoginResponse.builder().status("MFA_REQUIRED").build();
        }
        if (!mfaAttemptGuard.tryReserve(user.getId())) {
            throw BusinessException.of(429, "error.portal.login.locked");
        }
        if (!mfaService.verify(user.getId(), request.getMfaCode())) {
            throw BusinessException.of(401, "error.portal.mfa.invalidCode");
        }
        mfaAttemptGuard.recordSuccess(user.getId());
        clearLoginFailures(email);
        userMapper.updateLastLogin(user.getId(), LocalDateTime.now(clock));
        sessionService.issue(httpRequest, httpResponse, user.getId());
        return PortalLoginResponse.builder().status("OK")
                .termsPending(termsPending(user.getId()))
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalMfaCompleteDto completeMfa(String email, String code,
                                            HttpServletRequest httpRequest,
                                            HttpServletResponse httpResponse) {
        // ログインで発行した設定用ticketだけを受け付ける。メールアドレスとパスワードでは判定を返さない（ログインのロックを
        // 通らずにパスワードを確かめる経路になるため）。登録の有無も区別せず、全て同じ応答にする。
        // 送信元IPごとの制限はPortalRateLimitFilterで掛ける。
        Long ticketUserId = resolveMfaSetupTicket(httpRequest);
        PortalUser user = ticketUserId == null ? null : userMapper.selectById(ticketUserId);
        if (user == null || !user.getEmail().equalsIgnoreCase(normalizeEmail(email))) {
            throw BusinessException.of(401, "error.portal.mfa.setupAuthRequired");
        }
        if (user.getMfaEnabledAt() != null) {
            throw BusinessException.of(409, "error.portal.mfa.alreadyEnabled");
        }
        if (!mfaAttemptGuard.tryReserve(user.getId())) {
            throw BusinessException.of(429, "error.portal.mfa.rateLimited");
        }
        PortalMfaCompleteDto completed = mfaService.enable(user.getId(), code);
        mfaAttemptGuard.recordSuccess(user.getId());
        clearLoginFailures(normalizeEmail(user.getEmail()));
        consumeMfaSetupTicket(httpRequest, httpResponse, user.getId());
        userMapper.updateLastLogin(user.getId(), LocalDateTime.now(clock));
        sessionService.issue(httpRequest, httpResponse, user.getId());
        return completed;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void acceptInvitation(PortalAcceptInvitationRequest request, HttpServletRequest httpRequest) {
        // 社内アカウントと同じポリシー（8文字以上・英字と数字・BCryptの72バイト以内）を
        // 招待を消費する前に検査する（#462。弱いパスワードで招待を使い切らない）。
        PasswordPolicyValidator.validate(request.getPassword());
        String tokenHash = SecurityHashUtil.sha256(request.getToken());
        PortalInvitation invitation = invitationMapper.selectByTokenHash(tokenHash);
        if (invitation == null) {
            throw BusinessException.of(404, "error.portal.invite.invalid");
        }
        // 4条件すべてを検証（design §6.1: used_at IS NULLだけでは有効と判定しない）
        if (invitation.getUsedAt() != null) {
            throw BusinessException.of(409, "error.portal.invite.used");
        }
        if (invitation.getCancelledAt() != null) {
            throw BusinessException.of(409, "error.portal.invite.cancelled");
        }
        if (invitation.getExpiresAt() == null || !invitation.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            throw BusinessException.of(400, "error.portal.invite.expired");
        }
        if (!invitation.getEmail().equalsIgnoreCase(normalizeEmail(request.getEmail()))) {
            throw BusinessException.of(400, "error.portal.invite.emailMismatch");
        }
        // 招待は権限へ固定する（G3、field-inventory §1.1）。ADMIN招待は受諾した時点でorg.adminを付与する。
        // 初回の組織管理者だけが招待で就けるため（2人目以降は組織管理者の承認が要る）、ADMIN招待は組織行をX lockして
        // 組織ごとに直列化し、受諾時にも組織管理者の不在を確かめる。発行時の確認（PortalAdminServiceImpl）だけでは、
        // 同じ組織へ発行済みの複数のADMIN招待を順に・同時に受諾すると組織管理者が2人になる。
        boolean adminInvitation = INVITE_ROLE_ADMIN.equals(invitation.getRole());
        PortalOrganization org = adminInvitation
                ? organizationMapper.selectByIdForUpdate(invitation.getPortalOrgId())
                : organizationMapper.selectById(invitation.getPortalOrgId());
        if (org == null || !"ACTIVE".equals(org.getStatus())) {
            throw BusinessException.of(403, "error.portal.org.suspended");
        }
        if (adminInvitation && hasActiveOrgAdminLocked(org.getId())) {
            throw BusinessException.of(409, "error.portal.invite.orgAdminExists");
        }
        // 一回性はDB CAS。同時使用の敗者は0件で拒否される（design §6.3）
        int consumed = invitationMapper.consumeIfUnused(invitation.getId(),
                LocalDateTime.now(clock), null);
        if (consumed == 0) {
            throw BusinessException.of(409, "error.portal.invite.used");
        }
        PortalUser user = createOrReactivateUser(invitation, request);
        if (adminInvitation) {
            grantOrgAdmin(user.getId());
        }
        invitationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalInvitation>()
                .eq("id", invitation.getId())
                .set("accepted_by", user.getId()));
        log.info("portal招待受諾: orgId={} email={} (tokenはログへ出さない)",
                invitation.getPortalOrgId(),
                com.ses.common.util.LogRedaction.maskEmail(user.getEmail()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void consentTerms(Long portalUserId, String termsVersion, HttpServletRequest httpRequest) {
        PortalUser user = userMapper.selectById(portalUserId);
        if (user == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        String current = systemConfigService.getString("portal.terms.current-version", "1");
        if (!StringUtils.hasText(termsVersion) || !termsVersion.equals(current)) {
            throw BusinessException.of(409, "error.portal.terms.versionMismatch", current);
        }
        PortalTermsConsent consent = new PortalTermsConsent();
        consent.setUserId(portalUserId);
        consent.setTermsVersion(current);
        consent.setConsentedAt(LocalDateTime.now(clock));
        consent.setIpHash(SecurityHashUtil.sha256(clientIp(httpRequest)));
        // 同意した本文そのものをhashで残す（#1204。版番号だけでは本文の同一性が追えない）
        consent.setTermsBodyHash(termsService == null ? null : termsService.currentBodyHash());
        try {
            termsConsentMapper.insert(consent);
        } catch (DuplicateKeyException duplicate) {
            // 既に同意済み（二重POST）は冪等に成功とみなす
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        sessionService.revokeCurrent(httpRequest, httpResponse);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updatePreferences(Long portalUserId, boolean notifyEmail) {
        PortalUser user = userMapper.selectById(portalUserId);
        if (user == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        userMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalUser>()
                .eq("id", portalUserId)
                .set("notify_email", notifyEmail ? 1 : 0));
    }


    // 意図的に@Transactionalを付けない: 発行側（PortalPasswordResetService）のtransactionで
    // メール送信に失敗しても、ここで握って一律200を返すため（列挙防止）。
    // 呼出側transactionで包むとrollback-onlyになり、commit時に500になってしまう。
    @Override
    public void requestPasswordReset(String email, HttpServletRequest httpRequest) {
        String normalizedEmail = normalizeEmail(email);
        if (!StringUtils.hasText(normalizedEmail) || passwordResetService == null) {
            return;
        }
        // 再送間隔は登録有無によらずemail単位で判定する（応答・挙動で登録有無を区別しない: 列挙防止）。
        // 間隔内の再申請は黙って無視する（直前に送ったリンクは有効なまま）。
        long nowMs = System.currentTimeMillis();
        String cooldownKey = SecurityHashUtil.sha256(normalizedEmail);
        Long lastSentAt = passwordResetLastSentAt.get(cooldownKey);
        if (lastSentAt != null && nowMs - lastSentAt < PASSWORD_RESET_RESEND_INTERVAL_MILLIS) {
            return;
        }
        passwordResetLastSentAt.put(cooldownKey, nowMs);
        if (passwordResetLastSentAt.size() > 10_000) {
            passwordResetLastSentAt.entrySet().removeIf(
                    entry -> nowMs - entry.getValue() >= PASSWORD_RESET_RESEND_INTERVAL_MILLIS);
        }
        PortalUser user = userMapper.selectByEmail(normalizedEmail);
        if (user == null) {
            return;
        }
        try {
            passwordResetService.issueAndSend(user, "SELF");
        } catch (RuntimeException e) {
            // 送信失敗も応答へ出さない（列挙防止）。再送間隔の後に再申請できる。
            log.warn("portalパスワード再設定メール送信に失敗しました: email={} errorType={}",
                    com.ses.common.util.LogRedaction.maskEmail(normalizedEmail),
                    com.ses.common.util.LogRedaction.exceptionType(e));
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetPassword(com.ses.dto.portal.PortalPasswordResetConfirmRequest request) {
        // 弱いパスワードでtokenを使い切らないよう、消費前にポリシーを検査する（招待受諾と同じ）。
        PasswordPolicyValidator.validate(request.getPassword());
        if (passwordResetMapper == null) {
            throw BusinessException.of(404, "error.portal.passwordReset.invalid");
        }
        String tokenHash = SecurityHashUtil.sha256(request.getToken());
        com.ses.entity.PortalPasswordReset reset = passwordResetMapper.selectByTokenHash(tokenHash);
        if (reset == null) {
            throw BusinessException.of(404, "error.portal.passwordReset.invalid");
        }
        if (reset.getUsedAt() != null) {
            throw BusinessException.of(409, "error.portal.passwordReset.used");
        }
        if (reset.getExpiresAt() == null || !reset.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            throw BusinessException.of(400, "error.portal.passwordReset.expired");
        }
        PortalUser user = userMapper.selectById(reset.getUserId());
        if (user == null || !user.getEmail().equalsIgnoreCase(normalizeEmail(request.getEmail()))) {
            throw BusinessException.of(400, "error.portal.passwordReset.emailMismatch");
        }
        if (!"ACTIVE".equals(user.getStatus())) {
            throw BusinessException.of(403, "error.portal.user.suspended");
        }
        PortalOrganization org = organizationMapper.selectById(user.getPortalOrgId());
        if (org == null || !"ACTIVE".equals(org.getStatus())) {
            throw BusinessException.of(403, "error.portal.org.suspended");
        }
        // 一回性はDB CAS。同時使用の敗者は0件で拒否される（招待tokenと同じ方式）
        int consumed = passwordResetMapper.consumeIfUnused(reset.getId(), LocalDateTime.now(clock));
        if (consumed == 0) {
            throw BusinessException.of(409, "error.portal.passwordReset.used");
        }
        updatePasswordHash(user.getId(), request.getPassword());
        // 他の未使用リンクも失効させ、全sessionを切る（漏れたリンク・旧sessionの残留防止）
        passwordResetMapper.expireActiveByUser(user.getId(), LocalDateTime.now(clock));
        sessionService.revokeAllForUser(user.getId(), "PASSWORD_RESET");
        clearLoginFailures(user.getEmail());
        log.info("portalパスワードを再設定しました: userId={} email={} (tokenはログへ出さない)",
                user.getId(), com.ses.common.util.LogRedaction.maskEmail(user.getEmail()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(Long portalUserId, String currentPassword, String newPassword) {
        PortalUser user = userMapper.selectById(portalUserId);
        if (user == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StringUtils.hasText(currentPassword) || !StringUtils.hasText(user.getPasswordHash())
                || !PASSWORD_ENCODER.matches(currentPassword, user.getPasswordHash())) {
            throw BusinessException.of(401, "error.portal.password.currentMismatch");
        }
        PasswordPolicyValidator.validate(newPassword);
        if (PASSWORD_ENCODER.matches(newPassword, user.getPasswordHash())) {
            throw BusinessException.of(400, "error.portal.password.sameAsCurrent");
        }
        updatePasswordHash(user.getId(), newPassword);
        // 変更後は全sessionを失効させる（他端末のsessionを残さない。再ログインが必要）
        sessionService.revokeAllForUser(user.getId(), "PASSWORD_CHANGE");
        log.info("portalパスワードを変更しました: userId={}", user.getId());
    }

    private void updatePasswordHash(Long userId, String rawPassword) {
        int updated = userMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalUser>()
                        .eq("id", userId)
                        .set("password_hash", PASSWORD_ENCODER.encode(rawPassword)));
        if (updated == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private boolean termsPending(Long portalUserId) {
        String current = systemConfigService.getString("portal.terms.current-version", "1");
        String consented = termsConsentMapper.latestConsentedVersion(portalUserId);
        return current != null && !current.equals(consented);
    }

    private PortalUser createOrReactivateUser(PortalInvitation invitation,
                                              PortalAcceptInvitationRequest request) {
        String email = normalizeEmail(request.getEmail());
        // 論理削除済みを含めて既存userを確認する（email UNIQUEはdeleted行も保持するため）
        PortalUser existing = userMapper.selectByEmailIncludingDeleted(email);
        if (existing == null) {
            PortalUser user = new PortalUser();
            user.setPortalOrgId(invitation.getPortalOrgId());
            user.setEmail(email);
            user.setDisplayName(request.getDisplayName().trim());
            user.setPasswordHash(PASSWORD_ENCODER.encode(request.getPassword()));
            user.setStatus("ACTIVE");
            user.setMfaPolicy("REQUIRED");
            userMapper.insert(user);
            return user;
        }
        // 論理削除済み（過去に削除されたアカウント）はreactivate可能。statusは無関係（deleted行優先）
        if (Integer.valueOf(1).equals(existing.getDeletedFlag())) {
            return reactivate(existing, invitation, request);
        }
        if ("ACTIVE".equals(existing.getStatus())) {
            throw BusinessException.of(409, "error.portal.invite.alreadyRegistered");
        }
        if ("SUSPENDED".equals(existing.getStatus())) {
            // 停止されたuserは招待受諾で自己復活できない（S13-R1-P0-01）。
            // 復活は管理者の明示操作（B1: 停止/再開）のみ。停止前に発行された未使用invitationも
            // 停止時に失効済みのため、この経路は成立しない。
            throw BusinessException.of(409, "error.portal.invite.suspended");
        }
        // その他の状態（例: データ不整合）はreactivate（SUSPENDED以外の非ACTIVE）
        return reactivate(existing, invitation, request);
    }

    /**
     * reactivate: 論理削除済み・非ACTIVE userを招待の組織で再活性化する。
     * S13-R1-P0-01: portal_org_id は必ず invitation の組織へ付け替える（組織跨ぎの残留を防ぐ）。
     */
    private PortalUser reactivate(PortalUser existing, PortalInvitation invitation,
                                  PortalAcceptInvitationRequest request) {
        int updated = userMapper.reactivate(existing.getId(), invitation.getPortalOrgId(),
                request.getDisplayName().trim(), PASSWORD_ENCODER.encode(request.getPassword()));
        if (updated == 0) {
            throw BusinessException.of(409, "error.portal.invite.alreadyRegistered");
        }
        sessionService.revokeAllForUser(existing.getId(), "REACTIVATE");
        // 招待は権限へ固定する（G3）。reactivateは別組織・別権限の招待でも受諾し得るため、旧組織の権限行
        // （org.admin を含む）を残すと、MEMBER招待で組織管理者になり、受諾時の組織管理者の確認も通らない
        // （RB-PRERUN 追加 P2-2）。権限行をすべて消す（新規作成と同じく初期権限は無い）。ADMIN招待のorg.adminは
        // 呼出元（acceptInvitation）が組織行のlock下の確認を経て付与する。lock順は user → 権限（新規作成と同じ）。
        portalUserPermissionMapper.delete(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.PortalUserPermission>()
                .eq(com.ses.entity.PortalUserPermission::getUserId, existing.getId()));
        return userMapper.selectById(existing.getId());
    }

    private void issueMfaSetupTicket(Long userId, HttpServletResponse response) {
        purgeExpiredSetupTickets();
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String raw = HexFormat.of().formatHex(bytes);
        String hash = SecurityHashUtil.sha256(raw);
        long expiresAt = System.currentTimeMillis() + MFA_SETUP_TICKET_TTL_MILLIS;
        setupTickets.put(hash, new MfaSetupTicket(userId, expiresAt));
        Cookie cookie = new Cookie(MFA_SETUP_COOKIE, raw);
        cookie.setHttpOnly(true);
        cookie.setPath("/");
        cookie.setSecure(requireHttps);
        cookie.setMaxAge((int) (MFA_SETUP_TICKET_TTL_MILLIS / 1000L));
        cookie.setAttribute("SameSite", "Lax");
        response.addCookie(cookie);
    }

    /** 有効なticketの利用者ID。無効ならnull（失敗リトライ用に消費しない）。 */
    private Long resolveMfaSetupTicket(HttpServletRequest request) {
        String raw = readCookie(request, MFA_SETUP_COOKIE);
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String hash = SecurityHashUtil.sha256(raw);
        MfaSetupTicket ticket = setupTickets.get(hash);
        if (ticket == null) {
            return null;
        }
        if (ticket.expiresAtEpochMs() < System.currentTimeMillis()) {
            setupTickets.remove(hash);
            return null;
        }
        return ticket.userId();
    }

    private void consumeMfaSetupTicket(HttpServletRequest request, HttpServletResponse response, Long userId) {
        String raw = readCookie(request, MFA_SETUP_COOKIE);
        if (StringUtils.hasText(raw)) {
            setupTickets.remove(SecurityHashUtil.sha256(raw));
        }
        Cookie cleared = new Cookie(MFA_SETUP_COOKIE, "");
        cleared.setHttpOnly(true);
        cleared.setPath("/");
        cleared.setSecure(requireHttps);
        cleared.setMaxAge(0);
        cleared.setAttribute("SameSite", "Lax");
        response.addCookie(cleared);
    }

    private void purgeExpiredSetupTickets() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, MfaSetupTicket>> it = setupTickets.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresAtEpochMs() < now) {
                it.remove();
            }
        }
    }

    private String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName()) && StringUtils.hasText(cookie.getValue())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private void assertLoginNotLocked(String email) {
        if (email == null) {
            return;
        }
        int threshold = portalSecurityProperties.getRateLimit().getLoginFailureLockThreshold();
        if (threshold <= 0) {
            return;
        }
        LoginFailureGuard guard = loginFailureGuards.get(email);
        if (guard != null && guard.lockedUntilEpochMs() > System.currentTimeMillis()) {
            throw BusinessException.of(429, "error.portal.login.locked");
        }
    }

    private void recordLoginFailure(String email) {
        if (email == null) {
            return;
        }
        int threshold = portalSecurityProperties.getRateLimit().getLoginFailureLockThreshold();
        if (threshold <= 0) {
            return;
        }
        int lockMinutes = Math.max(1, portalSecurityProperties.getRateLimit().getLoginFailureLockMinutes());
        loginFailureGuards.compute(email, (key, prev) -> {
            long now = System.currentTimeMillis();
            if (prev != null && prev.lockedUntilEpochMs() > now) {
                return prev;
            }
            int next = (prev == null || prev.lockedUntilEpochMs() > 0 && prev.lockedUntilEpochMs() <= now)
                    ? 1 : prev.failedCount() + 1;
            if (next >= threshold) {
                return new LoginFailureGuard(next, now + lockMinutes * 60_000L);
            }
            return new LoginFailureGuard(next, 0L);
        });
    }

    private void clearLoginFailures(String email) {
        if (email != null) {
            loginFailureGuards.remove(email);
        }
    }

    /**
     * 組織にACTIVEな組織管理者がいるかを、locking readで最新の確定値から判定する（呼出元は組織行をX lock済み）。
     * 受諾のtransactionは先に招待を非lock読みしてREPEATABLE READのread viewを作っているため、通常のSELECTでは
     * lock待ちの間にcommitされた別の受諾の組織管理者が見えない。
     */
    private boolean hasActiveOrgAdminLocked(Long portalOrgId) {
        List<Long> activeUserIds = userMapper.selectActiveIdsByOrgForUpdate(portalOrgId);
        if (activeUserIds == null || activeUserIds.isEmpty()) {
            return false;
        }
        List<Long> admins = portalUserPermissionMapper.selectUserIdsWithPermissionForUpdate(
                activeUserIds, PortalSessionServiceImpl.PERMISSION_ORG_ADMIN);
        return admins != null && !admins.isEmpty();
    }

    /** ADMIN招待の受諾者へorg.adminを付与する（reactivateで既に持っていれば追加しない）。 */
    private void grantOrgAdmin(Long userId) {
        Long existing = portalUserPermissionMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.PortalUserPermission>()
                        .eq(com.ses.entity.PortalUserPermission::getUserId, userId)
                        .eq(com.ses.entity.PortalUserPermission::getPermissionKey,
                                PortalSessionServiceImpl.PERMISSION_ORG_ADMIN));
        if (existing != null && existing > 0) {
            return;
        }
        com.ses.entity.PortalUserPermission permission = new com.ses.entity.PortalUserPermission();
        permission.setUserId(userId);
        permission.setPermissionKey(PortalSessionServiceImpl.PERMISSION_ORG_ADMIN);
        portalUserPermissionMapper.insert(permission);
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }
}
