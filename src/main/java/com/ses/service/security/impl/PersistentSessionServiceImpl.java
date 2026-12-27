package com.ses.service.security.impl;

import com.ses.backup.quiesce.BackupQuiesceMetrics;
import com.ses.backup.quiesce.BackupQuiesceProperties;
import com.ses.backup.quiesce.BackupWriteGate;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.SecurityHashUtil;
import com.ses.common.util.SecurityUtils;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.dto.security.SessionSummary;
import com.ses.entity.UserSession;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.mapper.UserSessionMapper;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAlreadyCompletedException;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.SessionIdlePolicy;
import com.ses.service.security.StaleLoginCredentialException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** DBにsession失効状態を保存する。生session ID/IPはDBへ保存しない。 */
@Service
@RequiredArgsConstructor
public class PersistentSessionServiceImpl implements PersistentSessionService {

    /** 本人ごとの、第二要素の前の行の上限。 */
    static final int MAX_PENDING_LOGINS = 5;

    private final UserSessionMapper userSessionMapper;
    private final SysUserMapper sysUserMapper;
    private final PersistentSessionProperties properties;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;

    /**
     * ip_hashの元になるclient IP（FWD-SANITIZE PRE-P2-1）。framework strategyの {@code getRemoteAddr()} は
     * X-Forwarded-Forの最左（clientが書ける値）なので使わない。既存constructorを保つためsetter注入にする。
     */
    private ClientIpResolver clientIpResolver = new ClientIpResolver("");

    @Autowired(required = false)
    public void setClientIpResolver(ClientIpResolver clientIpResolver) {
        if (clientIpResolver != null) {
            this.clientIpResolver = clientIpResolver;
        }
    }

    /** idle の長さを方式とロールから決める（#1527）。無い所（単体の生成等）では、全員 {@code idle-timeout-minutes}。 */
    private SessionIdlePolicy idlePolicy;

    @Autowired(required = false)
    public void setIdlePolicy(SessionIdlePolicy idlePolicy) {
        this.idlePolicy = idlePolicy;
    }

    private int idleMinutes(Authentication authentication) {
        return idlePolicy == null ? Math.max(1, properties.getIdleTimeoutMinutes()) : idlePolicy.minutesFor(authentication);
    }

    /** backup の書込み静止の gate（RB-QUIESCE U-14）。無い context（slice の試験等）では従来どおり毎回 touch する。 */
    private BackupWriteGate backupWriteGate;
    private BackupQuiesceProperties backupQuiesceProperties = new BackupQuiesceProperties();
    private BackupQuiesceMetrics backupQuiesceMetrics;

    @Autowired(required = false)
    public void setBackupWriteGate(BackupWriteGate backupWriteGate) {
        this.backupWriteGate = backupWriteGate;
    }

    @Autowired(required = false)
    public void setBackupQuiesceProperties(BackupQuiesceProperties backupQuiesceProperties) {
        if (backupQuiesceProperties != null) {
            this.backupQuiesceProperties = backupQuiesceProperties;
        }
    }

    @Autowired(required = false)
    public void setBackupQuiesceMetrics(BackupQuiesceMetrics backupQuiesceMetrics) {
        this.backupQuiesceMetrics = backupQuiesceMetrics;
    }

    /** OIDC の login の外部 ID の登録を、session の登録の前に確かめる（ENT-AUTH-F2）。既存の constructor を保つため setter 注入にする。 */
    private UserExternalIdentityMapper externalIdentityMapper;

    @Autowired(required = false)
    public void setExternalIdentityMapper(UserExternalIdentityMapper externalIdentityMapper) {
        this.externalIdentityMapper = externalIdentityMapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void register(HttpServletRequest request, Authentication authentication) {
        insertLogin(request, authentication, null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void register(HttpServletRequest request, Authentication authentication, SecondFactorPending pending) {
        if (pending == null) {
            throw new IllegalArgumentException("第二要素の前のloginには印が必要です");
        }
        insertLogin(request, authentication, pending, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean registerRememberedDevice(HttpServletRequest request, Authentication authentication, int deviceGeneration) {
        return insertLogin(request, authentication, null, deviceGeneration);
    }

    /** 端末の版の行。未配線（単体の生成等）なら、覚えた端末のloginを登録しない。 */
    private UserMfaMapper userMfaMapper;

    @Autowired(required = false)
    public void setUserMfaMapper(UserMfaMapper userMfaMapper) {
        this.userMfaMapper = userMfaMapper;
    }

    /**
     * 覚えた端末のloginを、今も省略してよいか（利用者の行をlockした後）。端末の版の行もlockし、並んだ取り消しは、この登録の後に進む
     * （取り消す側は、版を進めてからsessionを失効させるので、この登録も失効する）。
     */
    private boolean isStillRemembered(SysUser lockedUser, Authentication authentication, int deviceGeneration) {
        com.ses.config.LoginUser principal = com.ses.service.security.AuthenticationSubjects.loginUser(authentication);
        if (userMfaMapper == null || principal == null || lockedUser.getRole() == null
                || !lockedUser.getRole().equals(principal.getSysUser().getRole())
                || Integer.valueOf(1).equals(lockedUser.getPasswordChangeRequired())) {
            return false;
        }
        Integer current = userMfaMapper.selectDeviceGenerationForUpdate(tenantId(), lockedUser.getId());
        return current != null && current == deviceGeneration;
    }

    /** @return 登録したか（永続sessionが無効な時と、覚えた端末をもう省略してよくない時は、登録しない） */
    private boolean insertLogin(HttpServletRequest request, Authentication authentication, SecondFactorPending pending,
                                Integer rememberedGeneration) {
        if (!properties.isEnabled() || authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException("認証ユーザーを解決できないためsessionを発行できません");
        }
        if (pending != null && !userId.equals(pending.userId())) {
            throw new BusinessException("第二要素の前の印が本人のものでないためsessionを発行できません");
        }
        // session行が0件の初回同時loginでも確実に直列化できるよう、
        // 存在が保証されるsys_user行をmutexとして先にlockする。
        SysUser lockedUser = sysUserMapper.selectByIdForUpdate(userId);
        if (lockedUser == null || !Integer.valueOf(1).equals(lockedUser.getStatus())) {
            throw new BusinessException("有効な認証ユーザーを確認できないためsessionを発行できません");
        }
        // パスワードの照合の後、この行のlockを取る前にパスワードが変わっていたら発行しない（P2-4(a)）。変更は同じ行のlockの下で
        // 登録済みのsessionを失効させるので、ここで止めないと古いパスワードのsessionが失効の後に登録されて残る。
        if (authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                && !loginUser.isPasswordCurrent(lockedUser.getPassword())) {
            throw new StaleLoginCredentialException();
        }
        // OIDC の照合の後、この行のlockを取る前に外部 ID の登録が解除されていたら発行しない（ENT-AUTH-F2）。解除は同じ行のlockの下で
        // 登録済みのsessionを失効させるので、ここで止めないと解除した外部 ID のsessionが失効の後に登録されて残る。
        if (authentication.getPrincipal() instanceof com.ses.config.OidcLoginUser oidcUser
                && !externalIdentityStillApproved(oidcUser.getExternalIdentityId(), userId)) {
            throw new StaleLoginCredentialException();
        }
        if (rememberedGeneration != null && !isStillRemembered(lockedUser, authentication, rememberedGeneration)) {
            return false;
        }
        HttpSession session = request.getSession(true);
        String sessionHash = sessionHash(session.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        UserSession existing = userSessionMapper.selectBySessionHash(tenantId(), sessionHash);
        if (existing != null && existing.getRevokedAt() == null) {
            if (Integer.valueOf(1).equals(existing.getSecondFactorPending()) != (pending != null)) {
                // 第二要素の前の行を、済んだloginの行として使い回さない（逆も）。session IDはloginのたびに替わるため通常は来ない
                throw new BusinessException("sessionの状態が一致しないためsessionを発行できません");
            }
            session.setAttribute(SESSION_HASH_ATTRIBUTE, sessionHash);
            session.setAttribute(TRACKED_ATTRIBUTE, Boolean.TRUE);
            return true;
        }

        // 第一要素だけが済んだlogin（第二要素が必須の主体）。期限の短い「第二要素の前」の行にし、同時sessionの上限に数えない
        // （数えると、パスワードだけを知る者が本人の正規のsessionを押し出せる。ENT-AUTH-D A4）。
        LocalDateTime maxExpiry = now.plusHours(Math.max(1, properties.getMaxLifetimeHours()));
        LocalDateTime idleExpiry = now.plusMinutes(idleMinutes(authentication));
        if (pending != null) {
            limitPendingLogins(userId, now);
            LocalDateTime deadline = LocalDateTime.ofInstant(pending.deadline(), clock.getZone());
            insertSession(request, userId, sessionHash, now, earlier(idleExpiry, deadline), earlier(maxExpiry, deadline), 1);
            session.setAttribute(SESSION_HASH_ATTRIBUTE, sessionHash);
            session.setAttribute(TRACKED_ATTRIBUTE, Boolean.TRUE);
            return true;
        }

        revokeBeyondLimit(userId, now);
        insertSession(request, userId, sessionHash, now, idleExpiry, maxExpiry, 0);
        session.setAttribute(SESSION_HASH_ATTRIBUTE, sessionHash);
        session.setAttribute(TRACKED_ATTRIBUTE, Boolean.TRUE);
        return true;
    }

    /**
     * login の照合に使った外部 ID の登録が、まだ承認済みで同じ利用者のものか（行をlockして読む。解除・登録し直しと直列化する）。
     * 照合した登録が分からない主体（試験で作る主体）は確かめない。確かめる部品が無ければ発行しない（fail-closed）。
     */
    private boolean externalIdentityStillApproved(Long externalIdentityId, Long userId) {
        if (externalIdentityId == null) {
            return true;
        }
        if (externalIdentityMapper == null) {
            return false;
        }
        UserExternalIdentity link = externalIdentityMapper.selectByIdForUpdate(externalIdentityId);
        return link != null && userId.equals(link.getUserId()) && "APPROVED".equals(link.getReviewStatus());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void completeSecondFactor(Authentication authentication, String sessionHash) {
        if (!properties.isEnabled()) {
            return;
        }
        Long userId = authentication != null && authentication.getPrincipal() instanceof com.ses.config.LoginUser principal
                && principal.getSysUser() != null ? principal.getSysUser().getId() : null;
        SysUser lockedUser = userId == null ? null : sysUserMapper.selectByIdForUpdate(userId);
        if (lockedUser == null || !Integer.valueOf(1).equals(lockedUser.getStatus()) || !StringUtils.hasText(sessionHash)) {
            throw new StaleLoginCredentialException();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        UserSession row = userSessionMapper.selectBySessionHash(tenantId(), sessionHash);
        if (row == null || !userId.equals(row.getUserId())) {
            throw new StaleLoginCredentialException();
        }
        if (row.getRevokedAt() == null && Integer.valueOf(0).equals(row.getSecondFactorPending())) {
            throw new SecondFactorAlreadyCompletedException();
        }
        revokeBeyondLimit(userId, now);
        // パスワードの変更・無効化・失効は同じ利用者行のlockの下で第二要素の前の行も失効させるので、ここで1行にならなければ成立させない
        int activated = userSessionMapper.completeSecondFactor(row.getId(), userId, now,
                now.plusMinutes(idleMinutes(authentication)),
                now.plusHours(Math.max(1, properties.getMaxLifetimeHours())));
        if (activated != 1) {
            throw new StaleLoginCredentialException();
        }
    }

    /**
     * 第二要素の前の行は、本人ごとに上限までにする（超えたら古いものを失効させる。新しい方を断ると、パスワードだけを知る者が枠を埋めて本人を
     * 締め出せる）。パスワードだけを知る者が、行を際限なく作れないようにする（ENT-AUTH-E B9）。呼出元が利用者行をlockしている。
     */
    private void limitPendingLogins(Long userId, LocalDateTime now) {
        userSessionMapper.expirePending(tenantId(), userId, now);
        List<UserSession> pending = userSessionMapper.selectPendingByUser(tenantId(), userId, now);
        int excess = pending == null ? 0 : pending.size() - MAX_PENDING_LOGINS + 1;
        for (int i = 0; i < excess; i++) {
            userSessionMapper.revoke(pending.get(i).getId(), now, "SECOND_FACTOR_LIMIT");
        }
    }

    @Override
    public int countPendingLogins(Long userId) {
        List<UserSession> pending = userSessionMapper.selectPendingByUser(tenantId(), userId, LocalDateTime.now(clock));
        return pending == null ? 0 : pending.size();
    }

    /** 同時sessionの上限を超える古い（第二要素まで済んだ）sessionを失効させる。呼出元が利用者行をlockしている。 */
    private void revokeBeyondLimit(Long userId, LocalDateTime now) {
        // 同一userのquery→revoke→insertは上のsys_user行lockで直列化済み。
        // sessionが0件のuserにFOR UPDATEを使うとInnoDBのgap lockが異なるuser間でも
        // 競合するため、ここでは通常の参照queryを使用する。
        List<UserSession> active = userSessionMapper.selectActiveByUser(tenantId(), userId, now);
        if (active == null) {
            throw new BusinessException("session上限を確認できないためsessionを発行できません");
        }
        int max = Math.max(1, properties.getMaxConcurrentSessions());
        int toRevoke = Math.max(0, active.size() - max + 1);
        for (int i = active.size() - 1; i >= 0 && toRevoke > 0; i--, toRevoke--) {
            userSessionMapper.revoke(active.get(i).getId(), now, "MAX_CONCURRENT");
        }
    }

    private void insertSession(HttpServletRequest request, Long userId, String sessionHash, LocalDateTime now,
                               LocalDateTime idleExpiresAt, LocalDateTime expiresAt, int secondFactorPending) {
        UserSession entity = new UserSession();
        entity.setTenantId(tenantId());
        entity.setSessionIdHash(sessionHash);
        entity.setUserId(userId);
        entity.setIssuedAt(now);
        entity.setLastSeenAt(now);
        entity.setIdleExpiresAt(idleExpiresAt);
        entity.setExpiresAt(expiresAt);
        entity.setIpHash(metadataHash(clientIpResolver.resolve(request)));
        entity.setUserAgent(truncate(request.getHeader("User-Agent"), 512));
        entity.setSecondFactorPending(secondFactorPending);
        userSessionMapper.insert(entity);
    }

    private static LocalDateTime earlier(LocalDateTime left, LocalDateTime right) {
        return left.isBefore(right) ? left : right;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean validateAndTouch(HttpServletRequest request, Authentication authentication) {
        if (!properties.isEnabled() || authentication == null || !authentication.isAuthenticated()) {
            return true;
        }
        HttpSession session = request.getSession(false);
        if (session == null || !Boolean.TRUE.equals(session.getAttribute(TRACKED_ATTRIBUTE))) {
            return properties.isAllowUntrackedSessions();
        }
        String sessionHash = (String) session.getAttribute(SESSION_HASH_ATTRIBUTE);
        Long userId = SecurityUtils.currentUserId();
        if (!StringUtils.hasText(sessionHash) || userId == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        UserSession entity = userSessionMapper.selectBySessionHash(tenantId(), sessionHash);
        if (entity == null || !userId.equals(entity.getUserId()) || entity.getRevokedAt() != null
                || entity.getIdleExpiresAt() == null
                || entity.getExpiresAt() == null || !entity.getExpiresAt().isAfter(now)) {
            return false;
        }
        int idleMinutes = idleMinutes(authentication);
        LocalDateTime carriedIdleDeadline = carriedIdleDeadline(session, idleMinutes);
        boolean quiesced = backupWriteGate != null && backupWriteGate.writesBlockedForCurrentThread();
        LocalDateTime idleReference = quiesced ? quiescedIdleReference(now) : now;
        boolean idleValid = entity.getIdleExpiresAt().isAfter(idleReference)
                || carriedIdleDeadline != null && carriedIdleDeadline.isAfter(idleReference);
        if (!idleValid) {
            return false;
        }
        if (quiesced) {
            // backup の静止中は touch を省き、通した時刻を HTTP session に持ち越す（U-14。design.md §6.4）
            session.setAttribute(QUIESCE_LAST_USE_ATTRIBUTE, now);
            if (backupQuiesceMetrics != null) {
                backupQuiesceMetrics.skippedWrite("session_touch");
            }
            return true;
        }
        LocalDateTime nextIdle = now.plusMinutes(idleMinutes);
        boolean touched;
        if (entity.getIdleExpiresAt().isAfter(now)) {
            touched = userSessionMapper.touch(entity.getId(), now, nextIdle) == 1;
        } else {
            // 行の idle 期限は過ぎたが、静止中の最終利用から idle の長さの内（解除の後の最初の要求）
            touched = userSessionMapper.touchCarriedOver(entity.getId(), now, nextIdle) == 1;
        }
        if (touched && carriedIdleDeadline != null) {
            session.removeAttribute(QUIESCE_LAST_USE_ATTRIBUTE);
        }
        return touched;
    }

    /** 静止中の最終利用 + idle の長さ（属性が無ければ null）。 */
    private static LocalDateTime carriedIdleDeadline(HttpSession session, int idleMinutes) {
        Object lastUse = session.getAttribute(QUIESCE_LAST_USE_ATTRIBUTE);
        return lastUse instanceof LocalDateTime time ? time.plusMinutes(idleMinutes) : null;
    }

    /**
     * 静止中の idle の判定の基準の時刻: gate が閉じた時刻（閉じた時点で有効だった session を静止の間は失効させない）。
     * 緩和は静止の最長の保持時間までにし、それより前に閉じた（FENCED が続く等）なら「今 − 最長の保持時間」にする。
     */
    private LocalDateTime quiescedIdleReference(LocalDateTime now) {
        Instant closedSince = backupWriteGate.closedSince();
        LocalDateTime floor = now.minus(backupQuiesceProperties.longestHold());
        if (closedSince == null) {
            return now;
        }
        LocalDateTime closedAt = LocalDateTime.ofInstant(closedSince, clock.getZone());
        if (closedAt.isAfter(now)) {
            return now;
        }
        return closedAt.isBefore(floor) ? floor : closedAt;
    }

    @Override
    public List<SessionSummary> list(Authentication authentication, HttpServletRequest request) {
        Long userId = requireUser(authentication);
        LocalDateTime now = LocalDateTime.now(clock);
        String currentHash = currentHash(request);
        return userSessionMapper.selectActiveByUser(tenantId(), userId, now).stream()
                .map(session -> new SessionSummary(session.getId(), session.getIssuedAt(), session.getLastSeenAt(),
                        session.getIdleExpiresAt(), session.getExpiresAt(), session.getUserAgent(),
                        session.getSessionIdHash().equals(currentHash)))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revoke(Long sessionId, Long userId, String currentHash, String reason) {
        UserSession target = userSessionMapper.selectById(sessionId);
        if (target == null || !tenantId().equals(target.getTenantId()) || !userId.equals(target.getUserId())) {
            throw BusinessException.of(404, "error.session.notFound");
        }
        if (target.getSessionIdHash().equals(currentHash)) {
            throw BusinessException.of("error.session.currentCannotRevoke");
        }
        userSessionMapper.revoke(sessionId, LocalDateTime.now(clock), reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeOthers(Long userId, String currentHash, String reason) {
        userSessionMapper.revokeOthers(tenantId(), userId, currentHash, LocalDateTime.now(clock), reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeAllForUser(Long userId, String reason) {
        userSessionMapper.revokeAllForUser(tenantId(), userId, LocalDateTime.now(clock), reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeCurrent(HttpServletRequest request, Authentication authentication, String reason) {
        if (!properties.isEnabled() || request == null || authentication == null) {
            return;
        }
        HttpSession session = request.getSession(false);
        String hash = session == null ? null : (String) session.getAttribute(SESSION_HASH_ATTRIBUTE);
        if (!StringUtils.hasText(hash)) {
            return;
        }
        UserSession current = userSessionMapper.selectBySessionHash(tenantId(), hash);
        Long userId = authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                ? loginUser.getSysUser().getId() : SecurityUtils.currentUserId();
        if (current == null || userId == null || !userId.equals(current.getUserId())) {
            return;
        }
        userSessionMapper.revoke(current.getId(), LocalDateTime.now(clock),
                StringUtils.hasText(reason) ? reason : "LOGOUT");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeLogin(Authentication authentication, String sessionHash, String reason) {
        if (!properties.isEnabled() || !StringUtils.hasText(sessionHash)) {
            return;
        }
        UserSession row = userSessionMapper.selectBySessionHash(tenantId(), sessionHash);
        Long userId = authentication != null && authentication.getPrincipal() instanceof com.ses.config.LoginUser principal
                && principal.getSysUser() != null ? principal.getSysUser().getId() : null;
        if (row != null && userId != null && userId.equals(row.getUserId())) {
            userSessionMapper.revoke(row.getId(), LocalDateTime.now(clock), reason);
        }
    }

    @Override
    public CapturedRevocation captureCurrent(HttpServletRequest request, Authentication authentication, String reason) {
        if (!properties.isEnabled() || request == null || authentication == null) {
            return null;
        }
        HttpSession session = request.getSession(false);
        String hash = session == null ? null : (String) session.getAttribute(SESSION_HASH_ATTRIBUTE);
        Long userId = authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                ? loginUser.getSysUser().getId() : SecurityUtils.currentUserId();
        if (!StringUtils.hasText(hash) || userId == null) {
            return null;
        }
        return new CapturedRevocation(tenantId(), hash, userId, LocalDateTime.now(clock),
                StringUtils.hasText(reason) ? reason : "LOGOUT");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeCaptured(CapturedRevocation captured) {
        if (captured == null) {
            return;
        }
        UserSession current = userSessionMapper.selectBySessionHash(captured.tenantId(), captured.sessionHash());
        if (current == null || !captured.userId().equals(current.getUserId()) || current.getRevokedAt() != null) {
            return;
        }
        userSessionMapper.revoke(current.getId(), captured.revokedAt(), captured.reason());
    }

    private Long requireUser(Authentication authentication) {
        Long userId = SecurityUtils.currentUserId();
        if (authentication == null || userId == null) {
            throw new BusinessException("認証ユーザーを解決できません");
        }
        return userId;
    }

    private String currentHash(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute(SESSION_HASH_ATTRIBUTE);
    }

    private String sessionHash(String sessionId) {
        return metadataHash(sessionId);
    }

    private String metadataHash(String value) {
        return SecurityHashUtil.sha256(properties.getHashKey() + ":" + (value == null ? "" : value));
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
