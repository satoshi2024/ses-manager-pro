package com.ses.service.portal.impl;

import com.ses.config.MfaSecurityProperties;
import com.ses.mapper.PortalUserMapper;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** #655 portal MFA の otpauth URI。form の {@code +} は認証アプリが空白に戻さずそのまま表示する。 */
class PortalMfaOtpauthUriTest {

    @Test
    void issuerとラベルの空白は百分率表記になり本物のプラスと区別できる() {
        MfaSecurityProperties properties = new MfaSecurityProperties();
        var service = new PortalMfaServiceImpl(mock(PortalUserMapper.class), properties, Clock.systemUTC());

        String uri = service.otpauthUri("taro+portal@example.invalid", "JBSWY3DPEHPK3PXP");

        assertThat(uri).startsWith("otpauth://totp/SES%20Manager%20Pro%3A")
                .contains("&issuer=SES%20Manager%20Pro&")
                .contains("taro%2Bportal%40example.invalid")
                .doesNotContain("+");
        String label = uri.substring("otpauth://totp/".length(), uri.indexOf('?'));
        assertThat(URLDecoder.decode(label, StandardCharsets.UTF_8))
                .isEqualTo("SES Manager Pro:taro+portal@example.invalid");
    }
}
