package com.ses.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 永続sessionのidle/max lifetimeと同時session上限。 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.session")
public class PersistentSessionProperties {

    private boolean enabled = true;
    private int idleTimeoutMinutes = 30;
    /** ログインの方式が LOCAL の一般の利用者（管理者・予約の口座を除く）の idle の長さ（分。{@code SessionIdlePolicy}）。 */
    private int employeeIdleTimeoutMinutes = 120;
    private int maxLifetimeHours = 12;
    private int maxConcurrentSessions = 5;
    /** 永続metadata未追跡のsessionを許可するのは移行期間の開発環境だけに限定する。 */
    private boolean allowUntrackedSessions = true;
    private String hashKey = "dev-only-change-this-session-key";
}
