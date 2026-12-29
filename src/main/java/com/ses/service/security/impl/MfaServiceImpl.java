package com.ses.service.security.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityHashUtil;
import com.ses.common.util.TotpUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.MfaSetupResponse;
import com.ses.entity.MfaRecoveryCode;
import com.ses.entity.SysUser;
import com.ses.entity.UserMfa;
import com.ses.mapper.MfaRecoveryCodeMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.MfaChangeContext;
import com.ses.service.security.MfaEnrollmentOrigin;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaOverview;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSetupMaterial;
import com.ses.service.security.MfaVerification;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import com.ses.service.security.impl.MfaKeyMaterial.Encrypted;
import com.ses.service.security.impl.MfaKeyMaterial.Purpose;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * local の認証アプリ（TOTP）と回復コード。
 *
 * <ul>
 *   <li>登録（し直し）は pending に置き、新しい認証アプリの6桁を確かめた時だけ本番へ切り替える（途中で今の TOTP は使える。30分で無効）。</li>
 *   <li>回復コードは登録・再発行の時に全て作り直し、使うと必須監査と本人への通知を残す（監査を書けなければ使わせない）。</li>
 * </ul>
 */
@Slf4j
@Service
public class MfaServiceImpl implements MfaService {

    static final String RECOVERY_CODE_USED = "MFA_RECOVERY_CODE_USED";
    private static final String LEGACY_RECOVERY_ALGORITHM = "SHA-256";
    private static final String VERIFY_URI = "/api/security/mfa/verify";
    private static final String ENABLE_URI = "/api/security/mfa/enable";
    private static final String RECOVERY_CODES_URI = "/api/security/mfa/recovery-codes";
    private static final String REENROLLED = "MFA_REENROLLED";
    private static final int MAX_LABEL_LENGTH = 400;
    private static final Set<String> UNRESTRICTED_ORIGINS = Set.of(MfaEnrollmentOrigin.INITIAL.name(),
            MfaEnrollmentOrigin.TOTP.name(), MfaEnrollmentOrigin.ADMIN_RESET.name());

    private final UserMfaMapper userMfaMapper;
    private final MfaRecoveryCodeMapper recoveryCodeMapper;
    private final SysUserMapper sysUserMapper;
    private final MfaSecurityProperties properties;
    private final OidcSecurityProperties oidcProperties;
    private final PersistentSessionService persistentSessionService;
    private final AuditLogService auditLogService;
    private final SecurityNotifier securityNotifier;
    private final Clock clock;
    private final MfaKeyMaterial keyMaterial;

    public MfaServiceImpl(UserMfaMapper userMfaMapper, MfaRecoveryCodeMapper recoveryCodeMapper,
                          SysUserMapper sysUserMapper, MfaSecurityProperties properties,
                          OidcSecurityProperties oidcProperties, PersistentSessionService persistentSessionService,
                          AuditLogService auditLogService, SecurityNotifier securityNotifier, Clock clock) {
        this.userMfaMapper = userMfaMapper;
        this.recoveryCodeMapper = recoveryCodeMapper;
        this.sysUserMapper = sysUserMapper;
        this.properties = properties;
        this.oidcProperties = oidcProperties;
        this.persistentSessionService = persistentSessionService;
        this.auditLogService = auditLogService;
        this.securityNotifier = securityNotifier;
        this.clock = clock;
        this.keyMaterial = new MfaKeyMaterial(properties);
    }

    @Override
    public boolean isRequired(Authentication authentication) {
        // MFA を切る設定（MFA_ENABLED・MFA_REQUIRED_FOR_BREAK_GLASS）は見ない。本番は起動も拒否するが、起動時の検査の前後や本番でない構成でも、
        // 設定の誤り1つで緊急の口座が password だけで入れないようにする（ENT-AUTH-D2 B8）
        return oidcProperties.isBreakGlassLoginEnabled()
                && authentication != null && oidcProperties.isBreakGlassUsername(authentication.getName());
    }

    @Override
    public boolean isConfigured(Long userId) {
        return isConfigured(findMfa(userId));
    }

    @Override
    public MfaOverview overview(Long userId) {
        UserMfa mfa = findMfa(userId);
        if (!isConfigured(mfa)) {
            return new MfaOverview(false, null, 0, false, null);
        }
        return new MfaOverview(true, mfa.getEnabledAt(), remainingRecoveryCodes(userId),
                recoveryCodeMapper.countUsedSince(tenantId(), userId, mfa.getEnabledAt()) > 0, restrictedUntil(mfa));
    }

    @Override
    public LocalDateTime restrictedUntil(Long userId) {
        return restrictedUntil(findMfa(userId));
    }

    /** 由来を記録する前の登録（null）には制限が無い。知らない由来は、確かめられないものとして制限する。 */
    private LocalDateTime restrictedUntil(UserMfa mfa) {
        if (!isConfigured(mfa) || mfa.getEnrollmentOrigin() == null
                || UNRESTRICTED_ORIGINS.contains(mfa.getEnrollmentOrigin())) {
            return null;
        }
        LocalDateTime since = mfa.getEnrollmentOriginAt() == null ? mfa.getEnabledAt() : mfa.getEnrollmentOriginAt();
        LocalDateTime until = since.plus(RECOVERY_ENROLLMENT_RESTRICTION);
        return until.isAfter(LocalDateTime.now(clock)) ? until : null;
    }

    /** 今の登録に記録する由来。登録し直しは、この session で確かめた方法（分からなければ制限のある回復コードとして扱う）。 */
    private static MfaEnrollmentOrigin origin(UserMfa mfa, MfaChangeContext context) {
        if (isConfigured(mfa)) {
            // 覚えた端末のsessionは、登録し直しの前に6桁を求めるため通常は来ない。来ても、制限のある側にする
            return context.provedBy() == MfaEvidenceMethod.TOTP ? MfaEnrollmentOrigin.TOTP : MfaEnrollmentOrigin.RECOVERY_CODE;
        }
        return MfaEnrollmentOrigin.ADMIN_RESET.name().equals(mfa.getEnrollmentOrigin())
                ? MfaEnrollmentOrigin.ADMIN_RESET : MfaEnrollmentOrigin.INITIAL;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MfaSetupResponse setup(Long userId) {
        SysUser user = requireActiveUser(userId);
        String secret = TotpUtil.generateSecret();
        Encrypted pending = keyMaterial.encrypt(secret, tenantId(), userId, Purpose.PENDING);
        LocalDateTime now = LocalDateTime.now(clock);
        UserMfa mfa = findMfa(userId);
        if (mfa == null) {
            mfa = new UserMfa();
            mfa.setTenantId(tenantId());
            mfa.setUserId(userId);
            mfa.setPendingTotpSecret(pending.value());
            mfa.setPendingKeyVersion(pending.keyVersion());
            mfa.setPendingCreatedAt(now);
            try {
                userMfaMapper.insert(mfa);
            } catch (DuplicateKeyException e) {
                // 同じ本人の登録が並んだ。後から来た方をやり直させる（どちらの QR を読んだか分からなくしない）
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } else {
            userMfaMapper.savePending(mfa.getId(), pending.value(), pending.keyVersion(), now);
        }
        return new MfaSetupResponse(false, secret, otpauthUri(user, secret), List.of());
    }

    /** 端末と送信元を忘れる。未配線（単体の生成）なら何もしない。 */
    private LoginThrottle loginThrottle;

    @Autowired(required = false)
    public void setLoginThrottle(LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    /**
     * 利用者行を先に lock する。lock の順は常に {@code sys_user} → {@code t_user_mfa}（停止・解除・password の変更と同じ）。先に登録の行を
     * 取ると、回復コードの外部 key の lock で利用者行を待ち、並んだ停止・解除と互いに待つ（ENT-AUTH-E3 P3-10）。
     */
    private void lockUser(Long userId) {
        sysUserMapper.selectByIdForUpdate(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MfaSetupResponse enable(Long userId, String code, MfaChangeContext context) {
        lockUser(userId);
        UserMfa mfa = findMfa(userId);
        boolean reenrollment = isConfigured(mfa);
        if (mfa == null || !StringUtils.hasText(mfa.getPendingTotpSecret()) || mfa.getPendingCreatedAt() == null) {
            throw BusinessException.of("error.mfa.setupRequired");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (!mfa.getPendingCreatedAt().plus(SETUP_LIFETIME).isAfter(now)) {
            throw BusinessException.of("error.mfa.setupExpired");
        }
        String secret = keyMaterial.decrypt(mfa.getPendingTotpSecret(), tenantId(), userId, Purpose.PENDING);
        long acceptedStep = matchingStep(secret, normalizeTotp(code), currentStep());
        if (acceptedStep < 0) {
            throw BusinessException.of("error.mfa.invalidCode");
        }
        Encrypted active = keyMaterial.encrypt(secret, tenantId(), userId, Purpose.ACTIVE);
        // 読んだ pending のままの時だけ切り替える（別の画面が先に切り替えた・作り直した登録を上書きしない）
        if (userMfaMapper.activatePending(mfa.getId(), mfa.getPendingTotpSecret(), active.value(), active.keyVersion(),
                now, acceptedStep, origin(mfa, context).name()) != 1) {
            throw BusinessException.of("error.mfa.invalidCode");
        }
        List<String> recoveryCodes = issueRecoveryCodes(userId, now);
        if (reenrollment) {
            revokeOtherSessions(userId, context, REENROLLED);
            if (loginThrottle != null) {
                loginThrottle.forgetTrust(userId);
            }
        }
        // 同じ transaction の必須監査。書けなければ切替えも取り消す（替わったのに記録・通知・新しい回復コードの表示の無い登録を作らない）
        auditLogService.recordRequired(context.operator(), "AUTH", ENABLE_URI, 200, context.auditCode(), true);
        securityNotifier.authenticatorRegistered(userId, now);
        return new MfaSetupResponse(true, null, null, recoveryCodes);
    }

    @Override
    public MfaSetupMaterial newSetupMaterial(Long userId) {
        SysUser user = requireActiveUser(userId);
        String secret = TotpUtil.generateSecret();
        Encrypted pending = keyMaterial.encrypt(secret, tenantId(), userId, Purpose.PENDING);
        return new MfaSetupMaterial(secret, otpauthUri(user, secret), pending.value(), pending.keyVersion());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<String> enrollFromActivation(Long userId, String encryptedSecret, String code, MfaEnrollmentOrigin origin) {
        String secret = keyMaterial.decrypt(encryptedSecret, tenantId(), userId, Purpose.PENDING);
        long acceptedStep = matchingStep(secret, normalizeTotp(code), currentStep());
        if (acceptedStep < 0) {
            throw BusinessException.of("error.mfa.invalidCode");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        UserMfa mfa = findMfa(userId);
        if (mfa == null) {
            mfa = new UserMfa();
            mfa.setTenantId(tenantId());
            mfa.setUserId(userId);
            userMfaMapper.insert(mfa);
        }
        userMfaMapper.savePending(mfa.getId(), encryptedSecret, keyMaterial.currentKeyVersion(), now);
        Encrypted active = keyMaterial.encrypt(secret, tenantId(), userId, Purpose.ACTIVE);
        if (userMfaMapper.activatePending(mfa.getId(), encryptedSecret, active.value(), active.keyVersion(), now, acceptedStep,
                origin.name()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        securityNotifier.authenticatorRegistered(userId, now);
        return issueRecoveryCodes(userId, now);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MfaVerification authenticate(Long userId, String code) {
        UserMfa mfa = findMfa(userId);
        if (!isConfigured(mfa) || !StringUtils.hasText(code)) {
            return MfaVerification.REJECTED;
        }
        TotpMatch match = matchTotp(mfa, userId, code);
        if (match != TotpMatch.NO_MATCH) {
            return match == TotpMatch.ACCEPTED ? MfaVerification.TOTP : MfaVerification.REJECTED;
        }
        return useRecoveryCode(userId, code) ? MfaVerification.RECOVERY_CODE : MfaVerification.REJECTED;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean verifyTotp(Long userId, String code) {
        UserMfa mfa = findMfa(userId);
        return isConfigured(mfa) && StringUtils.hasText(code) && matchTotp(mfa, userId, code) == TotpMatch.ACCEPTED;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<String> reissueRecoveryCodes(Long userId, MfaChangeContext context) {
        lockUser(userId);
        if (!isConfigured(findMfa(userId))) {
            throw BusinessException.of("error.mfa.setupRequired");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        List<String> recoveryCodes = issueRecoveryCodes(userId, now);
        revokeOtherSessions(userId, context, context.auditCode());
        if (loginThrottle != null) {
            loginThrottle.forgetDevices(userId);
        }
        auditLogService.recordRequired(context.operator(), "AUTH", RECOVERY_CODES_URI, 200, context.auditCode(), true);
        securityNotifier.recoveryCodesReissued(userId, now);
        return recoveryCodes;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reset(Long userId, String reason) {
        UserMfa mfa = findMfa(userId);
        if (mfa != null) {
            userMfaMapper.clear(mfa.getId(), LocalDateTime.now(clock));
        }
        recoveryCodeMapper.revokeAvailable(tenantId(), userId, LocalDateTime.now(clock));
        persistentSessionService.revokeAllForUser(userId, reason == null ? "MFA_RESET" : reason);
    }

    private enum TotpMatch {
        /** 一致し、この時間の区切りを使用済みにした。 */
        ACCEPTED,
        /** 一致したが、同じ時間の区切りを既に使った（使い回し）。 */
        REPLAYED,
        NO_MATCH
    }

    private TotpMatch matchTotp(UserMfa mfa, Long userId, String code) {
        String secret;
        try {
            secret = keyMaterial.decrypt(mfa.getEncryptedTotpSecret(), tenantId(), userId, Purpose.ACTIVE);
        } catch (IllegalStateException unreadable) {
            // 鍵が無い・違う・行が置き換えられた。500 にせず一致しないものとし、回復コードで入れるようにする（ENT-AUTH-E N1。起動時の
            // 鍵と登録の照合は MfaKeyInventory）
            log.error("認証アプリの登録を復号できません: userId={} keyVersion={}", userId, mfa.getSecretKeyVersion());
            return TotpMatch.NO_MATCH;
        }
        long acceptedStep = matchingStep(secret, normalizeTotp(code), currentStep());
        if (acceptedStep < 0) {
            return TotpMatch.NO_MATCH;
        }
        if (userMfaMapper.advanceLastUsedStep(mfa.getId(), mfa.getEncryptedTotpSecret(), acceptedStep) != 1) {
            return TotpMatch.REPLAYED;
        }
        rewriteIfNeeded(mfa, userId, secret);
        return TotpMatch.ACCEPTED;
    }

    /** 旧い形式・旧い鍵の暗号文を、今の形式・鍵で書き直す（読んだ値のままの時だけ。書けなくても検証の結果は変えない）。 */
    private void rewriteIfNeeded(UserMfa mfa, Long userId, String secret) {
        if (keyMaterial.needsRewrite(mfa.getEncryptedTotpSecret())) {
            Encrypted rewritten = keyMaterial.encrypt(secret, tenantId(), userId, Purpose.ACTIVE);
            userMfaMapper.rewriteSecret(mfa.getId(), mfa.getEncryptedTotpSecret(), rewritten.value(),
                    rewritten.keyVersion());
        }
    }

    private boolean useRecoveryCode(Long userId, String code) {
        MfaRecoveryCode matched = null;
        for (MfaRecoveryCode candidate : recoveryCodeMapper.selectAvailable(tenantId(), userId)) {
            // 一致しても最後まで比べる（何番目の code かを時間で区別させない）
            if (matches(candidate, userId, code) && matched == null) {
                matched = candidate;
            }
        }
        if (matched == null || recoveryCodeMapper.markUsed(matched.getId(), LocalDateTime.now(clock)) != 1) {
            return false;
        }
        SysUser user = sysUserMapper.selectById(userId);
        // 同じ transaction の必須監査。書けなければ使用も取り消す（使われたのに記録の無い code を作らない）
        auditLogService.recordRequired(user == null ? null : user.getUsername(), "AUTH", VERIFY_URI, 200,
                RECOVERY_CODE_USED, true);
        securityNotifier.recoveryCodeUsed(userId, remainingRecoveryCodes(userId), matched.getId());
        return true;
    }

    /** 使っていない回復コードのうち、今の鍵で照合できる物の数（鍵を外した後に、使えない code を「残っている」と見せない）。 */
    private int remainingRecoveryCodes(Long userId) {
        return (int) recoveryCodeMapper.selectAvailable(tenantId(), userId).stream().filter(this::isVerifiable).count();
    }

    private boolean isVerifiable(MfaRecoveryCode candidate) {
        return StringUtils.hasText(candidate.getHashKeyVersion())
                ? MfaKeyMaterial.RECOVERY_CODE_ALGORITHM.equals(candidate.getHashAlgorithm())
                && keyMaterial.hasKey(candidate.getHashKeyVersion())
                : properties.isLegacyFormatsReadable() && LEGACY_RECOVERY_ALGORITHM.equals(candidate.getHashAlgorithm());
    }

    private void revokeOtherSessions(Long userId, MfaChangeContext context, String reason) {
        if (StringUtils.hasText(context.sessionHash())) {
            persistentSessionService.revokeOthers(userId, context.sessionHash(), reason);
        } else {
            persistentSessionService.revokeAllForUser(userId, reason);
        }
    }

    private boolean matches(MfaRecoveryCode candidate, Long userId, String code) {
        if (!isVerifiable(candidate)) {
            return false;
        }
        String expected = candidate.getCodeHash();
        String actual = StringUtils.hasText(candidate.getHashKeyVersion())
                ? keyMaterial.recoveryCodeHash(candidate.getHashKeyVersion(), tenantId(), userId, normalizeRecoveryCode(code))
                : SecurityHashUtil.sha256(normalizeLegacyRecoveryCode(code));
        return expected != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private List<String> issueRecoveryCodes(Long userId, LocalDateTime now) {
        recoveryCodeMapper.revokeAvailable(tenantId(), userId, now);
        String keyVersion = keyMaterial.currentKeyVersion();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < properties.getRecoveryCodeCount(); i++) {
            String code = TotpUtil.randomRecoveryCode80();
            MfaRecoveryCode entity = new MfaRecoveryCode();
            entity.setTenantId(tenantId());
            entity.setUserId(userId);
            entity.setCodeHash(keyMaterial.recoveryCodeHash(keyVersion, tenantId(), userId, normalizeRecoveryCode(code)));
            entity.setHashAlgorithm(MfaKeyMaterial.RECOVERY_CODE_ALGORITHM);
            entity.setHashKeyVersion(keyVersion);
            recoveryCodeMapper.insert(entity);
            codes.add(code);
        }
        return codes;
    }

    private long matchingStep(String secret, String code, long currentStep) {
        if (!StringUtils.hasText(code)) {
            return -1;
        }
        for (long offset = -properties.getClockSkewSteps(); offset <= properties.getClockSkewSteps(); offset++) {
            long step = currentStep + offset;
            if (step >= 0 && TotpUtil.matches(secret, code, step, properties.getDigits())) {
                return step;
            }
        }
        return -1;
    }

    private static boolean isConfigured(UserMfa mfa) {
        return mfa != null && mfa.getEnabledAt() != null && StringUtils.hasText(mfa.getEncryptedTotpSecret());
    }

    private UserMfa findMfa(Long userId) {
        return userMfaMapper.selectOne(new LambdaQueryWrapper<UserMfa>()
                .eq(UserMfa::getTenantId, tenantId())
                .eq(UserMfa::getUserId, userId));
    }

    private SysUser requireActiveUser(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        return user;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    private long currentStep() {
        return java.time.Instant.now(clock).getEpochSecond() / properties.getPeriodSeconds();
    }

    /** 6桁の入力の空白を除く（認証アプリは「123 456」と表示する）。 */
    private static String normalizeTotp(String code) {
        return TotpUtil.normalizeCode(code);
    }

    /** 回復コードは空白とハイフンを除いて大文字で比べる。 */
    private static String normalizeRecoveryCode(String code) {
        return code == null ? "" : java.text.Normalizer.normalize(code, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /** 旧い形式の code（{@code 1234-ABCDEF12}）の、登録した時と同じ正規化。 */
    private static String normalizeLegacyRecoveryCode(String code) {
        return code == null ? "" : code.trim().replace(" ", "").toUpperCase(Locale.ROOT);
    }

    private String otpauthUri(SysUser user, String secret) {
        String issuer = properties.getIssuer();
        // 認証アプリの表示名。百分率の表記で QR に入らない長さになる利用者名（4 byte の文字が並ぶ等）は、利用者の番号で表す
        String label = encode(issuer + ":" + user.getUsername());
        if (label.length() > MAX_LABEL_LENGTH) {
            label = encode(issuer + ":user-" + user.getId());
        }
        return "otpauth://totp/" + label
                + "?secret=" + secret + "&issuer=" + encode(issuer)
                + "&algorithm=SHA1&digits=" + properties.getDigits()
                + "&period=" + properties.getPeriodSeconds();
    }

    /** URI の百分率の表記（空白は {@code %20}。form の {@code +} は認証アプリがそのまま表示する）。 */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
