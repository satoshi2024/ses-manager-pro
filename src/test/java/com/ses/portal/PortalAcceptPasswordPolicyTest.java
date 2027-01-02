package com.ses.portal;

import com.ses.common.exception.BusinessException;
import com.ses.dto.portal.PortalAcceptInvitationRequest;
import com.ses.mapper.PortalInvitationMapper;
import com.ses.service.portal.impl.PortalAuthServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** #462: 招待受諾で弱いパスワード・72バイト超が招待消費前に拒否されること。 */
class PortalAcceptPasswordPolicyTest {

    private final PortalInvitationMapper invitationMapper = mock(PortalInvitationMapper.class);
    private final PortalAuthServiceImpl service = new PortalAuthServiceImpl(
            mock(com.ses.mapper.PortalUserMapper.class),
            mock(com.ses.mapper.PortalOrganizationMapper.class),
            invitationMapper,
            mock(com.ses.mapper.PortalTermsConsentMapper.class),
            mock(com.ses.mapper.PortalUserPermissionMapper.class),
            mock(com.ses.service.portal.PortalMfaService.class),
            mock(com.ses.service.portal.PortalSessionService.class),
            mock(com.ses.service.SystemConfigService.class),
            mock(com.ses.service.portal.impl.PortalMfaAttemptGuard.class),
            mock(com.ses.config.PortalSecurityProperties.class),
            mock(com.ses.common.util.ClientIpResolver.class),
            mock(com.ses.mapper.PortalPasswordResetMapper.class),
            mock(com.ses.service.portal.PortalPasswordResetService.class),
            mock(com.ses.service.portal.PortalTermsService.class),
            Clock.systemDefaultZone());

    private PortalAcceptInvitationRequest request(String password) {
        PortalAcceptInvitationRequest request = new PortalAcceptInvitationRequest();
        request.setToken("token");
        request.setEmail("user@example.com");
        request.setDisplayName("利用者");
        request.setPassword(password);
        return request;
    }

    @Test
    void weakPasswordsRejectedBeforeInvitationLookup() {
        for (String weak : new String[] {"12345678", "aaaaaaaa", "short1", "onlyletters"}) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> service.acceptInvitation(request(weak), new MockHttpServletRequest()));
            assertEquals("error.passwordPolicy", e.getMessageKey());
        }
        verifyNoInteractions(invitationMapper);
    }

    @Test
    void over72BytesRejectedBeforeInvitationLookup() {
        String longPassword = "a1".repeat(50);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.acceptInvitation(request(longPassword), new MockHttpServletRequest()));
        assertEquals("error.passwordPolicy.tooLong", e.getMessageKey());
        // 全角は1文字3バイトのため、文字数が少なくても72バイト超で拒否される
        String multibyte = "あ".repeat(24) + "a1";
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> service.acceptInvitation(request(multibyte), new MockHttpServletRequest()));
        assertEquals("error.passwordPolicy.tooLong", e2.getMessageKey());
        verifyNoInteractions(invitationMapper);
    }
}
