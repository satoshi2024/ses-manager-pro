package com.ses.controller.api;

import com.ses.service.security.AuthorizationService;
import com.ses.service.security.MfaService;
import com.ses.service.security.PermissionGroupManagementService;
import com.ses.service.security.PersistentSessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PermissionGroupApiController.class)
class PermissionGroupApiControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private PermissionGroupManagementService permissionGroupManagementService;
    @MockitoBean private AuthorizationService authorizationService;
    @MockitoBean private MfaService mfaService;
    @MockitoBean private PersistentSessionService persistentSessionService;

    @BeforeEach
    void setUp() {
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
    }

    @Test
    @WithMockUser(roles = "営業")
    void group割当は管理者以外を拒否する() throws Exception {
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq("permission.manage")))
                .thenReturn(false);
        mockMvc.perform(put("/api/permission-groups/users/7").with(csrf())
                        .contentType("application/json")
                        .content("{\"groupIds\":[10]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void group割当はcsrfを必須にする() throws Exception {
        mockMvc.perform(put("/api/permission-groups/users/7")
                        .contentType("application/json")
                        .content("{\"groupIds\":[10]}"))
                .andExpect(status().isForbidden());
    }

    /** ENT-UI-B P3-13: 編集の元の割当の無い要求は、見ていない割当を上書きし得るため拒む（照合は必須）。 */
    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 編集の元の割当の無い要求と空の要素を含む要求を拒む() throws Exception {
        for (String body : java.util.List.of("{\"groupIds\":[10]}", "{\"groupIds\":[10],\"expectedGroupIds\":null}",
                "{\"groupIds\":[10],\"expectedGroupIds\":[null]}", "{\"groupIds\":[null],\"expectedGroupIds\":[20]}", "{}")) {
            mockMvc.perform(put("/api/permission-groups/users/7").with(csrf())
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(permissionGroupManagementService, org.mockito.Mockito.never()).replaceAssignments(any(), any(), any());
        verify(permissionGroupManagementService, org.mockito.Mockito.never()).replaceAssignments(any(), any(), any(), any(), any());
    }

    /** ENT-UI-A 3: 割当の画面は編集の元の割当を送り、照合する方の置換を呼ぶ。 */
    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 編集の元の割当があれば照合する置換を呼ぶ() throws Exception {
        mockMvc.perform(put("/api/permission-groups/users/7").with(csrf())
                        .contentType("application/json")
                        .content("{\"groupIds\":[10],\"expectedGroupIds\":[20]}"))
                .andExpect(status().isOk());

        verify(permissionGroupManagementService).replaceAssignments(
                org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(Set.of(10L)),
                org.mockito.ArgumentMatchers.eq(Set.of(20L)), any(), any());
    }
}
