package com.ses.oneonone;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.EngineerSales;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.OneOnOneRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerSalesService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.oneonone.impl.OneOnOneRequestServiceImpl;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** #490: 相手候補は担当営業・HR・上長だけを返し、無関係なマネージャーを含めない。 */
@ExtendWith(MockitoExtension.class)
class OneOnOneCounterpartCandidatesTest {

    @Mock private OneOnOneRequestMapper oneOnOneMapper;
    @Mock private EngineerMapper engineerMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private UserOrganizationMapper userOrganizationMapper;
    @Mock private EngineerAccountLinkService accountLinkService;
    @Mock private EngineerSalesService engineerSalesService;
    @Mock private OrganizationScopeService organizationScopeService;
    @Mock private AuthorizationService authorizationService;
    @Mock private DocumentService documentService;

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private SysUser user(Long id, String name, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId("default");
        user.setRealName(name);
        user.setRole(role);
        user.setStatus(1);
        return user;
    }

    @Test
    void 候補は担当営業とHRと直属上長のみ() {
        AccountingTenantContextHolder.setTenantId("default");
        EngineerSales assignment = new EngineerSales();
        assignment.setEngineerId(42L);
        assignment.setSalesUserId(11L);
        when(engineerSalesService.list(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class))).thenReturn(List.of(assignment));
        when(sysUserMapper.selectById(11L)).thenReturn(user(11L, "営業 太郎", "営業"));
        SysUser hr = user(12L, "人事 花子", "HR");
        SysUser manager = user(13L, "上長 次郎", "マネージャー");
        SysUser otherManager = user(14L, "無関係 三郎", "マネージャー");
        when(sysUserMapper.selectList(any())).thenReturn(List.of(hr), List.of(manager, otherManager));

        Engineer engineer = new Engineer();
        engineer.setId(42L);
        engineer.setOrganizationId(100L);
        when(engineerMapper.selectById(42L)).thenReturn(engineer);
        EngineerAccountLink link = new EngineerAccountLink();
        link.setEngineerId(42L);
        link.setSysUserId(99L);
        when(accountLinkService.findByEngineerId(42L)).thenReturn(link);
        UserOrganization direct = new UserOrganization();
        direct.setUserId(99L);
        direct.setManagerUserId(13L);
        when(userOrganizationMapper.selectActiveByManagerUserId(eq(13L), any())).thenReturn(List.of(direct));
        when(userOrganizationMapper.selectActiveByManagerUserId(eq(14L), any())).thenReturn(List.of());
        when(userOrganizationMapper.selectPrimaryOrganizationId(eq(14L), any())).thenReturn(200L);

        OneOnOneRequestServiceImpl service = new OneOnOneRequestServiceImpl(oneOnOneMapper, engineerMapper,
                sysUserMapper, userOrganizationMapper, accountLinkService, engineerSalesService,
                organizationScopeService, authorizationService, documentService, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-13T03:00:00Z"), ZoneId.of("Asia/Tokyo")));

        var candidates = service.counterpartCandidates(42L);
        assertEquals(List.of(11L, 12L, 13L), candidates.stream().map(c -> c.userId()).toList());
        assertEquals(List.of("営業", "HR", "マネージャー"), candidates.stream().map(c -> c.role()).toList());
    }

    /** #1597: 管理側の登録は、自分の閲覧範囲の要員だけ。営業は自分が相手の時だけ。 */
    @Test
    void 管理側の登録は範囲外の要員と他人名義の営業を拒否する() {
        OneOnOneRequestServiceImpl service = new OneOnOneRequestServiceImpl(oneOnOneMapper, engineerMapper,
                sysUserMapper, userOrganizationMapper, accountLinkService, engineerSalesService,
                organizationScopeService, authorizationService, documentService, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-13T03:00:00Z"), ZoneId.of("Asia/Tokyo")));
        List<java.time.LocalDate> dates = List.of(java.time.LocalDate.of(2026, 12, 20));
        try {
            login(13L, "マネージャー");
            when(organizationScopeService.hasFullAccess()).thenReturn(false);
            when(organizationScopeService.allowedEngineerIds(any())).thenReturn(java.util.Set.of(42L));
            assertEquals(404, org.junit.jupiter.api.Assertions.assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.createByManagement(43L, 13L, dates)).getCode());
            assertEquals(404, org.junit.jupiter.api.Assertions.assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.counterpartCandidatesForManagement(43L)).getCode());

            login(11L, "営業");
            EngineerSales assignment = new EngineerSales();
            assignment.setEngineerId(42L);
            assignment.setSalesUserId(11L);
            when(engineerSalesService.list(any(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class)))
                    .thenReturn(List.of(assignment));
            when(engineerMapper.selectById(42L)).thenReturn(new Engineer());
            assertEquals("error.oneOnOne.notCounterpart", org.junit.jupiter.api.Assertions.assertThrows(
                    com.ses.common.exception.BusinessException.class,
                    () -> service.createByManagement(42L, 12L, dates)).getMessageKey());
            org.mockito.Mockito.verify(oneOnOneMapper, org.mockito.Mockito.never())
                    .insert(any(com.ses.entity.OneOnOneRequest.class));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void login(Long id, String role) {
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(user(id, "利用者", role),
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)), "default");
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        principal, null, principal.getAuthorities()));
    }
}
