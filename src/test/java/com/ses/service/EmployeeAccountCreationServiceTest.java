package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 要員アカウントの作成と紐付け（#1601）。 */
class EmployeeAccountCreationServiceTest {

    private final SysUserService users = mock(SysUserService.class);
    private final EngineerAccountLinkService links = mock(EngineerAccountLinkService.class);
    private final OrganizationService organizations = mock(OrganizationService.class);
    private final com.ses.service.security.OrganizationScopeService scope =
            mock(com.ses.service.security.OrganizationScopeService.class);
    private final EmployeeAccountCreationService service = new EmployeeAccountCreationService(users, links,
            organizations, scope, java.time.Clock.fixed(java.time.Instant.parse("2027-01-01T03:00:00Z"), java.time.ZoneId.of("Asia/Tokyo")));

    @Test
    void 作成した利用者の番号で紐付ける() {
        SysUser user = user("要員");
        doAnswer(invocation -> {
            invocation.<SysUser>getArgument(0).setId(77L);
            return null;
        }).when(users).createUser(any(), any());

        service.createLinked(user, 5L, null);

        verify(links).link(eq(5L), eq(77L), any());
    }

    @Test
    void 要員以外のロールは作成も紐付けもしない() {
        assertEquals("error.engineerAccount.roleNotEngineer", assertThrows(BusinessException.class,
                () -> service.createLinked(user("営業"), 5L, null)).getMessageKey());
        verifyNoInteractions(users, links);
    }

    /** 紐付けの失敗をのみ込まず、作成ごと取り消せるように例外のまま返す。 */
    @Test
    void 紐付けの失敗は取引ごと取り消す() throws Exception {
        when(links.link(any(), any(), any()))
                .thenThrow(BusinessException.of("error.engineerAccount.engineerAlreadyLinked"));
        assertThrows(BusinessException.class, () -> service.createLinked(user("要員"), 5L, null));
        Transactional transactional = EmployeeAccountCreationService.class
                .getMethod("createLinked", SysUser.class, Long.class,
                        org.springframework.security.core.Authentication.class)
                .getAnnotation(Transactional.class);
        assertEquals(Exception.class, transactional.rollbackFor()[0]);
    }

    @Test
    void 営業は今日からの主所属を付けて作る() {
        doAnswer(invocation -> {
            invocation.<SysUser>getArgument(0).setId(78L);
            return null;
        }).when(users).createUser(any(), any());

        service.createAffiliated(user("営業"), 9L, null);

        org.mockito.ArgumentCaptor<com.ses.entity.UserOrganization> saved =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.UserOrganization.class);
        verify(organizations).assignUser(saved.capture());
        assertEquals(78L, saved.getValue().getUserId());
        assertEquals(9L, saved.getValue().getOrganizationId());
        assertEquals(1, saved.getValue().getPrimaryFlag());
        assertEquals(java.time.LocalDate.of(2027, 1, 1), saved.getValue().getValidFrom());
    }

    @Test
    void 管理者と要員には主所属を付けて作らない() {
        for (String role : new String[]{"管理者", "要員"}) {
            assertEquals("error.user.organization.roleNotStaff", assertThrows(BusinessException.class,
                    () -> service.createAffiliated(user(role), 9L, null)).getMessageKey());
        }
        verifyNoInteractions(users, organizations);
    }

    private static SysUser user(String role) {
        SysUser user = new SysUser();
        user.setRole(role);
        return user;
    }
}
