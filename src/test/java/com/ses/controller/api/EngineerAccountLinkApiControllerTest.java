package com.ses.controller.api;

import com.ses.config.LoginUser;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.service.EngineerAccountLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 紐付け候補APIのテスト。
 *
 * <p>候補0件のとき、以前は空配列を返すだけで理由が分からず、画面は空のドロップダウンを
 * 出して黙って失敗していた。3条件のどれで落ちたかが {@code emptyReason} に出ることを固定する。
 */
@WebMvcTest(EngineerAccountLinkApiController.class)
class EngineerAccountLinkApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EngineerAccountLinkService linkService;
    @MockitoBean
    private com.ses.mapper.SysUserMapper sysUserMapper;
    @MockitoBean
    private com.ses.service.security.PersistentSessionService persistentSessionService;
    @MockitoBean
    private com.ses.service.security.AuthorizationService authorizationService;
    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;

    @BeforeEach
    void allowMockMvcSessions() {
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(linkService.findLinkedUserIds(any())).thenReturn(java.util.Set.of());
        when(tenantOwnershipResolver.selectEngineer(anyString(), any())).thenReturn(new Engineer());
    }

    private static SysUser user(Long id, String name, int status) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole("要員");
        u.setStatus(status);
        u.setTenantId("default");
        return u;
    }

    private RequestPostProcessor administrator() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword("password");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @Test
    void candidates_要員ロールのユーザーが1件も無ければ理由を返す() throws Exception {
        when(sysUserMapper.selectByRoleAndTenant(anyString(), anyString())).thenReturn(List.of());

        mockMvc.perform(get("/api/engineers/1/account-link/candidates").with(administrator()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidates").isEmpty())
                .andExpect(jsonPath("$.data.emptyReason").value("NO_ENGINEER_ROLE_USER"));
    }

    @Test
    void candidates_要員ロールが全員無効なら理由を分けて返す() throws Exception {
        when(sysUserMapper.selectByRoleAndTenant(anyString(), anyString())).thenReturn(List.of(user(10L, "eng1", 0)));

        mockMvc.perform(get("/api/engineers/1/account-link/candidates").with(administrator()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidates").isEmpty())
                .andExpect(jsonPath("$.data.emptyReason").value("ALL_INACTIVE"));
    }

    @Test
    void candidates_有効な要員が全員紐付け済みなら理由を分けて返す() throws Exception {
        when(sysUserMapper.selectByRoleAndTenant(anyString(), anyString())).thenReturn(List.of(user(10L, "eng1", 1)));
        when(linkService.findLinkedUserIds(any())).thenReturn(java.util.Set.of(10L));

        mockMvc.perform(get("/api/engineers/1/account-link/candidates").with(administrator()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidates").isEmpty())
                .andExpect(jsonPath("$.data.emptyReason").value("ALL_LINKED"));
    }

    @Test
    void candidates_退社済み要員は候補を出さずRESIGNEDを返す() throws Exception {
        // #767: 候補が存在しても、退社者には紐付けUIの選択肢を出さない。
        Engineer resigned = new Engineer();
        resigned.setResignedAt(java.time.LocalDate.of(2026, 12, 20));
        when(tenantOwnershipResolver.selectEngineer(anyString(), any())).thenReturn(resigned);
        when(sysUserMapper.selectByRoleAndTenant(anyString(), anyString())).thenReturn(List.of(user(10L, "eng1", 1)));

        mockMvc.perform(get("/api/engineers/1/account-link/candidates").with(administrator()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidates").isEmpty())
                .andExpect(jsonPath("$.data.emptyReason").value("RESIGNED"));
    }

    @Test
    void candidates_未紐付けの有効な要員は候補になりemptyReasonはnull() throws Exception {
        when(sysUserMapper.selectByRoleAndTenant(anyString(), anyString())).thenReturn(List.of(user(10L, "eng1", 1), user(11L, "eng2", 0)));

        mockMvc.perform(get("/api/engineers/1/account-link/candidates").with(administrator()))
                .andExpect(status().isOk())
                // 無効ユーザー(eng2)は候補に含めない。
                .andExpect(jsonPath("$.data.candidates.length()").value(1))
                .andExpect(jsonPath("$.data.candidates[0].username").value("eng1"))
                .andExpect(jsonPath("$.data.emptyReason").doesNotExist());
    }
}
