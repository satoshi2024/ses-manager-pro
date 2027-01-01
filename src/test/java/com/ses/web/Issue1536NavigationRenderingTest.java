package com.ses.web;

import com.ses.config.LoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.Menu;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.service.AuditLogService;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #1536 P0・P1 の実 Thymeleaf 描画検証。
 * 文字列検査では検出できない bootstrap・break-glass・.create 拒否・エラー画面・選択状態・重複・見出し非表示を検証する。
 */
@SpringBootTest(properties = "app.security.oidc.break-glass-usernames=BG-01")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class Issue1536NavigationRenderingTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MenuCacheService menuCacheService;
    @MockitoBean
    private AuthorizationService authorizationService;
    @MockitoBean
    private BreakGlassIncidentMapper incidentMapper;
    @MockitoBean
    private PersistentSessionService persistentSessionService;
    @MockitoBean
    private ProductionBootstrapMode productionBootstrapMode;
    @MockitoBean
    private MfaService mfaService;
    @MockitoBean
    private AuditLogService auditLogService;

    private void stubCommonMenus() {
        List<Menu> all = List.of(
                menu("dashboard", "/dashboard", "/api/dashboard"),
                menu("todo", "/todo", "/api/tasks"),
                menu("approval", "/approval", "/api/approval"),
                menu("engineer", "/engineer", "/api/engineers"),
                menu("project", "/project", "/api/projects"),
                menu("customer", "/customer", "/api/customers"),
                menu("proposal", "/proposal", "/api/proposals"),
                menu("contract", "/contract", "/api/contracts"),
                menu("document-archive", "/document", "/api/documents"),
                menu("work-record", "/work-record", "/api/work-records"),
                menu("acceptance", "/acceptance", "/api/acceptances"),
                menu("monthly-closing", "/monthly-closing", "/api/monthly-closing"),
                menu("health-worker", "/health", "/api/health-workers"),
                menu("health-checkup", "/health/checkups", "/api/health-checks"),
                menu("health-doctor-interview", "/health/doctor-interviews", "/api/doctor-interviews"),
                menu("health-stress-check", "/health/stress-checks", "/api/stress-checks"),
                menu("user", "/user", "/api/users"),
                menu("system-config", "/system-config", "/api/system-configs"),
                menu("myDashboard", "/my/dashboard", "/api/my/dashboard"),
                menu("myProfile", "/my/profile", "/api/my/profile"));
        when(menuCacheService.getAllMenus()).thenReturn(all);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
    }

    @Test
    void 発行法人プロフィールとシステム設定で一方だけが強調され管理見出しが開く() throws Exception {
        stubCommonMenus();
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        RequestPostProcessor admin = userAuth(1L, "admin", "管理者");

        String issuerHtml = mockMvc.perform(get("/system-config/issuer-profile").with(admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(linkClass(issuerHtml, "/system-config/issuer-profile"))
                .contains("active")
                .contains("sidebar-submenu-link");
        assertThat(linkClass(issuerHtml, "/system-config")).doesNotContain("active");
        assertThat(issuerHtml)
                .contains("class=\"collapse show\" id=\"nav-section-admin\"")
                .containsPattern("aria-controls=\"nav-section-admin\"[^>]*aria-expanded=\"true\"");
        assertThat(linkClass(issuerHtml, "/document/disposal")).contains("sidebar-submenu-link");
        assertThat(linkClass(issuerHtml, "/health/checkups")).doesNotContain("sidebar-submenu-link");

        String configHtml = mockMvc.perform(get("/system-config").with(admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(linkClass(configHtml, "/system-config")).contains("active");
        assertThat(linkClass(configHtml, "/system-config/issuer-profile")).doesNotContain("active");
    }

    @Test
    void bootstrapセッションは403になる導線を出さず許可された導線だけ残す() throws Exception {
        stubCommonMenus();
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(productionBootstrapMode.isActive()).thenReturn(true);
        when(productionBootstrapMode.isRequested()).thenReturn(true);
        when(productionBootstrapMode.allowsMfaEnrollment(any(), any())).thenReturn(true);

        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(ProductionBootstrapMode.SESSION_USER_ATTRIBUTE, 1L);
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(1L, "default", MfaEvidenceMethod.TOTP, Instant.now()));

        String html = mockMvc.perform(get("/user/list").session(session).with(userAuth(1L, "admin", "管理者")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String sidebar = slice(html, "<aside", "</aside>");
        assertThat(sidebar).contains("href=\"/user/list\"");
        assertThat(sidebar).doesNotContain(
                "href=\"/dashboard\"", "href=\"/engineer/list\"", "href=\"/project/list\"",
                "href=\"/system-config\"", "href=\"/profile/health\"", "id=\"nav-section-hr\"");

        String header = slice(html, "<header", "</header>");
        assertThat(header).doesNotContain(
                "id=\"global-search-btn\"", "id=\"quickAddDropdown\"", "id=\"notificationDropdown\"",
                "href=\"/profile/health\"", "href=\"/profile/calendar\"");
        assertThat(header).contains(
                "id=\"open-password-modal\"", "href=\"/security/settings\"", "action=\"/logout\"");
        assertThat(html).doesNotContain("id=\"globalSearchModal\"");
    }

    @Test
    void breakGlassセッションはsearch_viewと各許可範囲に合わせて導線を出し分ける() throws Exception {
        stubCommonMenus();
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);

        // search.view と engineer.view・engineer.create のみ許可
        when(incidentMapper.selectByIdAndTenant("default", 10L))
                .thenReturn(activeIncident(10L, "engineer.view,engineer.create,search.view"));
        String withSearch = mockMvc.perform(get("/engineer/list")
                        .session(breakGlassSession(10L)).with(userAuth(1L, "BG-01", "管理者")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(withSearch)
                .contains("id=\"global-search-btn\"")
                .contains("id=\"globalSearchModal\"")
                .contains("id=\"quickAddDropdown\"")
                .contains("href=\"/engineer/list?action=new\"")
                .doesNotContain("href=\"/project/list?action=new\"")
                .doesNotContain("href=\"/profile/health\"")
                .doesNotContain("href=\"/profile/calendar\"")
                .doesNotContain("id=\"open-password-modal\"")
                .doesNotContain("id=\"passwordChangeModal\"")
                .doesNotContain("id=\"notificationDropdown\"")
                .doesNotContain("id=\"nav-section-hr\"");

        // search.view なし、profile.view・profile.update・engineer.view のみ（engineer.create なし）
        when(incidentMapper.selectByIdAndTenant("default", 11L))
                .thenReturn(activeIncident(11L, "engineer.view,profile.view,profile.update"));
        String withoutSearch = mockMvc.perform(get("/engineer/list")
                        .session(breakGlassSession(11L)).with(userAuth(1L, "BG-01", "管理者")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(withoutSearch)
                .doesNotContain("id=\"global-search-btn\"")
                .doesNotContain("id=\"globalSearchModal\"")
                .doesNotContain("id=\"quickAddDropdown\"")
                .doesNotContain("href=\"/profile/calendar\"")
                .contains("href=\"/profile/health\"")
                .contains("id=\"open-password-modal\"")
                .contains("id=\"passwordChangeModal\"");
    }

    @Test
    void 要員の通知に余分な区切り線が無く自分の健康は自分の情報にだけ出る() throws Exception {
        stubCommonMenus();
        when(menuCacheService.getMenuKeysByRole("要員")).thenReturn(List.of("myDashboard", "myProfile"));
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);

        String html = mockMvc.perform(get("/my/dashboard").with(userAuth(2L, "member1", "要員")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String notificationMenu = slice(html, "aria-labelledby=\"notificationDropdown\"", "</ul>");
        assertThat(notificationMenu).doesNotContain("dropdown-divider").doesNotContain("href=\"/todo\"");

        String sidebar = slice(html, "<aside", "</aside>");
        assertThat(countOccurrences(sidebar, "href=\"/profile/health\"")).isEqualTo(1);
        assertThat(sidebar).contains("id=\"nav-section-my-info\"").doesNotContain("id=\"nav-section-hr\"");
        assertThat(html).doesNotContain("id=\"global-search-btn\"").doesNotContain("id=\"globalSearchModal\"");
    }

    @Test
    void マネージャーのよく使うは3件で承認は1か所だけになり0件なら見出しも消える() throws Exception {
        stubCommonMenus();
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        RequestPostProcessor manager = userAuth(3L, "mgr1", "マネージャー");

        when(menuCacheService.getMenuKeysByRole("マネージャー"))
                .thenReturn(List.of("dashboard", "approval", "work-record", "acceptance", "monthly-closing"));
        String html = mockMvc.perform(get("/dashboard").with(manager))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String sidebar = slice(html, "<aside", "</aside>");
        assertThat(countOccurrences(sidebar, "data-nav-favorite=\"true\"")).isEqualTo(3);
        assertThat(countOccurrences(sidebar, "href=\"/approval/inbox\"")).isEqualTo(1);

        when(menuCacheService.getMenuKeysByRole("マネージャー")).thenReturn(List.of("dashboard", "approval"));
        String noFavorites = mockMvc.perform(get("/dashboard").with(manager))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // HTML コメント内の説明文は除外して見出しラベルの有無を確認する
        String noFavSidebar = slice(noFavorites, "<aside", "</aside>")
                .replaceAll("(?s)<!--.*?-->", "");
        assertThat(noFavSidebar)
                .doesNotContain("data-nav-favorite=\"true\"")
                .doesNotContain("よく使う")
                .doesNotContain("id=\"nav-section-hr\"");
    }

    @Test
    void create拒否グループは通常画面でも404エラー画面でも同じ新規作成項目だけを出す() throws Exception {
        stubCommonMenus();
        when(menuCacheService.getMenuKeysByRole("営業"))
                .thenReturn(List.of("dashboard", "engineer", "project", "customer", "proposal", "contract"));
        when(authorizationService.isAllowed(any(), anyString())).thenAnswer(invocation -> {
            String action = invocation.getArgument(1, String.class);
            return !List.of("engineer.create", "proposal.create", "contract.create").contains(action);
        });
        RequestPostProcessor sales = userAuth(4L, "sales1", "営業");

        String dashboardHtml = mockMvc.perform(get("/dashboard").with(sales))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertQuickAddOnlyProjectAndCustomer(dashboardHtml);

        // 実運用では元要求が CsrfFilter を通って _csrf 属性を付けた状態で /error へディスパッチされる
        var errorResult = mockMvc.perform(get("/error")
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/no-such-page")
                        .requestAttr("_csrf", new org.springframework.security.web.csrf.DefaultCsrfToken(
                                "X-XSRF-TOKEN", "_csrf", "test-token"))
                        .header("Accept", "text/html")
                        .with(sales))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(errorResult.getModelAndView()).isNotNull();
        assertThat(errorResult.getModelAndView().getViewName()).isEqualTo("error-layout");
        assertQuickAddOnlyProjectAndCustomer(errorResult.getResponse().getContentAsString());

        // クエリパラメータ allowedMenus が付いても binding = false により上書きされず、
        // allowedMenus の計算も 1 リクエストにつき 1 回だけで済むこと
        when(menuCacheService.getMenuKeysByRole("営業")).thenReturn(List.of("dashboard"));
        String tamperedHtml = mockMvc.perform(get("/dashboard")
                        .param("allowedMenus", "engineer", "project")
                        .with(sales))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(tamperedHtml).doesNotContain("id=\"quickAddDropdown\"");

        // break-glass では allowedMenus の二重計算が無く、menu ごとの incident 参照が増えないこと
        org.mockito.Mockito.clearInvocations(incidentMapper);
        when(incidentMapper.selectByIdAndTenant("default", 10L))
                .thenReturn(activeIncident(10L, "engineer.view,engineer.create,search.view"));
        mockMvc.perform(get("/engineer/list")
                        .session(breakGlassSession(10L)).with(userAuth(1L, "BG-01", "管理者")))
                .andExpect(status().isOk());
        // validateBoundSession 1 + allowedMenus 14（20 件 − 要員専用 2 件 − 健康 4 件）
        // + search.view 1 + profile.view 1 + profile.update 1 = 18 回（engineer.create は上の stub で拒否）。
        // 要員の画面は削除ボタンの可否（engineer.delete。#1770）をもう 1 回判定するので 19 回。
        // allowedMenus を二重計算していた場合は 33 回になる。
        org.mockito.Mockito.verify(incidentMapper, org.mockito.Mockito.times(19))
                .selectByIdAndTenant("default", 10L);

        // 全 5 件の .create を拒否したときはボタン自体が出ない
        when(menuCacheService.getMenuKeysByRole("営業"))
                .thenReturn(List.of("dashboard", "engineer", "project", "customer", "proposal", "contract"));
        when(authorizationService.isAllowed(any(), anyString())).thenAnswer(invocation -> {
            String action = invocation.getArgument(1, String.class);
            return !action.endsWith(".create");
        });
        String noCreateHtml = mockMvc.perform(get("/dashboard").with(sales))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(noCreateHtml).doesNotContain("id=\"quickAddDropdown\"");
    }

    private static void assertQuickAddOnlyProjectAndCustomer(String html) {
        String header = slice(html, "<header", "</header>");
        assertThat(header)
                .contains("id=\"quickAddDropdown\"")
                .contains("href=\"/project/list?action=new\"")
                .contains("href=\"/customer/list?action=new\"")
                .doesNotContain("href=\"/engineer/list?action=new\"")
                .doesNotContain("href=\"/proposal/kanban?action=new\"")
                .doesNotContain("href=\"/contract/list?action=new\"");
        String quickAdd = slice(header, "aria-labelledby=\"quickAddDropdown\"", "</ul>");
        assertThat(quickAdd).doesNotContain("dropdown-divider");
    }

    private static RequestPostProcessor userAuth(Long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRealName(username);
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        Authentication auth = new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities), null, authorities);
        return authentication(auth);
    }

    private static MockHttpSession breakGlassSession(Long incidentId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, incidentId);
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(1L, "default", MfaEvidenceMethod.TOTP, Instant.now()));
        return session;
    }

    private static BreakGlassIncident activeIncident(Long id, String allowedActions) {
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setId(id);
        incident.setTenantId("default");
        incident.setStatus("ACTIVE");
        incident.setIdpOutageConfirmed(1);
        incident.setApprovedBy1(11L);
        incident.setApprovedBy2(12L);
        incident.setEnabledFrom(LocalDateTime.now().minusMinutes(1));
        incident.setEnabledUntil(LocalDateTime.now().plusMinutes(30));
        incident.setAllowedActions(allowedActions);
        return incident;
    }

    private static Menu menu(String key, String pathPrefix, String apiPrefix) {
        Menu menu = new Menu();
        menu.setMenuKey(key);
        menu.setPathPrefix(pathPrefix);
        menu.setApiPrefix(apiPrefix);
        return menu;
    }

    private static String linkClass(String html, String href) {
        Matcher matcher = Pattern.compile(
                "<a\\s+[^>]*href=\"" + Pattern.quote(href) + "\"[^>]*>").matcher(html);
        assertThat(matcher.find()).as("link %s exists", href).isTrue();
        Matcher cls = Pattern.compile("class=\"([^\"]*)\"").matcher(matcher.group());
        assertThat(cls.find()).as("link %s has class", href).isTrue();
        return cls.group(1);
    }

    private static String slice(String text, String startToken, String endToken) {
        int start = text.indexOf(startToken);
        assertThat(start).as("start token: %s", startToken).isGreaterThanOrEqualTo(0);
        int end = text.indexOf(endToken, start);
        assertThat(end).as("end token: %s", endToken).isGreaterThan(start);
        return text.substring(start, end + endToken.length());
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        return count;
    }
}
