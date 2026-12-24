package com.ses.service.portal.impl;

import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalUser;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.service.portal.PortalMailService;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1203: ポータルお知らせメールは同日でも対象が違えば送り、差戻しの出し直しも送る。
 * 以前は同一組織×種別×日で抑止され、2件目が届かなかった。
 */
class PortalNotificationSecondMailTest {

    private PortalNotificationServiceImpl service(PortalMailService mail) {
        PortalOrganizationMapper orgMapper = mock(PortalOrganizationMapper.class);
        PortalUserMapper userMapper = mock(PortalUserMapper.class);
        MessageSource messages = mock(MessageSource.class);
        PortalOrganization org = new PortalOrganization();
        org.setId(9L);
        when(orgMapper.selectByCustomerId(1L)).thenReturn(org);
        when(orgMapper.selectByBpCompanyId(2L)).thenReturn(org);
        PortalUser user = new PortalUser();
        user.setEmail("portal-user@example.com");
        user.setStatus("ACTIVE");
        user.setNotifyEmail(1);
        user.setPortalOrgId(9L);
        when(userMapper.selectList(any())).thenReturn(List.of(user));
        when(messages.getMessage(anyString(), any(), any())).thenReturn("件名・本文");
        return new PortalNotificationServiceImpl(orgMapper, userMapper, mail, messages);
    }

    @Test
    void 同じ日に別の対象の検収を提出しても2通送られる() {
        PortalMailService mail = mock(PortalMailService.class);
        PortalNotificationServiceImpl service = service(mail);

        service.notifyCustomerOrganization(1L, "ACCEPTANCE_SUBMITTED",
                "portal.notification.acceptanceSubmitted.subject",
                "portal.notification.acceptanceSubmitted.body",
                new Object[]{"2026-11"}, "/portal/customer");
        service.notifyCustomerOrganization(1L, "ACCEPTANCE_SUBMITTED",
                "portal.notification.acceptanceSubmitted.subject",
                "portal.notification.acceptanceSubmitted.body",
                new Object[]{"2026-12"}, "/portal/customer");

        verify(mail, times(2)).sendNotification(eq("portal-user@example.com"),
                anyString(), anyString(), eq("/portal/customer"));
    }

    @Test
    void 差戻しを直して同じ対象を出し直しても送られる() {
        PortalMailService mail = mock(PortalMailService.class);
        PortalNotificationServiceImpl service = service(mail);

        service.notifyCustomerOrganization(1L, "ACCEPTANCE_SUBMITTED",
                "portal.notification.acceptanceSubmitted.subject",
                "portal.notification.acceptanceSubmitted.body",
                new Object[]{"2026-12"}, "/portal/customer");
        service.notifyCustomerOrganization(1L, "ACCEPTANCE_REJECTED",
                "portal.notification.acceptanceRejected.subject",
                "portal.notification.acceptanceRejected.body",
                new Object[]{"2026-12"}, "/portal/customer");
        service.notifyCustomerOrganization(1L, "ACCEPTANCE_SUBMITTED",
                "portal.notification.acceptanceSubmitted.subject",
                "portal.notification.acceptanceSubmitted.body",
                new Object[]{"2026-12"}, "/portal/customer");

        verify(mail, times(3)).sendNotification(eq("portal-user@example.com"),
                anyString(), anyString(), eq("/portal/customer"));
    }

    @Test
    void BP注文書の発行と差し替えでも送られる() {
        PortalMailService mail = mock(PortalMailService.class);
        PortalNotificationServiceImpl service = service(mail);

        service.notifyBpOrganization(2L, "BP_ORDER_ISSUED",
                "portal.notification.bpOrderIssued.subject",
                "portal.notification.bpOrderIssued.body",
                new Object[]{"PO-2026-0001", 1}, "/portal/bp");
        service.notifyBpOrganization(2L, "BP_ORDER_ISSUED",
                "portal.notification.bpOrderIssued.subject",
                "portal.notification.bpOrderIssued.body",
                new Object[]{"PO-2026-0001", 2}, "/portal/bp");

        verify(mail, times(2)).sendNotification(eq("portal-user@example.com"),
                anyString(), anyString(), eq("/portal/bp"));
    }
}
