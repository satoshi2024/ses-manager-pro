package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 貸与先の法人範囲検証（外部アカウント assertAssigneeInScope 方式）。
 * 管理者/HRは全法人、それ以外のロールは現在法人だけを許可する。
 */
@ExtendWith(MockitoExtension.class)
class AssetAssigneeValidatorTest {

    @Mock private EngineerMapper engineerMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private LegalEntityContextService legalEntityContextService;
    @Mock private AttendanceScopeMapper attendanceScopeMapper;

    @InjectMocks
    private AssetAssigneeValidator validator;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ReflectionTestUtils.setField(validator, "legalEntityContextService", legalEntityContextService);
        ReflectionTestUtils.setField(validator, "attendanceScopeMapper", attendanceScopeMapper);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String role) {
        SysUser user = new SysUser();
        user.setId(7L);
        user.setTenantId("default");
        user.setUsername("validator-test");
        user.setRole(role);
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)), "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    private Engineer engineer(long id, Long legalEntityId) {
        Engineer engineer = new Engineer();
        engineer.setId(id);
        engineer.setTenantId("default");
        engineer.setLegalEntityId(legalEntityId);
        return engineer;
    }

    @Test
    void 現在法人と異なる法人の要員への貸与は拒否される() {
        loginAs("営業");
        when(engineerMapper.selectByIdForTenant(10L, "default")).thenReturn(engineer(10L, 2L));
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validateAndNormalize("ENGINEER", 10L));
        assertEquals(403, e.getCode());
        assertEquals("ASSIGNEE_SCOPE_MISMATCH", e.getMessageKey());
    }

    @Test
    void 現在法人と同じ法人の要員への貸与は許可される() {
        loginAs("営業");
        when(engineerMapper.selectByIdForTenant(10L, "default")).thenReturn(engineer(10L, 1L));
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);

        assertEquals("ENGINEER", validator.validateAndNormalize("engineer", 10L));
    }

    @Test
    void 法人未設定の旧要員は範囲限定ロールでは拒否されHRでは許可される() {
        when(engineerMapper.selectByIdForTenant(10L, "default")).thenReturn(engineer(10L, null));

        loginAs("営業");
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        assertThrows(BusinessException.class,
                () -> validator.validateAndNormalize("ENGINEER", 10L));

        loginAs("HR");
        when(attendanceScopeMapper.selectAllLegalEntityIds()).thenReturn(List.of(1L, 2L));
        assertEquals("ENGINEER", validator.validateAndNormalize("ENGINEER", 10L));
    }

    @Test
    void 実在しない法人の要員はHRでも拒否される() {
        loginAs("HR");
        when(engineerMapper.selectByIdForTenant(10L, "default")).thenReturn(engineer(10L, 999L));
        when(attendanceScopeMapper.selectAllLegalEntityIds()).thenReturn(List.of(1L, 2L));

        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validateAndNormalize("ENGINEER", 10L));
        assertEquals(403, e.getCode());
    }

    @Test
    void 所属法人が現在法人と異なるユーザーへの貸与は拒否される() {
        loginAs("マネージャー");
        SysUser assignee = new SysUser();
        assignee.setId(20L);
        assignee.setTenantId("default");
        when(sysUserMapper.selectByIdAndTenant(20L, "default")).thenReturn(assignee);
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 12, 13));
        when(attendanceScopeMapper.selectLegalEntityIdsByUser(eq(20L), any()))
                .thenReturn(List.of(2L));

        BusinessException e = assertThrows(BusinessException.class,
                () -> validator.validateAndNormalize("USER", 20L));
        assertEquals(403, e.getCode());
        assertEquals("ASSIGNEE_SCOPE_MISMATCH", e.getMessageKey());
    }

    @Test
    void 所属法人が現在法人に含まれるユーザーへの貸与は許可される() {
        loginAs("マネージャー");
        SysUser assignee = new SysUser();
        assignee.setId(20L);
        assignee.setTenantId("default");
        when(sysUserMapper.selectByIdAndTenant(20L, "default")).thenReturn(assignee);
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 12, 13));
        when(attendanceScopeMapper.selectLegalEntityIdsByUser(eq(20L), any()))
                .thenReturn(List.of(1L));

        assertEquals("USER", validator.validateAndNormalize("USER", 20L));
    }
}
