package com.ses.service.security;

import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.RememberedDeviceProperties;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
import com.ses.service.security.impl.LoginDeviceCookies;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 「この端末では確認コードを省略する」を、誰に・どの端末に許すかの、唯一の決め方（#1527）。画面の checkbox・印を受けるか・次のログインで
 * 省略するかは、全てここで決める。確かめられない時は「許さない」（今までどおり6桁を求める）。
 *
 * <ul>
 *   <li>対象は、第二要素が {@link Requirement#LOCAL_USER} として必須の人（LOCAL の方式の一般の利用者）のうち、設定のロールの人だけ。
 *       管理者・緊急の口座・初期管理者は、設定に依らず対象にしない。</li>
 *   <li>日数は、最後に6桁を確かめた時から server の時計で数える（cookie の寿命では判定しない。パスワードだけのログインでは延びない）。</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(RememberedDeviceProperties.class)
public class RememberedDevicePolicy {

    /** 未来の日時の印を受ける幅（複数の task の時計のずれ）。 */
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    private final RememberedDeviceProperties properties;
    private final OidcSecurityProperties oidcProperties;
    private final SecondFactorAccess secondFactorAccess;
    private final Clock clock;

    public RememberedDevicePolicy(RememberedDeviceProperties properties, OidcSecurityProperties oidcProperties,
                                  SecondFactorAccess secondFactorAccess, Clock clock) {
        this.properties = properties;
        this.oidcProperties = oidcProperties;
        this.secondFactorAccess = secondFactorAccess;
        this.clock = clock;
    }

    /** 省略してよい日数（画面の文言と判定で同じ値を使う）。 */
    public int days() {
        return Math.max(1, Math.min(RememberedDeviceProperties.MAX_DAYS, properties.getDays()));
    }

    /** 省略を選べる人か。 */
    public boolean targets(Authentication authentication) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        if (!properties.isEnabled() || principal == null || AuthenticationSubjects.isFederated(authentication)
                || LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, principal.getUsername())) {
            return false;
        }
        String role = principal.getSysUser().getRole();
        return role != null && SessionIdlePolicy.EMPLOYEE_ROLES.contains(role) && properties.getRoles() != null
                && properties.getRoles().contains(role)
                && secondFactorAccess.requirementFor(authentication) == Requirement.LOCAL_USER;
    }

    /**
     * この要求の browser が、本人が省略を選んだ、期限の内の端末なら、その端末（そうでなければ null）。署名・利用者・版は
     * {@link LoginDeviceCookies} がログインの試行の前に確かめている（確かめていない要求では null）。版とロールは、利用者の行を lock した後に
     * もう一度確かめる（{@link PersistentSessionService#registerRememberedDevice}）。
     */
    public LoginDeviceCookies.Device rememberedDevice(Authentication authentication, HttpServletRequest request) {
        if (!targets(authentication)) {
            return null;
        }
        LoginDeviceCookies.Device device = LoginDeviceCookies.trustedDevice(AuthenticationSubjects.userId(authentication), request);
        return device != null && isWithinDays(device.rememberedAt()) ? device : null;
    }

    private boolean isWithinDays(Instant rememberedAt) {
        Instant now = Instant.now(clock);
        return rememberedAt != null && !rememberedAt.isAfter(now.plus(CLOCK_SKEW))
                && rememberedAt.plus(Duration.ofDays(days())).isAfter(now);
    }
}
