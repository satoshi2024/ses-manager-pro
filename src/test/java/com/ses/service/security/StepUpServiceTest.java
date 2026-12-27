package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 直前の確認（step-up）が、session の強さごとに何を求めるか。 */
class StepUpServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");

    private final MfaService mfaService = mock(MfaService.class);
    private final StepUpService service = new StepUpService(new SessionAuthenticationAssuranceResolver(), mfaService,
            Clock.fixed(NOW, ZoneOffset.UTC));

    /** #1527: 覚えた端末の session は、確かめたばかりの日時を持っていても断らず、必ず6桁を求める。 */
    @Test
    void 覚えた端末のsessionには確認コードの入力を求める() {
        MockHttpServletRequest remembered = request(MfaEvidenceMethod.REMEMBERED_DEVICE);
        assertThatThrownBy(() -> service.requireRecentTotp(sales(), remembered)).isInstanceOf(StepUpRequiredException.class);
        assertThatThrownBy(() -> service.requireForAuthenticatorChange(sales(), remembered)).isInstanceOf(StepUpRequiredException.class);
        assertThatCode(() -> service.requireRecentTotp(sales(), request(MfaEvidenceMethod.TOTP))).doesNotThrowAnyException();

        when(mfaService.restrictedUntil(7L)).thenReturn(LocalDateTime.of(2026, 12, 28, 0, 0));
        assertThatThrownBy(() -> service.requireRecentTotp(sales(), remembered)).as("確かめても使えない人には、入力を求めない")
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
    }

    @Test
    void 回復コードと証拠の無いsessionは断る() {
        assertThatThrownBy(() -> service.requireRecentTotp(sales(), request(MfaEvidenceMethod.RECOVERY_CODE)))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.recoverySession");
        assertThatThrownBy(() -> service.requireRecentTotp(sales(), request(null)))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.reauthenticationRequired");
    }

    private static MockHttpServletRequest request(MfaEvidenceMethod method) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (method != null) {
            request.getSession(true).setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                    new MfaSessionEvidence(7L, "default", method, NOW));
        }
        return request;
    }

    private static Authentication sales() {
        SysUser user = new SysUser();
        user.setId(7L);
        user.setUsername("sales");
        user.setRole("営業");
        user.setTenantId("default");
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, List.of(), "default"), null, List.of());
    }
}
