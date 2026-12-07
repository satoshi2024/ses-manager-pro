package com.ses.config;

import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaService;
import com.ses.service.security.PersistentSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T017: 実SecurityFilterChainでbreak-glass画面が発行するrequest列を固定する。 */
@SpringBootTest(properties = "app.security.oidc.break-glass-usernames=BG-01")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BreakGlassFilterChainIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BreakGlassIncidentMapper incidentMapper;
    @MockitoBean
    private PersistentSessionService persistentSessionService;
    @MockitoBean
    private MfaService mfaService;
    @MockitoBean
    private AuditLogService auditLogService;

    @Test
    void mfaPageからdashboardまで静的resourceを許可し通知pollingを生成しない() throws Exception {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(activeIncident());
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        MockHttpSession session = boundSession();
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(com.ses.service.security.SecondFactorPending.SESSION_ATTRIBUTE,
                new com.ses.service.security.SecondFactorPending(1L, java.time.Instant.now().plusSeconds(600)));

        mockMvc.perform(get("/mfa/challenge").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk())
                // 第二要素の画面は layout/base を使わない独立の layout（ENT-AUTH-D D1）。通知などの背後の要求を出さない
                .andExpect(content().string(containsString("/js/modules/mfa.js")))
                .andExpect(content().string(not(containsString("/js/common.js"))))
                .andExpect(content().string(not(containsString("id=\"notification-list\""))));

        mockMvc.perform(get("/css/common.css").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/security/mfa/status").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk());

        markSecondFactorCompleted(session);
        mockMvc.perform(get("/dashboard").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"notification-list\""))));

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
    }

    /**
     * R07-P1-01修正: scope外の通知API直接要求はsessionを失効させず403と必備監査のみ返す。
     * （従来は失効させていたが、IdP停止中にセッションが破壊される問題を防ぐため403化へ移行した）。
     */
    @Test
    void dashboardScopeで通知Apiを直接要求すると失効せず403と必備監査を返す() throws Exception {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(activeIncident());
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        mockMvc.perform(get("/api/notifications")
                        .session(boundSession()).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
        verify(auditLogService).recordRequired(eq("BG-01"), eq("GET"), eq("/api/notifications"), eq(403), eq("BREAK_GLASS_SCOPE_VIOLATION"), eq(false));
    }

    @Test
    void engineerListScopeで業務画面到達と受動APIの403保護とsession維持を確認する() throws Exception {
        BreakGlassIncident incident = activeIncident();
        incident.setAllowedActions("engineer.view");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        MockHttpSession session = boundSession();
        markSecondFactorCompleted(session);

        // engineer/list 画面到達は許可される
        mockMvc.perform(get("/engineer/list").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk());

        // 受動API（autocomplete/skill-tags）はscope外のため403を返すが、sessionは維持される
        mockMvc.perform(get("/api/autocomplete/organizations").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        mockMvc.perform(get("/api/skill-tags").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden());

        // scope外の更新系（DELETE）も403となり、かつsessionは失効しない
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/engineers/1")
                        .session(session).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden());

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
        verify(auditLogService).recordRequired(eq("BG-01"), eq("GET"), eq("/api/autocomplete/organizations"), eq(403), eq("BREAK_GLASS_SCOPE_VIOLATION"), eq(false));
    }

    @Test
    void contractListScopeで業務画面到達と受動APIの403保護とsession維持を確認する() throws Exception {
        BreakGlassIncident incident = activeIncident();
        incident.setAllowedActions("contract.view");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        MockHttpSession session = boundSession();
        markSecondFactorCompleted(session);

        mockMvc.perform(get("/contract/list").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/notifications").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
    }

    @Test
    void projectListScopeで業務画面到達と受動APIの403保護とsession維持を確認する() throws Exception {
        BreakGlassIncident incident = activeIncident();
        incident.setAllowedActions("project.view");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        MockHttpSession session = boundSession();
        markSecondFactorCompleted(session);

        mockMvc.perform(get("/project/list").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/notifications").session(session).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
    }

    @Test
    void 未知Apiと未知pageはfullChainでもfailClosedにする() throws Exception {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(activeIncident());
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        mockMvc.perform(get("/api/future-sensitive")
                        .session(boundSession()).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/future-sensitive")
                        .session(boundSession()).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden());
    }

    @Test
    void tenant欠落breakGlass主体はtenantFilter到達前に403になる() throws Exception {
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("BG-01");
        user.setRole("管理者");
        user.setStatus(1);
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        LoginUser principal = new LoginUser(user, authorities);

        mockMvc.perform(get("/dashboard").session(boundSession())
                        .with(authentication(new UsernamePasswordAuthenticationToken(principal, null, authorities))))
                .andExpect(status().isForbidden());
        verify(incidentMapper, never()).selectByIdAndTenant(any(), any());
    }

    /** D1 review P2-1: 初回パスワード変更が必要なbreak-glass sessionだけ、scope外でも変更画面を開ける。 */
    @Test
    void 変更要求のあるbreakGlass_sessionは変更画面を開け要求が無ければscope違反にする() throws Exception {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(activeIncident());
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);

        MockHttpSession required = boundSession();
        markSecondFactorCompleted(required);
        required.setAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
        mockMvc.perform(get("/password/change").session(required).with(breakGlassAuthentication()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"password-change-form\"")));
        // 変更前の他画面は変更画面へ誘導される（scopeのdashboard.viewは通過した上でPasswordChangeEnforcementFilterが止める）
        mockMvc.perform(get("/dashboard").session(required).with(breakGlassAuthentication()))
                .andExpect(status().is3xxRedirection());

        MockHttpSession notRequired = boundSession();
        markSecondFactorCompleted(notRequired);
        mockMvc.perform(get("/password/change").session(notRequired).with(breakGlassAuthentication()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
    }

    /** 本人が第二要素を確かめた状態にする（{@code SecondFactorLoginService} が置く証拠と同じ値）。 */
    private static void markSecondFactorCompleted(MockHttpSession session) {
        session.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(1L, "default",
                        com.ses.service.security.MfaEvidenceMethod.TOTP, java.time.Instant.now()));
    }

    private MockHttpSession boundSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        return session;
    }

    private RequestPostProcessor breakGlassAuthentication() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("BG-01");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        LoginUser principal = new LoginUser(user, authorities);
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }

    private BreakGlassIncident activeIncident() {
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setId(10L);
        incident.setTenantId("default");
        incident.setStatus("ACTIVE");
        incident.setIdpOutageConfirmed(1);
        incident.setApprovedBy1(11L);
        incident.setApprovedBy2(12L);
        incident.setEnabledFrom(LocalDateTime.now().minusMinutes(1));
        incident.setEnabledUntil(LocalDateTime.now().plusMinutes(30));
        incident.setAllowedActions("dashboard.view");
        return incident;
    }
}
