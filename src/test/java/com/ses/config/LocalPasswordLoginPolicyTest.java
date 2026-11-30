package com.ses.config;

import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内部利用者のパスワードの判定の部品（ENT-AUTH-A2 review P2-2・P3-9）。login の入口の判定と「パスワードが login に使えるか」の判定が
 * ずれないこと（入口が照合へ進める利用者は、必ず「使える」＝数える・lock を見る・session を失効させる対象）を固定する。
 */
class LocalPasswordLoginPolicyTest {

    private static final String BREAK_GLASS = "bg-operator";
    private static final List<String> USERNAMES = List.of("ops-admin", "BG-Operator", BREAK_GLASS, " bg-operator ", "admin",
            "ADMIN", " admin", "ａｄｍｉｎ", "admın", "administrator");

    @Test
    void OIDCだけの環境ではbreak_glassと初期管理者のパスワードだけがloginに使える() {
        LocalPasswordLoginPolicy policy = policy(false, null);

        assertThat(policy.isPasswordUsableForLogin("ops-admin")).isFalse();
        assertThat(policy.isPasswordUsableForLogin(null)).isFalse();
        assertThat(policy.isPasswordUsableForLogin("admın")).isFalse();
        assertThat(policy.isPasswordUsableForLogin("administrator")).isFalse();
        for (String usable : List.of(BREAK_GLASS, "BG-Operator", " bg-operator ", "admin", "ADMIN", " admin")) {
            assertThat(policy.isPasswordUsableForLogin(usable)).as(usable).isTrue();
        }
    }

    @Test
    void 通常のlocal_loginが有効なら全員のパスワードがloginに使える() {
        LocalPasswordLoginPolicy policy = policy(true, null);

        for (String username : USERNAMES) {
            assertThat(policy.isPasswordUsableForLogin(username)).as(username).isTrue();
        }
    }

    /** 入口が照合へ進める利用者は、必ず「使える」。逆（使えるが今は許可が無い）はあり得る。 */
    @Test
    void 照合へ進める利用者は必ずパスワードがloginに使える利用者である() {
        int permitted = 0;
        for (boolean localLoginEnabled : new boolean[] {true, false}) {
            for (ProductionBootstrapMode mode : new ProductionBootstrapMode[] {null, mode(true, true), mode(true, false),
                    mode(false, false)}) {
                LocalPasswordLoginPolicy policy = policy(localLoginEnabled, mode);
                for (String input : USERNAMES) {
                    for (String stored : List.of("ops-admin", BREAK_GLASS, "admin")) {
                        for (boolean breakGlassAllowed : new boolean[] {true, false}) {
                            // break-glass の許可は、入力名・行の名前とも break-glass 名の時にしか出ない（BreakGlassServiceImpl）
                            if (breakGlassAllowed && !(BREAK_GLASS.equals(stored)
                                    && input.trim().equalsIgnoreCase(BREAK_GLASS))) {
                                continue;
                            }
                            SysUser user = user(stored);
                            if (policy.isLoginPermitted(input, user, breakGlassAllowed)) {
                                permitted++;
                                assertThat(policy.isPasswordUsableForLogin(stored))
                                        .as("local=%s input=%s stored=%s", localLoginEnabled, input, stored).isTrue();
                            }
                        }
                    }
                }
            }
        }
        assertThat(permitted).as("許可の例が1つも無い（走査の空振り）").isPositive();
    }

    private static LocalPasswordLoginPolicy policy(boolean localLoginEnabled, ProductionBootstrapMode mode) {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setLocalLoginEnabled(localLoginEnabled);
        properties.setBreakGlassUsernames(Set.of(BREAK_GLASS));
        LocalPasswordLoginPolicy policy = new LocalPasswordLoginPolicy(properties);
        if (mode != null) {
            policy.setProductionBootstrapMode(mode);
        }
        return policy;
    }

    private static ProductionBootstrapMode mode(boolean production, boolean enabled) {
        ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
        properties.setEnabled(enabled);
        properties.setExpiresAt("2026-11-13T20:00:00+09:00");
        ProductionBootstrapMode mode = new ProductionBootstrapMode(properties, production,
                Clock.fixed(Instant.parse("2026-11-13T09:00:00Z"), ZoneOffset.UTC),
                ProductionBootstrapModeTest.notCompletedLatch());
        mode.validateAtStartup();
        return mode;
    }

    private static SysUser user(String username) {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }
}
