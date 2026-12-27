package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.RememberedDeviceProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
import com.ses.service.security.impl.LoginDeviceCookies;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1527: 確認コードの省略を許す人と日数の、唯一の決め方。 */
class RememberedDevicePolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");

    private final RememberedDeviceProperties properties = new RememberedDeviceProperties();
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final SecondFactorAccess access = mock(SecondFactorAccess.class);
    private final RememberedDevicePolicy policy = new RememberedDevicePolicy(properties, oidc, access,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        oidc.setBreakGlassUsernames(Set.of("emergency"));
        when(access.requirementFor(any())).thenReturn(Requirement.LOCAL_USER);
    }

    @Test
    void 一般の利用者のロールだけが対象で管理者は設定に書いても対象にならない() {
        properties.setRoles(List.of("営業", "HR", "マネージャー", "要員", "管理者"));
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            assertThat(policy.targets(user("user", role))).as(role).isTrue();
        }
        for (String role : new String[]{"管理者", "知らないロール", "", null}) {
            assertThat(policy.targets(user("user", role))).as("%s", role).isFalse();
        }
        assertThat(policy.targets(user("emergency", "営業"))).as("緊急の口座").isFalse();
        assertThat(policy.targets(null)).isFalse();
        assertThat(policy.targets(UsernamePasswordAuthenticationToken.authenticated("name-only", null, List.of()))).isFalse();
    }

    @Test
    void 第二要素がLOCALの一般の利用者として必須の人だけが対象になる() {
        for (Requirement requirement : Requirement.values()) {
            when(access.requirementFor(any())).thenReturn(requirement);
            assertThat(policy.targets(user("user", "営業"))).as("%s", requirement).isEqualTo(requirement == Requirement.LOCAL_USER);
        }
    }

    @Test
    void 機能を止めるかロールを外すと対象が無くなる() {
        properties.setRoles(List.of("HR"));
        assertThat(policy.targets(user("user", "営業"))).isFalse();
        assertThat(policy.targets(user("user", "HR"))).isTrue();
        properties.setRoles(null);
        assertThat(policy.targets(user("user", "HR"))).isFalse();
        properties.setRoles(List.of("HR"));
        properties.setEnabled(false);
        assertThat(policy.targets(user("user", "HR"))).isFalse();
    }

    @Test
    void 日数は1日から30日に収める() {
        for (int[] value : new int[][]{{-1, 1}, {0, 1}, {1, 1}, {30, 30}, {31, 30}, {3650, 30}}) {
            properties.setDays(value[0]);
            assertThat(policy.days()).as("設定=%d", value[0]).isEqualTo(value[1]);
        }
    }

    @Test
    void 確かめた本人の端末だけを最後の6桁から日数の間だけ認める() {
        Authentication sales = user("user", "営業");
        assertThat(policy.rememberedDevice(sales, new MockHttpServletRequest())).as("確かめていない要求").isNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, NOW))).isNotNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, NOW.minus(Duration.ofDays(30)).plusSeconds(1)))).isNotNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, NOW.minus(Duration.ofDays(30))))).as("30日ちょうど").isNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, NOW.plusSeconds(60)))).as("時計のずれ").isNotNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, NOW.plusSeconds(61)))).as("未来の日時").isNull();
        assertThat(policy.rememberedDevice(sales, request(NOW, null))).as("省略を選んでいない").isNull();
        assertThat(policy.rememberedDevice(user("user", "管理者"), request(NOW, NOW))).as("対象でない人").isNull();
        SysUser other = new SysUser();
        other.setId(8L);
        other.setUsername("other");
        other.setRole("営業");
        assertThat(policy.rememberedDevice(authentication(other), request(NOW, NOW))).as("別の人の端末").isNull();
    }

    /** 利用者 7 の cookie を持つ browser の、ログインの試行の前の確認まで済んだ要求。 */
    private MockHttpServletRequest request(Instant now, Instant rememberedAt) {
        SysUser owner = new SysUser();
        owner.setId(7L);
        owner.setUsername("user");
        SysUserMapper users = mock(SysUserMapper.class);
        when(users.selectByUsername("user")).thenReturn(owner);
        UserMfaMapper registrations = mock(UserMfaMapper.class);
        when(registrations.selectDeviceGeneration("default", 7L)).thenReturn(3);
        com.ses.config.MfaSecurityProperties mfa = new com.ses.config.MfaSecurityProperties();
        mfa.setEncryptionKey("remembered-device-policy-test-key-0001");
        LoginDeviceCookies cookies = new LoginDeviceCookies(registrations, users, mfa, oidc, Clock.fixed(now, ZoneOffset.UTC));
        MockHttpServletResponse response = new MockHttpServletResponse();
        if (rememberedAt == null) {
            cookies.issue(7L, new MockHttpServletRequest(), response);
        } else {
            cookies.issueRemembered(7L, 3, rememberedAt, new MockHttpServletRequest(), response);
        }
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(response.getCookies());
        assertThat(cookies.trusted("user", request)).isNotNull();
        return request;
    }

    private static Authentication user(String username, String role) {
        SysUser user = new SysUser();
        user.setId(7L);
        user.setUsername(username);
        user.setRole(role);
        return authentication(user);
    }

    private static Authentication authentication(SysUser user) {
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, List.of(), "default"), null, List.of());
    }
}
