package com.ses.service.security.impl;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.AccountLockService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * アカウントロックサービス実装。
 * Clockを注入することでテスト時に時刻を制御可能にする。
 */
@Slf4j
@Service
public class AccountLockServiceImpl implements AccountLockService {

    private final SysUserMapper sysUserMapper;
    private final Clock clock;

    /** lockした回数の計数（利用者名・IDを持たない）。未配線なら数えない。 */
    private com.ses.service.security.AuthenticationMetrics authenticationMetrics;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuthenticationMetrics(com.ses.service.security.AuthenticationMetrics authenticationMetrics) {
        this.authenticationMetrics = authenticationMetrics;
    }

    /** 知っている送信元の判定。未配線なら全ての誤りを口座に数える。 */
    private com.ses.service.security.LoginThrottle loginThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(com.ses.service.security.LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    public AccountLockServiceImpl(SysUserMapper sysUserMapper, Clock clock) {
        this.sysUserMapper = sysUserMapper;
        this.clock = clock;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onLoginFailure(String username) {
        SysUser user = sysUserMapper.selectByUsernameForUpdate(username);
        // 照合順序だけで一致した行は、入力された名前の利用者ではない（ENT-AUTH-E2 P2-3）
        recordFailure(user != null && com.ses.service.security.LoginThrottle.sameAccountName(username, user.getUsername()) ? user : null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onLoginFailure(Long userId, String tenantId) {
        recordFailure(sysUserMapper.selectByIdAndTenantForUpdate(userId, tenantId));
    }

    private void recordFailure(SysUser user) {
        if (user == null) {
            return; // 存在しないユーザーは無視（ユーザー列挙対策）
        }
        // 以前にログインに成功した送信元からの誤りは、口座の停止に数えない（送信元×口座の節流が数える。ENT-AUTH-E B11）。知らない送信元
        // からの推測だけを、口座全体で数える
        if (loginThrottle != null && loginThrottle.isKnownSource(user.getId())) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        boolean lockExpired = user.getLockedUntil() != null && !user.getLockedUntil().isAfter(now);
        if (user.getLockedUntil() != null && !lockExpired) {
            return;
        }
        int current = lockExpired ? 0 : (user.getFailedCount() != null ? user.getFailedCount() : 0);
        int next = current + 1;
        if (next >= MAX_FAILED) {
            LocalDateTime lockedUntil = now.plusMinutes(LOCK_MINUTES);
            sysUserMapper.updateLockState(user.getId(), 0, lockedUntil);
            log.warn("アカウントをロックしました: userId={} 解除予定={}", user.getId(), lockedUntil);
            if (authenticationMetrics != null) {
                authenticationMetrics.locked(com.ses.service.security.AuthenticationMetrics.LockKind.PASSWORD);
            }
        } else {
            sysUserMapper.updateLockState(user.getId(), next, null);
        }
    }

    @Override
    public void onLoginSuccess(String username) {
        SysUser user = sysUserMapper.selectByUsername(username);
        if (user == null) {
            return;
        }
        // 失敗回数・ロックをクリア
        if ((user.getFailedCount() != null && user.getFailedCount() > 0) || user.getLockedUntil() != null) {
            sysUserMapper.updateLockState(user.getId(), 0, null);
        }
    }

    @Override
    public void release(Long userId) {
        sysUserMapper.updateLockState(userId, 0, null);
    }
}
