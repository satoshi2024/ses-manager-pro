package com.ses.service.security;

import com.ses.common.util.SecurityUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 利用者管理の外（要員の削除・退社の完了）で停止した利用者の始末（ENT-AUTH-E2 P3-6）。有効な設定コードを終え、信頼した送信元と端末を忘れる。
 * 残すと、後で有効に戻した時に、前に発行したコードがまた使える。呼出元が利用者行を lock している transaction の中で呼ぶ。
 */
@Component
public class AccountCredentialCleanup {

    private final ObjectProvider<UserActivationService> activations;
    private final ObjectProvider<LoginThrottle> loginThrottle;

    public AccountCredentialCleanup(ObjectProvider<UserActivationService> activations, ObjectProvider<LoginThrottle> loginThrottle) {
        this.activations = activations;
        this.loginThrottle = loginThrottle;
    }

    public void onDisabled(Long userId, String reason) {
        Long operatorId = SecurityUtils.currentUserId();
        activations.ifAvailable(service -> service.revokeAll(operatorId, operatorId == null ? null : SecurityUtils.currentUsername(),
                userId, reason));
        loginThrottle.ifAvailable(throttle -> throttle.forgetTrust(userId));
    }
}
