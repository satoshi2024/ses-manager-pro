package com.ses.service.security.impl;

import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.security.impl.LoginDeviceCookies.Device;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1527: 両方の要素を済ませた browser の cookie と、確認コードの省略の同意。 */
class LoginDeviceCookiesTest {

    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");
    private static final long USER_ID = 7;

    private final UserMfaMapper registrations = mock(UserMfaMapper.class);
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final MfaSecurityProperties mfa = new MfaSecurityProperties();
    private LoginDeviceCookies cookies;

    @BeforeEach
    void setUp() {
        mfa.setEncryptionKey("login-device-cookies-test-key-0001");
        SysUser user = new SysUser();
        user.setId(USER_ID);
        user.setUsername("sales");
        when(users.selectByUsername("sales")).thenReturn(user);
        when(registrations.selectDeviceGeneration("default", USER_ID)).thenReturn(3);
        cookies = at(NOW);
    }

    @Test
    void 省略を選んだ時だけ6桁を確かめた日時を持つ() {
        MockHttpServletResponse plain = new MockHttpServletResponse();
        cookies.issue(USER_ID, new MockHttpServletRequest(), plain);
        assertThat(trusted(plain.getCookie("SES_DEVICE")).rememberedAt()).isNull();

        Device remembered = trusted(remembered(3, NOW.minusSeconds(5)));
        assertThat(remembered.rememberedAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(remembered.generation()).isEqualTo(3);
        assertThat(remembered.userId()).isEqualTo(USER_ID);
    }

    /** 配備の前に配った cookie は、回数制限の枠には使えるが、省略の同意とは読まない。 */
    @Test
    void 前の形式のcookieは認めるが省略には使わない() {
        byte[] payload = ByteBuffer.allocate(36).putLong(USER_ID).putInt(3).putLong(NOW.getEpochSecond()).putLong(1).putLong(2).array();
        String version = new MfaKeyMaterial(mfa).currentKeyVersion();
        Device previous = trusted(cookie("d1", version, payload,
                new MfaKeyMaterial(mfa).deviceCookieMac(version, "default", payload)));
        assertThat(previous).isNotNull();
        assertThat(previous.rememberedAt()).isNull();
    }

    /** 形式の版も署名に入っているので、前の形式の署名を新しい形式として（逆も）使えない。 */
    @Test
    void 書き換えた値と形式の版を替えた値は認めない() {
        MfaKeyMaterial keys = new MfaKeyMaterial(mfa);
        String version = keys.currentKeyVersion();
        byte[] payload = ByteBuffer.allocate(44).putLong(USER_ID).putInt(3).putLong(NOW.getEpochSecond())
                .putLong(NOW.getEpochSecond()).putLong(1).putLong(2).array();
        assertThat(trusted(cookie("d2", version, payload, keys.deviceCookieMac("d2", version, "default", payload)))).as("対照").isNotNull();
        assertThat(trusted(cookie("d2", version, payload, keys.deviceCookieMac(version, "default", payload)))).as("d1 の署名").isNull();
        assertThat(trusted(cookie("d1", version, payload, keys.deviceCookieMac(version, "default", payload)))).as("d1 の長さでない").isNull();
        assertThat(trusted(cookie("d3", version, payload, keys.deviceCookieMac("d3", version, "default", payload)))).as("知らない形式").isNull();
        assertThat(trusted(cookie("d2", version, payload, keys.deviceCookieMac("d2", version, "other", payload)))).as("別の tenant").isNull();

        // 省略を選んでいない cookie に、日時を書き足しても認めない
        MockHttpServletResponse plain = new MockHttpServletResponse();
        cookies.issue(USER_ID, new MockHttpServletRequest(), plain);
        String[] parts = plain.getCookie("SES_DEVICE").getValue().split("\\.");
        byte[] forged = Base64.getUrlDecoder().decode(parts[2]);
        ByteBuffer.wrap(forged).putLong(20, NOW.getEpochSecond());
        assertThat(trusted(cookie("d2", version, forged, Base64.getUrlDecoder().decode(parts[3])))).isNull();
        for (String broken : new String[]{"", "d2", "d2..", "d2.v1.!!!.!!!", "d2." + version + ".AAAA.AAAA"}) {
            assertThat(trusted(new Cookie("SES_DEVICE", broken))).as(broken).isNull();
        }
    }

    @Test
    void 版が進んだ端末と登録の無い人と90日を過ぎた端末は認めない() {
        // 完了の前に読んだ版で出すので、間に取り消しが終わっていれば、初めから効かない
        assertThat(trusted(remembered(2, NOW))).isNull();
        Cookie issued = remembered(3, NOW);
        cookies = at(NOW.plus(LoginDeviceCookies.LIFETIME).minusSeconds(1));
        assertThat(trusted(issued)).isNotNull();
        cookies = at(NOW.plus(LoginDeviceCookies.LIFETIME));
        assertThat(trusted(issued)).isNull();
        cookies = at(NOW.minusSeconds(61));
        assertThat(trusted(issued)).as("未来の発行日時").isNull();
        cookies = at(NOW);
        when(registrations.selectDeviceGeneration("default", USER_ID)).thenReturn(4);
        assertThat(trusted(issued)).isNull();
        when(registrations.selectDeviceGeneration("default", USER_ID)).thenReturn(null);
        assertThat(trusted(issued)).isNull();
        cookies.revokeAll(USER_ID);
        verify(registrations).advanceDeviceGeneration("default", USER_ID);
    }

    private LoginDeviceCookies at(Instant instant) {
        return new LoginDeviceCookies(registrations, users, mfa, new OidcSecurityProperties(), Clock.fixed(instant, ZoneOffset.UTC));
    }

    private Cookie remembered(int generation, Instant provedAt) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        cookies.issueRemembered(USER_ID, generation, provedAt, new MockHttpServletRequest(), response);
        Cookie cookie = response.getCookie("SES_DEVICE");
        assertThat(cookie.getMaxAge()).isEqualTo((int) Duration.ofDays(90).toSeconds());
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        return cookie;
    }

    private static Cookie cookie(String format, String version, byte[] payload, byte[] mac) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return new Cookie("SES_DEVICE", format + "." + version + "." + encoder.encodeToString(payload) + "." + encoder.encodeToString(mac));
    }

    private Device trusted(Cookie cookie) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(cookie);
        Device device = cookies.trusted("sales", request);
        assertThat(LoginDeviceCookies.trustedDevice(USER_ID, request)).isEqualTo(device);
        assertThat(LoginDeviceCookies.trustedDevice(USER_ID + 1, request)).isNull();
        return device;
    }
}
