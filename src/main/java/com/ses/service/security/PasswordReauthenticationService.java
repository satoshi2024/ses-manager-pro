package com.ses.service.security;

import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.entity.SysUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * login 済みの利用者の、パスワードによる再認証（給与の本人照会・レポート配信・本人のパスワードの変更）。パスワードが login に使える利用者
 * （{@link LocalPasswordLoginPolicy#isPasswordUsableForLogin}）は、login と同じ失敗回数・lock に乗せる（ENT-AUTH-A）: 数えないと、
 * session を奪った者が lock も記録も無くパスワードを総当たりでき、当たったパスワードで login できてしまう。
 *
 * <ul>
 *   <li>lock 中は照合しない（正しいパスワードでも false。呼出元は誤りと同じ応答にする）。</li>
 *   <li>誤りは {@link AccountLockService} に数える（利用者 ID と tenant で）。</li>
 *   <li>成功しても失敗回数は消さない（消すのは login だけ。再認証の成功で login の失敗の計数を戻せないようにする）。</li>
 *   <li>パスワードが login に使えない利用者（OIDC だけの環境の OIDC の利用者）は、数えず lock も見ずに比べるだけ（従来どおり。
 *       review P2-2）。数えると、本人の再認証の誤りが lock を見る認可の判定（機能の開放・privacy・integration hub）を妨げる。</li>
 * </ul>
 *
 * <p><b>transaction の中から呼ばない</b>（review P2-1）。呼出元の transaction の中で数えると、拒否の rollback で回数が消えるか、別の
 * transaction にすれば1要求が接続を2本持ち、pool の大きさを超える並行の誤りで全ての接続が互いを待って詰まる。照合と計数の間に接続を
 * 持ち続けないよう、呼出元は照合が済んでから更新の transaction を始める（{@code PasswordReauthenticationCallerTest} が固定する）。
 */
@Service
@RequiredArgsConstructor
public class PasswordReauthenticationService {

    private final PasswordEncoder passwordEncoder;
    private final AccountLockService accountLockService;
    private final LocalPasswordLoginPolicy localPasswordLoginPolicy;
    private final Clock clock;

    /** 照合の前の節流と、知っている送信元の判定。未配線（単体の生成）なら使わない。 */
    private LoginThrottle loginThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    /**
     * 再認証のパスワードを確かめる。誤りは（数える利用者なら）失敗回数に数える。
     *
     * @param user 現在の利用者の行（DB から読んだもの）
     * @return パスワードが一致し、（lock を見る利用者なら）lock 中でなければ true
     */
    public boolean verify(SysUser user, String rawPassword) {
        if (user == null || user.getId() == null
                || !localPasswordLoginPolicy.isPasswordUsableForLogin(user.getUsername())) {
            return matches(user, rawPassword);
        }
        jakarta.servlet.http.HttpServletRequest request = loginThrottle == null ? null : LoginThrottle.currentRequest();
        boolean knownSource = request != null && loginThrottle.isKnownSource(user.getId(), request);
        if (!knownSource && user.getLockedUntil() != null && user.getLockedUntil().isAfter(LocalDateTime.now(clock))) {
            return false;
        }
        // 照合の前に1回分を払う（ENT-AUTH-E C1）。上限の間は、誤りと同じ応答になる
        String account = "user:" + user.getId();
        if (request != null && !loginThrottle.tryAcquire(LoginThrottle.Kind.REAUTH, account, request)) {
            return false;
        }
        if (matches(user, rawPassword)) {
            if (request != null) {
                loginThrottle.succeed(LoginThrottle.Kind.REAUTH, account, request);
            }
            return true;
        }
        if (StringUtils.hasText(user.getPassword()) && rawPassword != null) {
            accountLockService.onLoginFailure(user.getId(), user.getTenantId());
        }
        return false;
    }

    /** 比べるだけ（数えず、lock も見ない）。 */
    public boolean matches(SysUser user, String rawPassword) {
        return user != null && StringUtils.hasText(user.getPassword()) && rawPassword != null
                && passwordEncoder.matches(rawPassword, user.getPassword());
    }
}
