package com.ses.service.security;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 再認証のパスワードの失敗を、呼出元の transaction の rollback から分離して確定する（再認証の拒否は例外で rollback されるため、
 * 同じ transaction で数えると回数が残らない。{@code PwaRestoreFailureRecorder} と同じ）。
 */
@Service
@RequiredArgsConstructor
public class PasswordReauthenticationFailureRecorder {

    private final AccountLockService accountLockService;

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void record(Long userId, String tenantId) {
        accountLockService.onLoginFailure(userId, tenantId);
    }
}
