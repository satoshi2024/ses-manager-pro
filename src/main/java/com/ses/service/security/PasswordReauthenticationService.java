package com.ses.service.security;

import com.ses.entity.SysUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * login 済みの利用者の、パスワードによる再認証（給与の本人照会・レポート配信）。login と同じ失敗回数・lock に乗せる（ENT-AUTH-A）:
 * 数えないと、session を奪った者が lock も記録も無くパスワードを総当たりでき、当たったパスワードで login できてしまう。
 *
 * <ul>
 *   <li>lock 中は照合しない（正しいパスワードでも false。呼出元は誤りと同じ応答にする）。</li>
 *   <li>誤りは {@link AccountLockService} に数える（利用者 ID と tenant で。呼出元の rollback に巻き込まれない）。</li>
 *   <li>成功しても失敗回数は消さない（消すのは login だけ。再認証の成功で login の失敗の計数を戻せないようにする）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PasswordReauthenticationService {

    private final PasswordEncoder passwordEncoder;
    private final PasswordReauthenticationFailureRecorder failureRecorder;
    private final Clock clock;

    /**
     * @param user 現在の利用者の行（DB から読んだもの）
     * @return パスワードが一致し、lock 中でなければ true
     */
    public boolean verify(SysUser user, String rawPassword) {
        if (user == null || user.getId() == null || !StringUtils.hasText(user.getPassword()) || rawPassword == null) {
            return false;
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(LocalDateTime.now(clock))) {
            return false;
        }
        if (passwordEncoder.matches(rawPassword, user.getPassword())) {
            return true;
        }
        failureRecorder.record(user.getId(), user.getTenantId());
        return false;
    }
}
