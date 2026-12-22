package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.impl.BreakGlassServiceImpl;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.config.LoginUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.eq;

class BreakGlassServiceImplTest {

    private final BreakGlassIncidentMapper incidentMapper = mock(BreakGlassIncidentMapper.class);
    private final SysUserMapper userMapper = mock(SysUserMapper.class);
    private final AuditLogMapper auditMapper = mock(AuditLogMapper.class);
    private final PersistentSessionService sessionService = mock(PersistentSessionService.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final com.ses.mapper.UserActivationMapper activationMapper = mock(com.ses.mapper.UserActivationMapper.class);
    private final OidcSecurityProperties properties = new OidcSecurityProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-07-29T12:00:00Z"), ZoneOffset.UTC);
    private BreakGlassServiceImpl service;
    private final java.util.List<SysUser> storedUsers = new java.util.ArrayList<>();

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        properties.setBreakGlassLoginEnabled(true);
        properties.setBreakGlassUsernames(Set.of("BG-01", "BG-02"));
        when(auditMapper.insert(any(com.ses.entity.AuditLog.class))).thenReturn(1);
        when(incidentMapper.updateById(any(BreakGlassIncident.class))).thenReturn(1);
        when(userMapper.selectById(any())).thenAnswer(invocation -> admin(invocation.getArgument(0)));
        when(userMapper.selectByIdAndTenant(any(), eq("default")))
                .thenAnswer(invocation -> admin(invocation.getArgument(0)));
        storedUsers.clear();
        storedUsers.add(namedAdmin(1L, "BG-01"));
        storedUsers.add(namedAdmin(2L, "BG-02"));
        // 名前ごとに行を解決する（全ての名前へ同じ口座を返すと、解決した行が別口座の誤りを検出できない）
        when(userMapper.selectByUsername(any())).thenAnswer(invocation -> storedUser(invocation.getArgument(0)));
        service = new BreakGlassServiceImpl(incidentMapper, userMapper, auditMapper,
                sessionService, notificationService, activationMapper, properties, clock);
    }

    @Test
    void activeIncidentがない設定usernameはlocalLoginできない() {
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(null);
        assertFalse(service.isLoginAllowed("BG-01"));
    }

    /** ENT-AUTH-E D2: 資格情報・権限を別の管理者に変えられてから24時間の管理者は、承認者になれない。 */
    @Test
    void 冷却の間の管理者は承認者になれない() {
        BreakGlassIncident incident = pending();
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);
        SensitiveActorPolicy policy = org.mockito.Mockito.mock(SensitiveActorPolicy.class);
        org.mockito.Mockito.doThrow(BusinessException.of(403, "error.sensitiveActor.cooling")).when(policy).requireSettled(eq(1L), any());
        service.setSensitiveActorPolicy(policy);
        assertThrows(BusinessException.class, () -> service.approve(1L, 10L));
        org.mockito.Mockito.verify(incidentMapper, org.mockito.Mockito.never()).updateById(org.mockito.ArgumentMatchers.<BreakGlassIncident>any());
        // 対照: 冷却の外の管理者は承認できる（起票1＋承認1で有効になる）
        assertEquals("ACTIVE", service.approve(2L, 10L).getStatus());
    }

    /** ENT-AUTH-E2 P2-5: 冷却は、承認者だけでなく申請者と先の承認者にも効く。 */
    @Test
    void 申請者と先の承認者が冷却の間なら承認も起票もできない() {
        com.ses.mapper.AccountSecurityEventMapper events = mock(com.ses.mapper.AccountSecurityEventMapper.class);
        service.setSensitiveActorPolicy(new SensitiveActorPolicy(events, properties, clock));
        BreakGlassIncident incident = pending();
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);
        when(events.countChangesByOthers(any(), eq(incident.getRequestedBy()), any(), any())).thenReturn(1);
        assertEquals("error.sensitiveActor.cooling",
                assertThrows(BusinessException.class, () -> service.approve(1L, 10L)).getMessage());
        assertEquals("error.sensitiveActor.cooling", assertThrows(BusinessException.class, () -> service.create(
                incident.getRequestedBy(), "停止", true, 60, "corr", Set.of("engineer.view"))).getMessage());
        when(events.countChangesByOthers(any(), eq(incident.getRequestedBy()), any(), any())).thenReturn(0);
        when(events.countChangesByOthers(any(), eq(1L), any(), any())).thenReturn(1);
        assertEquals("error.sensitiveActor.cooling",
                assertThrows(BusinessException.class, () -> service.approve(1L, 10L)).getMessage());
        when(events.countChangesByOthers(any(), eq(1L), any(), any())).thenReturn(0);
        assertEquals("ACTIVE", service.approve(1L, 10L).getStatus());
    }

    @Test
    void 起票者と別の管理者1名が承認した時にactiveになる() {
        BreakGlassIncident incident = pending();
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);

        assertEquals("ACTIVE", service.approve(1L, 10L).getStatus());
        assertEquals(1L, incident.getApprovedBy1());
        assertNull(incident.getApprovedBy2(), "2人目の承認の列は使わない");
        assertThrows(BusinessException.class, () -> service.approve(2L, 10L), "有効になった後に承認を重ねない");
        verify(notificationService, times(2)).publishToUser(any(), eq("BREAK_GLASS_ACTIVE"),
                eq("緊急アクセスが有効になりました"), any(), eq("/audit-log?uri=/api/security/break-glass/incidents/" + incident.getId()), any(), eq("audit-log"));
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(incident);
        assertTrue(service.isLoginAllowed("BG-01"));
    }

    @Test
    void 設定usernameの大文字小文字違いもDBの照合順序と同じくbreak_glassとして判定する() {
        // sys_user の照合順序は大文字小文字を区別しないため、表記違いも同じ行へ解決される（X3-2）
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(active());

        assertTrue(service.isLoginAllowed("bg-01"));
        assertTrue(service.isLoginAllowed("Bg-02 "), "末尾の空白は DB でも同じ行");
        assertFalse(service.isLoginAllowed("bg-03"), "設定に無い名前は従来どおり拒否する");

        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(null);
        assertFalse(service.isLoginAllowed("bg-01"), "表記違いでもactiveなincidentが無ければ拒否する");
    }

    @Test
    void 先頭に空白がある別口座の行はbreak_glassとして扱わない() {
        // DOC-FINAL delta review P3-a: MySQL では先頭の空白に意味があり、" BG-01" は BG-01 と別の行になり得る。
        // 入力名は trim して設定と比べるが、解決した行の username は前後空白を除かずに比べる。
        storedUsers.add(namedAdmin(5L, " BG-01"));
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(active());

        assertFalse(service.isLoginAllowed(" BG-01"), "先頭に空白がある別口座へ local login を許さない");
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertFalse(service.bindSession(request, " BG-01"), "先頭に空白がある別口座へ incident を束縛しない");
        assertTrue(request.getSession(false) == null);
        assertTrue(service.isLoginAllowed("BG-01"), "設定どおりの口座は従来どおり");
    }

    @Test
    void 入力名が設定と一致しても解決した行が名前の近い別口座ならbreak_glassとして扱わない() {
        // DOC-FINAL review P2-1: 照合順序が入力名を設定とは別の口座（ここでは全角の名前の口座）へ解決した場合
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(active());
        when(userMapper.selectByUsername("BG-02")).thenReturn(namedAdmin(7L, "ＢＧ-02"));

        assertFalse(service.isLoginAllowed("BG-02"), "設定の口座ではない行へ local login を許さない");
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertFalse(service.bindSession(request, "BG-02"), "設定の口座ではない行へ incident を束縛しない");
        assertTrue(request.getSession(false) == null);
        assertTrue(service.isLoginAllowed("BG-01"), "設定どおりの口座は従来どおり");
    }

    @Test
    void 無点のıを含む別口座はbreak_glassのadminとして扱わない() {
        // DOC-FINAL review P2-1: equalsIgnoreCase は ı（U+0131）を I へ折り畳むが、DB では admin と別の行になる
        properties.setBreakGlassUsernames(Set.of("admin", "BG-02"));
        storedUsers.add(namedAdmin(8L, "admin"));
        storedUsers.add(namedAdmin(9L, "admın"));
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(active());

        assertTrue(service.isLoginAllowed("ADMIN"), "ASCII の表記違いは同じ口座");
        assertFalse(service.isLoginAllowed("admın"));
        assertFalse(service.isLoginAllowed("ADMİN"), "点付きの İ も admin として扱わない（拒否側）");
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertTrue(service.bindSession(request, "admın"), "break-glass でない口座は従来どおり束縛の対象外");
        assertTrue(request.getSession(false) == null, "incident を束縛しない");
    }

    @Test
    void 同一管理者による二重承認は拒否する() {
        BreakGlassIncident incident = pending();
        incident.setApprovedBy1(1L);
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);

        assertThrows(BusinessException.class, () -> service.approve(1L, 10L));
    }

    @Test
    void 申請者自身による承認は拒否する() {
        BreakGlassIncident incident = pending();
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);

        assertThrows(BusinessException.class, () -> service.approve(99L, 10L));
    }

    @Test
    void 監査が保存できないincident起票は失敗する() {
        when(incidentMapper.insert(any(BreakGlassIncident.class))).thenReturn(1);
        when(auditMapper.insert(any(com.ses.entity.AuditLog.class))).thenReturn(0);

        assertThrows(BusinessException.class,
                () -> service.create(1L, "IdP outage", true, 30, "INC-2026-001",
                        Set.of("dashboard.view")));
    }

    /** 機能の開放（FE-AC-012-02）: incident の許可 action に feature-enablement.* を入れた申請は 400 で、incident を作らない。 */
    @Test
    void 機能の開放のactionを許可するincidentは起票できない() {
        for (String action : java.util.List.of("feature-enablement.view", "feature-enablement.create")) {
            BusinessException rejected = assertThrows(BusinessException.class,
                    () -> service.create(1L, "IdP outage", true, 30, "INC-2026-002", Set.of("dashboard.view", action)));
            org.junit.jupiter.api.Assertions.assertEquals(400, rejected.getCode(), action);
            org.junit.jupiter.api.Assertions.assertEquals("error.breakGlass.invalidRequest", rejected.getMessageKey(), action);
        }
        org.mockito.Mockito.verify(incidentMapper, org.mockito.Mockito.never()).insert(any(BreakGlassIncident.class));
    }

    @Test
    void incident期限切れは既存sessionを即時失効する() {
        BreakGlassIncident incident = active();
        incident.setEnabledUntil(java.time.LocalDateTime.now(clock));
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = boundRequest("dashboard.view");
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.REVOKE, service.validateBoundSession(request, authentication));
        verify(sessionService).revokeCurrent(request, authentication, "BREAK_GLASS_INCIDENT_EXPIRED");
    }

    @Test
    void tenant欠落のbreakGlass主体は認証前scopeで拒否する() {
        BreakGlassIncident incident = active();
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        SysUser user = admin(1L);
        user.setUsername("BG-01");
        user.setTenantId(null);
        var authorities = java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        var authentication = new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities), "n/a", authorities);

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                service.validateBoundSession(boundRequest("dashboard.view"), authentication));
        verifyNoInteractions(incidentMapper);
    }

    @Test
    void incidentと認証主体のtenantが不一致ならscope拒否する() {
        BreakGlassIncident incident = active();
        incident.setTenantId("tenant-a");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                service.validateBoundSession(boundRequest("dashboard.view"), breakGlassAuthentication()));
    }

    @Test
    void OIDC設定tenantとbreakGlass主体が不一致ならscope拒否する() {
        properties.setTenantId("tenant-a");
        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                service.validateBoundSession(boundRequest("dashboard.view"), breakGlassAuthentication()));
        verifyNoInteractions(incidentMapper);
    }

    @Test
    void 承認scope外のactionはDENY_SCOPEを返しsessionは維持する() {
        BreakGlassIncident incident = active();
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = boundRequest("invoice.view");
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(request, authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void dashboardだけ承認されたsessionは管理者MfaResetを実行できない() {
        BreakGlassIncident incident = active();
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/security/mfa/123/reset");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(request, authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void 本人MfaStatusはincidentScope外でも認証継続のため許可する() {
        BreakGlassIncident incident = active();
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/security/mfa/status");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(request, authentication));
    }

    @Test
    void MfaPageと同じUriでも誤ったmethodはscope免除しない() {
        BreakGlassIncident incident = active();
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mfa/setup");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(request, authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void 安全methodの静的resourceはincident検証後にscope判定をskipする() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();

        for (String uri : java.util.List.of(
                "/css/common.css", "/js/common.js", "/lib/bootstrap/bootstrap.min.js",
                "/img/logo.svg", "/favicon.ico")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
            assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(request, authentication), uri);
        }
        MockHttpServletRequest headRequest = new MockHttpServletRequest("HEAD", "/css/common.css");
        headRequest.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(headRequest, authentication));

        verifyNoInteractions(sessionService);
    }

    @Test
    void XForwardedPrefixや百分率エンコードで静的resourceや認証基盤とscope免除を誤判定しない() throws Exception {
        // FWD-SANITIZE P3-5: 清浄化が無い（Boot標準のForwardedHeaderFilter）場合でもアプリ内pathで判定する。
        // 修正前は /css・/api/security を前置すると、静的resource・認証基盤としてincident scope外のAPIを通していた。
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();

        for (String prefix : java.util.List.of("/css", "/lib", "/api/security", "/mfa", "/x")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/engineers");
            request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
            request.addHeader("X-Forwarded-Prefix", prefix);
            assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                    service.validateBoundSession(viaVanillaForwardedHeaderFilter(request), authentication), prefix);
        }
        MockHttpServletRequest encoded = new MockHttpServletRequest("GET", "/%61pi/engineers");
        encoded.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                service.validateBoundSession(encoded, authentication));
        verifyNoInteractions(sessionService);
    }

    private static jakarta.servlet.http.HttpServletRequest viaVanillaForwardedHeaderFilter(
            MockHttpServletRequest request) throws Exception {
        java.util.concurrent.atomic.AtomicReference<jakarta.servlet.http.HttpServletRequest> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        new org.springframework.web.filter.ForwardedHeaderFilter().doFilter(request,
                new org.springframework.mock.web.MockHttpServletResponse(),
                (req, res) -> seen.set((jakarta.servlet.http.HttpServletRequest) req));
        return seen.get();
    }

    @Test
    void 静的resourceと同じUriでも安全でないmethodはscope違反にする() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/css/common.css");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        var authentication = breakGlassAuthentication();

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(request, authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void 内部errorDispatchだけscope判定をskipし直接error要求は拒否する() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();
        MockHttpServletRequest dispatch = new MockHttpServletRequest("GET", "/error");
        dispatch.setDispatcherType(DispatcherType.ERROR);
        dispatch.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);

        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(dispatch, authentication));

        MockHttpServletRequest direct = new MockHttpServletRequest("GET", "/error");
        direct.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(direct, authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void 管理者MfaResetは独立actionが明示承認された場合だけ許可する() {
        BreakGlassIncident incident = active();
        incident.setAllowedActions("mfa.reset");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/security/mfa/123/reset");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);

        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(request,
                breakGlassAuthentication()));
    }

    // ---------------------------------------------------------------- 初回パスワード変更（D1 review P2-1）

    @Test
    void session変更要求のあるbreakGlassは変更画面と変更APIだけscope外でも許可する() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();

        for (String[] endpoint : new String[][]{{"GET", "/password/change"}, {"PUT", "/api/profile/password"}}) {
            MockHttpServletRequest request = passwordChangeRequest(endpoint[0], endpoint[1]);
            request.getSession().setAttribute(
                    com.ses.config.PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
            assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(request, authentication),
                    endpoint[0] + " " + endpoint[1]);
        }
        verifyNoInteractions(sessionService);
    }

    @Test
    void 認証主体に変更要求のあるbreakGlassも変更経路を許可する() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();
        ((LoginUser) authentication.getPrincipal()).getSysUser().setPasswordChangeRequired(1);

        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(
                passwordChangeRequest("PUT", "/api/profile/password"), authentication));
        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(
                passwordChangeRequest("GET", "/password/change"), authentication));
    }

    @Test
    void 変更要求の無いbreakGlassは変更経路もscopeで判定しDENY_SCOPEにする() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();
        ((LoginUser) authentication.getPrincipal()).getSysUser().setPasswordChangeRequired(0);

        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(
                passwordChangeRequest("GET", "/password/change"), authentication));
        assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(
                passwordChangeRequest("PUT", "/api/profile/password"), authentication));
        verifyNoInteractions(sessionService);
    }

    @Test
    void 変更要求があっても変更経路以外とmethod違いはscopeで判定する() {
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(active());
        var authentication = breakGlassAuthentication();

        for (String[] other : new String[][]{{"GET", "/invoice/list"}, {"POST", "/password/change"},
                {"GET", "/api/profile/password"}, {"PUT", "/api/users/1"}}) {
            MockHttpServletRequest request = passwordChangeRequest(other[0], other[1]);
            request.getSession().setAttribute(
                    com.ses.config.PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
            assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE, service.validateBoundSession(request, authentication),
                    other[0] + " " + other[1]);
        }
        verifyNoInteractions(sessionService);
    }

    @Test
    void 期限切れincidentでは変更要求があっても変更経路を許可しない() {
        BreakGlassIncident expired = active();
        expired.setEnabledUntil(java.time.LocalDateTime.now(clock).minusMinutes(1));
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(expired);
        MockHttpServletRequest request = passwordChangeRequest("GET", "/password/change");
        request.getSession().setAttribute(
                com.ses.config.PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);

        assertEquals(BreakGlassService.BreakGlassDecision.REVOKE,
                service.validateBoundSession(request, breakGlassAuthentication()));
    }

    /** NF07 W-5: privacy は既知resource（isKnownAction=true）になったが、緊急accessの対象にはしない。 */
    @Test
    void privacy接頭辞のactionを含むincident起票は400で拒否し保存しない() {
        for (Set<String> actions : java.util.List.of(Set.of("privacy.view"), Set.of("privacy.dsar.export"),
                Set.of("dashboard.view", "privacy.policy.view"))) {
            BusinessException error = assertThrows(BusinessException.class,
                    () -> service.create(1L, "IdP outage", true, 30, "INC-2026-001", actions));
            assertEquals(400, error.getCode());
        }
        org.mockito.Mockito.verify(incidentMapper, org.mockito.Mockito.never()).insert(any(BreakGlassIncident.class));
    }

    @Test
    void DBへ直接privacyを書いたincidentでもprivacyの要求はDENY_SCOPEにする() {
        BreakGlassIncident incident = active();
        incident.setAllowedActions("dashboard.view,privacy.policy.view,privacy.view");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        var authentication = breakGlassAuthentication();

        for (String[] request : new String[][]{{"GET", "/api/privacy/policies"}, {"GET", "/privacy/holds"}}) {
            MockHttpServletRequest privacyRequest = new MockHttpServletRequest(request[0], request[1]);
            privacyRequest.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
            assertEquals(BreakGlassService.BreakGlassDecision.DENY_SCOPE,
                    service.validateBoundSession(privacyRequest, authentication), request[1]);
        }
        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW,
                service.validateBoundSession(boundRequest("dashboard.view"), authentication));
        verifyNoInteractions(sessionService);
    }

    // ---------------------------------------------------------------- 一覧と緊急の口座の登録し直し（ENT-BREAKGLASS-UI）

    /** 登録し直しの申請は login を許す行にしない: idp の印を立てた行でも、incident の承認では承認しない（承認は設定コードの発行と一緒）。 */
    @Test
    void 緊急の口座の登録し直しの申請はincidentの承認では承認しない() {
        BreakGlassIncident incident = pending();
        incident.setIncidentKey(BreakGlassIncidentKind.accountResetKey(1L));
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(incident);

        BusinessException refused = assertThrows(BusinessException.class, () -> service.approve(2L, 10L));
        assertEquals(409, refused.getCode());
        assertEquals("error.breakGlass.notApprovable", refused.getMessageKey());
        assertEquals("PENDING", incident.getStatus());
        org.mockito.Mockito.verify(incidentMapper, org.mockito.Mockito.never()).updateById(any(BreakGlassIncident.class));

        BreakGlassIncident emergency = pending();
        emergency.setIncidentKey(BreakGlassIncidentKind.EMERGENCY_PREFIX + "T-1");
        when(incidentMapper.selectByIdForUpdate("default", 11L)).thenReturn(emergency);
        assertEquals("error.breakGlass.notApprovable",
                assertThrows(BusinessException.class, () -> service.approve(2L, 11L)).getMessageKey(), "緊急の入口も承認の対象でない");
    }

    /** 登録し直しの申請の終了は取消し: 取消しの監査を書き、緊急の口座で入っている session は切らない。通常の手続の終了は切る。 */
    @Test
    void 登録し直しの申請の終了は取消しの監査を書き緊急の口座のsessionを切らない() {
        BreakGlassIncident reset = pending();
        reset.setIncidentKey(BreakGlassIncidentKind.accountResetKey(1L));
        reset.setIdpOutageConfirmed(0);
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(reset);
        org.mockito.ArgumentCaptor<com.ses.entity.AuditLog> audits = org.mockito.ArgumentCaptor.forClass(com.ses.entity.AuditLog.class);

        service.close(2L, 10L);

        assertEquals("CLOSED", reset.getStatus());
        assertEquals(2L, reset.getClosedBy());
        verify(auditMapper).insert(audits.capture());
        assertEquals("BREAK_GLASS_ACCOUNT_RESET_CANCELLED", audits.getValue().getApplicationCode());
        verifyNoInteractions(sessionService);

        BreakGlassIncident normal = active();
        when(incidentMapper.selectByIdForUpdate("default", 12L)).thenReturn(normal);
        when(userMapper.selectByUsernameAndTenant(any(), eq("default"))).thenAnswer(invocation -> storedUser(invocation.getArgument(0)));
        service.close(2L, 12L);
        verify(sessionService).revokeAllForUser(1L, "BREAK_GLASS_INCIDENT_CLOSED");
    }

    /**
     * 「コード発行済み」の行は、出したコードの今の状態を出す（独立 review（6f7cab34）P3-3）。発行の行は、対象・承認者・承認の時刻の前後で
     * 引き、1行に決まらない・引けない時は出さない。
     */
    @Test
    void コード発行済みの行は出したコードの今の状態を出す() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(clock);
        java.time.LocalDateTime approvedAt = now.minusHours(3);
        BreakGlassIncident issued = pending();
        issued.setId(4L);
        issued.setIncidentKey(BreakGlassIncidentKind.accountResetKey(1L));
        issued.setStatus("CLOSED");
        issued.setApprovedBy1(2L);
        issued.setApprovedAt1(approvedAt);
        issued.setClosedBy(2L);
        issued.setClosedAt(approvedAt);
        when(incidentMapper.selectPage(any(), any())).thenAnswer(invocation -> {
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<BreakGlassIncident> page = invocation.getArgument(0);
            page.setRecords(java.util.List.of(issued));
            page.setTotal(1);
            return page;
        });
        when(userMapper.selectByIdsIncludingDeleted(any())).thenReturn(java.util.List.of(namedAdmin(1L, "BG-01"), namedAdmin(2L, "ops-b")));
        java.util.Map<String, com.ses.entity.UserActivation> cases = new java.util.LinkedHashMap<>();
        cases.put("UNUSED", activationRow(approvedAt, "BREAK_GLASS_RESET", null, now.plusHours(21)));
        cases.put("EXPIRED", activationRow(approvedAt, "BREAK_GLASS_RESET", null, now.minusSeconds(1)));
        cases.put("USED", activationRow(approvedAt, null, "CONSUMED", now.plusHours(21)));
        cases.put("REVOKED", activationRow(approvedAt, null, "REVOKED", now.plusHours(21)));
        cases.put("REPLACED", activationRow(approvedAt, null, "REISSUED", now.plusHours(21)));
        cases.put("EXPIRED (sweep)", activationRow(approvedAt, null, "EXPIRED", now.minusHours(1)));
        for (var entry : cases.entrySet()) {
            when(activationMapper.selectBreakGlassResetIssued("default", 1L, 2L, approvedAt.minusSeconds(2), approvedAt.plusSeconds(2)))
                    .thenReturn(java.util.List.of(entry.getValue()));
            assertEquals(entry.getKey().replace(" (sweep)", ""), service.list(99L, 1, 10).getRecords().get(0).codeState(), entry.getKey());
        }
        // 1行に決まらない・知らない終わり方・引けない時は出さない
        when(activationMapper.selectBreakGlassResetIssued(any(), any(), any(), any(), any())).thenReturn(java.util.List.of(
                activationRow(approvedAt, "BREAK_GLASS_RESET", null, now.plusHours(21)), activationRow(approvedAt, null, "CONSUMED", now)));
        assertNull(service.list(99L, 1, 10).getRecords().get(0).codeState(), "2 行");
        when(activationMapper.selectBreakGlassResetIssued(any(), any(), any(), any(), any()))
                .thenReturn(java.util.List.of(activationRow(approvedAt, null, "SOMETHING_ELSE", now)));
        assertNull(service.list(99L, 1, 10).getRecords().get(0).codeState(), "知らない終わり方");
        when(activationMapper.selectBreakGlassResetIssued(any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("db"));
        var row = service.list(99L, 1, 10).getRecords().get(0);
        assertNull(row.codeState(), "引けない");
        assertEquals("ISSUED", row.status(), "状態を引けなくても一覧は出る");
    }

    private static com.ses.entity.UserActivation activationRow(java.time.LocalDateTime issuedAt, String activePurpose,
                                                               String closedReason, java.time.LocalDateTime expiresAt) {
        com.ses.entity.UserActivation row = new com.ses.entity.UserActivation();
        row.setUserId(1L);
        row.setPurpose("BREAK_GLASS_RESET");
        row.setActivePurpose(activePurpose);
        row.setIssuedBy(2L);
        row.setIssuedAt(issuedAt);
        row.setExpiresAt(expiresAt);
        row.setClosedReason(closedReason);
        return row;
    }

    /**
     * 利用者の決定（2026-12-09。独立 review P3-2 の B）: login を許す別の有効な手続が残る時、終えても緊急の口座の全ての
     * session を即時に失効させない。終えた手続に束ねた session と束ねの無い session は、次の要求で拒み失効させ、残る手続に
     * 束ねた session は続く。
     */
    @Test
    void 別の有効な手続が残る時の終了は全てを即時に失効させず終えた手続の束ねは次の要求で拒む() {
        BreakGlassIncident closing = active();
        BreakGlassIncident remaining = active();
        remaining.setId(11L);
        when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(closing);
        when(incidentMapper.selectActive("default", java.time.LocalDateTime.now(clock))).thenReturn(remaining);
        when(userMapper.selectByUsernameAndTenant(any(), eq("default"))).thenAnswer(invocation -> storedUser(invocation.getArgument(0)));
        org.mockito.ArgumentCaptor<com.ses.entity.AuditLog> audits = org.mockito.ArgumentCaptor.forClass(com.ses.entity.AuditLog.class);

        service.close(2L, 10L);

        assertEquals("CLOSED", closing.getStatus());
        verify(auditMapper).insert(audits.capture());
        assertEquals("BREAK_GLASS_CLOSED", audits.getValue().getApplicationCode());
        verify(sessionService, never()).revokeAllForUser(any(), any());

        // 次の要求: 終えた手続（10）に束ねた session は拒み、その session を失効させる
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(closing);
        when(incidentMapper.selectByIdAndTenant("default", 11L)).thenReturn(remaining);
        var authentication = breakGlassAuthentication();
        MockHttpServletRequest closedBound = boundRequest("dashboard.view");
        assertEquals(BreakGlassService.BreakGlassDecision.REVOKE, service.validateBoundSession(closedBound, authentication));
        verify(sessionService).revokeCurrent(closedBound, authentication, "BREAK_GLASS_INCIDENT_EXPIRED");
        // 束ねの無い session も拒み失効させる
        MockHttpServletRequest unbound = new MockHttpServletRequest("GET", "/dashboard");
        unbound.setAttribute(ActionPermissionResolver.REQUEST_ACTION_ATTRIBUTE, "dashboard.view");
        assertEquals(BreakGlassService.BreakGlassDecision.REVOKE, service.validateBoundSession(unbound, authentication));
        verify(sessionService).revokeCurrent(unbound, authentication, "BREAK_GLASS_INCIDENT_UNBOUND");
        // 残る手続（11）に束ねた session は続く
        MockHttpServletRequest remainingBound = boundRequest("dashboard.view");
        remainingBound.getSession().setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 11L);
        assertEquals(BreakGlassService.BreakGlassDecision.ALLOW, service.validateBoundSession(remainingBound, authentication));
        verify(sessionService, never()).revokeCurrent(eq(remainingBound), any(), any());
    }

    /** 対照: 他に有効な手続が無い・引けたのが終えた手続そのもの・確かめられない時は、今までどおり全ての session を即時に失効させる。 */
    @Test
    void 他に有効な手続が無い時の終了は緊急の口座の全てのsessionを即時に失効させる() {
        when(userMapper.selectByUsernameAndTenant(any(), eq("default"))).thenAnswer(invocation -> storedUser(invocation.getArgument(0)));
        java.time.LocalDateTime now = java.time.LocalDateTime.now(clock);
        BreakGlassIncident sameRow = active();
        java.util.List<Runnable> lookups = java.util.List.of(
                () -> when(incidentMapper.selectActive("default", now)).thenReturn(null),
                () -> when(incidentMapper.selectActive("default", now)).thenReturn(sameRow),
                () -> when(incidentMapper.selectActive("default", now)).thenThrow(new IllegalStateException("db down")));
        for (Runnable lookup : lookups) {
            org.mockito.Mockito.reset(incidentMapper, sessionService);
            when(incidentMapper.updateById(any(BreakGlassIncident.class))).thenReturn(1);
            when(incidentMapper.selectByIdForUpdate("default", 10L)).thenReturn(active());
            lookup.run();

            service.close(2L, 10L);

            verify(sessionService).revokeAllForUser(1L, "BREAK_GLASS_INCIDENT_CLOSED");
            verify(sessionService).revokeAllForUser(2L, "BREAK_GLASS_INCIDENT_CLOSED");
        }
    }

    @Test
    void 一覧は管理者だけで状態は期限を見て出し名前と種類と許可した操作を付ける() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(clock);
        BreakGlassIncident pending = pending();
        pending.setId(1L);
        pending.setIncidentKey("6f1c2b0e-0000-4000-8000-000000000001");
        pending.setAllowedActions("engineer.view,dashboard.view");
        BreakGlassIncident expired = active();
        expired.setId(2L);
        expired.setIncidentKey("6f1c2b0e-0000-4000-8000-000000000002");
        expired.setEnabledUntil(now.minusSeconds(1));
        BreakGlassIncident emergency = active();
        emergency.setId(3L);
        emergency.setIncidentKey(BreakGlassIncidentKind.EMERGENCY_PREFIX + "T-9");
        emergency.setApprovedBy1(null);
        emergency.setRequestedBy(1L);
        BreakGlassIncident issued = pending();
        issued.setId(4L);
        issued.setIncidentKey(BreakGlassIncidentKind.accountResetKey(1L));
        issued.setStatus("CLOSED");
        issued.setApprovedBy1(2L);
        issued.setApprovedAt1(now.minusHours(3));
        issued.setClosedBy(2L);
        issued.setClosedAt(now);
        issued.setAllowedActions("");
        BreakGlassIncident cancelled = pending();
        cancelled.setId(5L);
        cancelled.setIncidentKey(BreakGlassIncidentKind.accountResetKey(1L));
        cancelled.setStatus("CLOSED");
        cancelled.setClosedBy(99L);
        cancelled.setAllowedActions("");
        java.util.List<BreakGlassIncident> rows = java.util.List.of(pending, expired, emergency, issued, cancelled);
        when(incidentMapper.selectPage(any(), any())).thenAnswer(invocation -> {
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<BreakGlassIncident> page = invocation.getArgument(0);
            page.setRecords(rows);
            page.setTotal(rows.size());
            return page;
        });
        SysUser named = namedAdmin(1L, "BG-01");
        named.setRealName("緊急 口座");
        SysUser requester = namedAdmin(99L, "ops-a");
        when(userMapper.selectByIdsIncludingDeleted(any())).thenReturn(java.util.List.of(named, requester, namedAdmin(2L, "ops-b")));

        var page = service.list(99L, 1, 10);

        assertEquals(5, page.getTotal());
        var views = page.getRecords();
        assertEquals(java.util.List.of("PENDING", "EXPIRED", "ACTIVE", "ISSUED", "CLOSED"),
                views.stream().map(com.ses.dto.security.BreakGlassIncidentView::status).toList());
        assertEquals(java.util.List.of(BreakGlassIncidentKind.NORMAL, BreakGlassIncidentKind.NORMAL, BreakGlassIncidentKind.EMERGENCY,
                BreakGlassIncidentKind.ACCOUNT_RESET, BreakGlassIncidentKind.ACCOUNT_RESET),
                views.stream().map(com.ses.dto.security.BreakGlassIncidentView::kind).toList());
        assertEquals(java.util.List.of("dashboard.view", "engineer.view"), views.get(0).allowedActions());
        assertTrue(views.get(0).requestedByMe());
        assertTrue(views.get(0).closable());
        assertTrue(views.get(1).closable(), "期限切れの行も終了できる（今までの規則のまま）");
        assertEquals("ops-a", views.get(0).requestedByName());
        assertEquals("緊急 口座 (BG-01)", views.get(2).requestedByName());
        assertFalse(views.get(2).requestedByMe());
        assertEquals(1L, views.get(3).targetUserId());
        assertEquals("緊急 口座 (BG-01)", views.get(3).targetName());
        assertEquals("ops-b", views.get(3).approvedByName());
        assertTrue(views.get(3).allowedActions().isEmpty(), "登録し直しの申請は login を許さない");
        assertFalse(views.get(3).closable());
        assertNull(views.get(0).targetUserId());
        // 発行済みの行の期限の列は、申請の承認の期限ではなく、出した設定コードの期限（承認の時刻 + 24時間）。他の行には無い
        assertEquals(now.minusHours(3).plusHours(24), views.get(3).codeExpiresAt());
        assertNotEquals(views.get(3).enabledUntil(), views.get(3).codeExpiresAt());
        for (int i : new int[] {0, 1, 2, 4}) {
            assertNull(views.get(i).codeExpiresAt(), "row " + i);
            assertNull(views.get(i).codeState(), "row " + i);
        }
        assertNull(views.get(3).codeState(), "発行の行を引けない時は状態を出さない（画面は「口座の安全」へ案内する）");

        when(userMapper.selectByIdAndTenant(eq(77L), eq("default"))).thenAnswer(invocation -> {
            SysUser sales = admin(77L);
            sales.setRole("営業");
            return sales;
        });
        BusinessException denied = assertThrows(BusinessException.class, () -> service.list(77L, 1, 10));
        assertEquals(403, denied.getCode());
    }

    /** 画面の導線の判定（B3）: 緊急の口座の session は、束ねた incident が許す action だけ true。何も失効させない。 */
    @Test
    void 導線の判定は緊急の口座のsessionでは束ねたincidentが許すactionだけ許し何も失効させない() {
        BreakGlassIncident incident = active();
        incident.setAllowedActions("user.view,mfa.reset");
        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenReturn(incident);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/user/list");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        var authentication = breakGlassAuthentication();

        assertTrue(service.allowsInBoundSession(request, authentication, "mfa.reset"));
        assertFalse(service.allowsInBoundSession(request, authentication, "user.delete"), "許していない action");
        assertFalse(service.allowsInBoundSession(request, authentication, "privacy.view"));
        assertFalse(service.allowsInBoundSession(request, authentication, null));

        incident.setEnabledUntil(java.time.LocalDateTime.now(clock));
        assertFalse(service.allowsInBoundSession(request, authentication, "mfa.reset"), "期限切れ");
        incident.setEnabledUntil(java.time.LocalDateTime.now(clock).plusMinutes(5));
        incident.setStatus("CLOSED");
        assertFalse(service.allowsInBoundSession(request, authentication, "mfa.reset"), "終了した手続");

        MockHttpServletRequest unbound = new MockHttpServletRequest("GET", "/user/list");
        unbound.getSession(true);
        assertFalse(service.allowsInBoundSession(unbound, authentication, "mfa.reset"), "incident を束ねていない緊急の口座");

        when(incidentMapper.selectByIdAndTenant("default", 10L)).thenThrow(new IllegalStateException("db"));
        incident.setStatus("ACTIVE");
        assertFalse(service.allowsInBoundSession(request, authentication, "mfa.reset"), "照会できなければ出さない");
        verifyNoInteractions(sessionService);
    }

    @Test
    void 導線の判定は緊急の口座でない利用者には他のfilterに任せてtrue() {
        SysUser user = admin(5L);
        user.setUsername("ops-a");
        var authorities = java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        var daily = new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities), "n/a", authorities);

        assertTrue(service.allowsInBoundSession(new MockHttpServletRequest(), daily, "user.delete"));
        assertTrue(service.allowsInBoundSession(new MockHttpServletRequest(), null, "user.delete"));
        verifyNoInteractions(incidentMapper);
    }

    private static MockHttpServletRequest passwordChangeRequest(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        return request;
    }

    private BreakGlassIncident pending() {
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setId(10L);
        incident.setTenantId("default");
        incident.setStatus("PENDING");
        incident.setRequestedBy(99L);
        incident.setIdpOutageConfirmed(1);
        incident.setEnabledUntil(java.time.LocalDateTime.now(clock).plusMinutes(30));
        incident.setCorrelationId("INC-2026-001");
        return incident;
    }

    private BreakGlassIncident active() {
        BreakGlassIncident incident = pending();
        incident.setStatus("ACTIVE");
        incident.setApprovedBy1(1L);
        incident.setApprovedBy2(2L);
        incident.setEnabledFrom(java.time.LocalDateTime.now(clock).minusMinutes(1));
        incident.setAllowedActions("dashboard.view");
        return incident;
    }

    private MockHttpServletRequest boundRequest(String action) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/dashboard");
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        request.setAttribute(ActionPermissionResolver.REQUEST_ACTION_ATTRIBUTE, action);
        return request;
    }

    /**
     * {@code sys_user}（{@code utf8mb4_unicode_ci}、PAD SPACE）の username 解決を模す。ASCII の大文字小文字の違いと末尾の
     * 空白は同じ行になり、先頭の空白には意味がある（{@code " BG-01"} は {@code BG-01} と別の行）。無点の ı を含む名前も
     * 別の行になる（DOC-FINAL delta review P3-e）。
     */
    private SysUser storedUser(String username) {
        if (username == null) {
            return null;
        }
        String key = collationKey(username);
        return storedUsers.stream()
                .filter(row -> collationKey(row.getUsername()).equals(key))
                .findFirst()
                .orElse(null);
    }

    private static String collationKey(String value) {
        return value.replaceAll(" +$", "").toLowerCase(java.util.Locale.ROOT);
    }

    private SysUser namedAdmin(Long id, String username) {
        SysUser user = admin(id);
        user.setUsername(username);
        return user;
    }

    private SysUser admin(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }

    private UsernamePasswordAuthenticationToken breakGlassAuthentication() {
        SysUser user = admin(1L);
        user.setUsername("BG-01");
        var authorities = java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        LoginUser principal = new LoginUser(user, authorities);
        return new UsernamePasswordAuthenticationToken(principal, "n/a", authorities);
    }
}
