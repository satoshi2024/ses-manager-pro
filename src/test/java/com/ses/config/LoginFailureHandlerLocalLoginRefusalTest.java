package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.BreakGlassService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * D-P3-1: local login が許されていない利用者への拒否（パスワード照合前）を失敗回数に数えないこと、
 * パスワードを照合する経路の失敗は従来どおり数えることを、実 {@link DaoAuthenticationProvider} が投げる例外で固定する。
 */
class LoginFailureHandlerLocalLoginRefusalTest {

    private static final String OIDC_ADMIN = "oidc-admin";
    private static final String BREAK_GLASS = "bg-operator";

    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final BreakGlassService breakGlassService = mock(BreakGlassService.class);
    private final AccountLockService accountLockService = mock(AccountLockService.class);

    @Test
    void local_login無効の利用者への拒否は何回送られても失敗回数に数えない() throws Exception {
        DaoAuthenticationProvider provider = provider(false);
        when(sysUserMapper.selectByUsername(OIDC_ADMIN)).thenReturn(user(OIDC_ADMIN, "Correct2026x"));
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        for (int attempt = 0; attempt < 10; attempt++) {
            // 正しいパスワードでも誤りでも、パスワード照合前に拒否される
            String password = attempt % 2 == 0 ? "wrong-" + attempt : "Correct2026x";
            AuthenticationException failure = authenticate(provider, OIDC_ADMIN, password);
            assertThat(failure).as("DaoAuthenticationProvider は loadUserByUsername の例外を包む")
                    .isInstanceOf(InternalAuthenticationServiceException.class)
                    .hasCauseInstanceOf(LocalLoginDisabledException.class);
            assertThat(LocalLoginDisabledException.isCauseOf(failure)).isTrue();

            MockHttpServletResponse response = new MockHttpServletResponse();
            handler.onAuthenticationFailure(loginRequest(OIDC_ADMIN), response, failure);
            assertThat(response.getRedirectedUrl()).as("遷移先は他の失敗と同じ").isEqualTo("/login?error");
        }

        verify(accountLockService, never()).onLoginFailure(anyString());
    }

    @Test
    void break_glassのパスワード誤りは従来どおり毎回数える() throws Exception {
        DaoAuthenticationProvider provider = provider(false);
        when(sysUserMapper.selectByUsername(BREAK_GLASS)).thenReturn(user(BREAK_GLASS, "BreakGlass2026x"));
        when(breakGlassService.isLoginAllowed(BREAK_GLASS)).thenReturn(true);
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        for (int attempt = 0; attempt < 5; attempt++) {
            AuthenticationException failure = authenticate(provider, BREAK_GLASS, "wrong-" + attempt);
            assertThat(failure).isInstanceOf(BadCredentialsException.class);
            assertThat(LocalLoginDisabledException.isCauseOf(failure)).isFalse();
            handler.onAuthenticationFailure(loginRequest(BREAK_GLASS), new MockHttpServletResponse(), failure);
        }

        verify(accountLockService, times(5)).onLoginFailure(BREAK_GLASS);
    }

    @Test
    void break_glass判定でASCIIの大文字小文字を区別しなくても_表記違いのbreak_glassは照合して数えOIDC管理者は数えない() throws Exception {
        // MySQL の utf8mb4_unicode_ci では ASCII の表記違いの入力も同じ行へ解決される（mapper の mock で再現する）。break-glass 判定
        // （OidcSecurityProperties.isBreakGlassUsername）を ASCII の大文字小文字を区別しない比較にした後も（X3-2）、break-glass 口座は正確な名前と
        // 同じくパスワードを照合して数え、OIDC 管理者の表記違いはパスワード照合前に拒否して数えない（D-P3-1 の防護を弱めない）。
        OidcSecurityProperties breakGlassNames = new OidcSecurityProperties();
        breakGlassNames.setBreakGlassUsernames(java.util.Set.of(BREAK_GLASS));
        when(breakGlassService.isLoginAllowed(anyString()))
                .thenAnswer(invocation -> breakGlassNames.isBreakGlassUsername(invocation.getArgument(0)));
        when(sysUserMapper.selectByUsername("BG-Operator")).thenReturn(user(BREAK_GLASS, "BreakGlass2026x"));
        when(sysUserMapper.selectByUsername("OIDC-Admin")).thenReturn(user(OIDC_ADMIN, "Correct2026x"));
        DaoAuthenticationProvider provider = provider(false);
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        for (int attempt = 0; attempt < 3; attempt++) {
            AuthenticationException breakGlassFailure = authenticate(provider, "BG-Operator", "wrong-" + attempt);
            assertThat(breakGlassFailure).isInstanceOf(BadCredentialsException.class);
            handler.onAuthenticationFailure(loginRequest("BG-Operator"), new MockHttpServletResponse(), breakGlassFailure);

            AuthenticationException oidcFailure = authenticate(provider, "OIDC-Admin", "Correct2026x");
            assertThat(LocalLoginDisabledException.isCauseOf(oidcFailure)).isTrue();
            handler.onAuthenticationFailure(loginRequest("OIDC-Admin"), new MockHttpServletResponse(), oidcFailure);
        }

        verify(accountLockService, times(3)).onLoginFailure("BG-Operator");
        verify(accountLockService, never()).onLoginFailure("OIDC-Admin");
    }

    @Test
    void local_login有効の利用者のパスワード誤りは従来どおり数える() throws Exception {
        DaoAuthenticationProvider provider = provider(true);
        when(sysUserMapper.selectByUsername("local-user")).thenReturn(user("local-user", "Local2026x"));
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        AuthenticationException failure = authenticate(provider, "local-user", "wrong");
        assertThat(failure).isInstanceOf(BadCredentialsException.class);
        handler.onAuthenticationFailure(loginRequest("local-user"), new MockHttpServletResponse(), failure);

        verify(accountLockService).onLoginFailure("local-user");
    }

    @Test
    void 汎用のDisabledExceptionとロック中の扱いは変えない() throws Exception {
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        // 利用停止（status=0）などの DisabledException は従来どおり数える（本修正の対象は local login 拒否だけ）
        handler.onAuthenticationFailure(loginRequest("disabled-user"), new MockHttpServletResponse(),
                new DisabledException("User is disabled"));
        verify(accountLockService).onLoginFailure("disabled-user");

        MockHttpServletResponse locked = new MockHttpServletResponse();
        handler.onAuthenticationFailure(loginRequest("locked-user"), locked, new LockedException("locked"));
        assertThat(locked.getRedirectedUrl()).as("停止中かどうかを応答で区別させない").isEqualTo("/login?error");
        verify(accountLockService, never()).onLoginFailure("locked-user");
    }

    @Test
    void bootstrap有効期間中のadminはパスワードを照合し誤りを従来どおり数える() throws Exception {
        ProductionBootstrapMode bootstrap = mock(ProductionBootstrapMode.class);
        when(bootstrap.isBootstrapLoginAllowed(eq("admin"), any())).thenReturn(true);
        DaoAuthenticationProvider provider = provider(false, bootstrap);
        when(sysUserMapper.selectByUsername("admin")).thenReturn(user("admin", "Bootstrap2026x"));
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        AuthenticationException failure = authenticate(provider, "admin", "wrong");
        assertThat(failure).isInstanceOf(BadCredentialsException.class);
        assertThat(LocalLoginDisabledException.isCauseOf(failure)).isFalse();
        handler.onAuthenticationFailure(loginRequest("admin"), new MockHttpServletResponse(), failure);

        verify(accountLockService).onLoginFailure("admin");
    }

    @Test
    void bootstrap期限切れのadminはパスワード照合前に拒否し数えない() throws Exception {
        ProductionBootstrapMode bootstrap = mock(ProductionBootstrapMode.class);
        when(bootstrap.isBootstrapLoginAllowed(eq("admin"), any())).thenReturn(false);
        DaoAuthenticationProvider provider = provider(false, bootstrap);
        when(sysUserMapper.selectByUsername("admin")).thenReturn(user("admin", "Bootstrap2026x"));
        LoginFailureHandler handler = new LoginFailureHandler(accountLockService);

        for (String password : List.of("wrong", "Bootstrap2026x")) {
            AuthenticationException failure = authenticate(provider, "admin", password);
            assertThat(LocalLoginDisabledException.isCauseOf(failure)).isTrue();
            MockHttpServletResponse response = new MockHttpServletResponse();
            handler.onAuthenticationFailure(loginRequest("admin"), response, failure);
            assertThat(response.getRedirectedUrl()).isEqualTo("/login?error");
        }

        verify(accountLockService, never()).onLoginFailure(anyString());
    }

    // ---------------------------------------------------------------- ENT-AUTH-A: local login を開けても守る口座

    /**
     * local login が有効でも、break-glass の名前は許可（有効な incident）が無ければパスワード照合の前に拒否する。照合すると、正しい
     * パスワードは LoginSuccessHandler の拒否（500）、誤りは /login?error になり、当否を外から区別できた。
     */
    @Test
    void local_login有効でもbreak_glassは許可が無ければ照合前に拒否し正誤を区別させず数えない() throws Exception {
        DaoAuthenticationProvider provider = provider(true, null, "default", java.util.Set.of(BREAK_GLASS));
        when(sysUserMapper.selectByUsername(anyString())).thenReturn(user(BREAK_GLASS, "BreakGlass2026x"));

        // 表記揺れ（照合順序で同じ行へ解決される大文字小文字・前後空白・設定名に一致しない非ASCIIの表記）も同じ
        for (String input : List.of(BREAK_GLASS, "BG-Operator", " " + BREAK_GLASS, "ｂｇ-operator")) {
            assertRefusedWithoutCounting(provider, input, "BreakGlass2026x");
        }

        // 対照: 同じ構成で、許可があれば正しいパスワードは通り、誤りは数える
        when(breakGlassService.isLoginAllowed(BREAK_GLASS)).thenReturn(true);
        assertAuthenticatesAndCountsFailure(provider, BREAK_GLASS, "BreakGlass2026x");
    }

    /** prod の初期管理者 admin は、bootstrap の許可が無ければ local login が有効でも照合の前に拒否する。 */
    @Test
    void local_login有効でもprodの初期管理者はbootstrapの許可が無ければ照合前に拒否し正誤を区別させない() throws Exception {
        when(sysUserMapper.selectByUsername(anyString())).thenReturn(user("admin", "Bootstrap2026x"));

        // bootstrap が無効・期限切れ（有効だが期限を過ぎた）のどちらでも拒否する
        for (ProductionBootstrapMode mode : List.of(bootstrapMode(true, false), expiredBootstrapMode())) {
            DaoAuthenticationProvider provider = provider(true, mode);
            for (String input : List.of("admin", "ADMIN", " admin", "ａｄｍｉｎ")) {
                assertRefusedWithoutCounting(provider, input, "Bootstrap2026x");
            }
        }

        // 対照: bootstrap が有効なら正しいパスワードは通り、誤りは数える
        assertAuthenticatesAndCountsFailure(provider(true, bootstrapMode(true, true)), "admin", "Bootstrap2026x");
    }

    /** prod 以外（dev・test）の admin は通常の利用者で、local login を従来どおり使える。 */
    @Test
    void prod以外のadminは通常の利用者として従来どおりlocal_loginできる() throws Exception {
        when(sysUserMapper.selectByUsername("admin")).thenReturn(user("admin", "admin123"));

        assertAuthenticatesAndCountsFailure(provider(true, bootstrapMode(false, false)), "admin", "admin123");
    }

    /** break-glass の名前に入れた口座は、bootstrap が有効でも bootstrap の許可では通さない（incident だけが開ける）。 */
    @Test
    void break_glassの名前の口座はbootstrapの許可では開かない() {
        DaoAuthenticationProvider provider = provider(false, bootstrapMode(true, true), "default",
                java.util.Set.of("admin"));
        when(sysUserMapper.selectByUsername("admin")).thenReturn(user("admin", "Bootstrap2026x"));

        for (String password : List.of("Bootstrap2026x", "wrong")) {
            assertThat(LocalLoginDisabledException.isCauseOf(authenticate(provider, "admin", password))).isTrue();
        }
        // 対照: break-glass の許可があれば通る
        when(breakGlassService.isLoginAllowed("admin")).thenReturn(true);
        assertThat(provider.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated("admin", "Bootstrap2026x")).isAuthenticated()).isTrue();
    }

    /** 設定の tenant と違う利用者は、どの許可があってもパスワード照合の前に拒否する（OIDC の tenant の検査と揃える）。 */
    @Test
    void 設定のtenantと違う利用者は照合前に拒否し正誤を区別させず数えない() throws Exception {
        DaoAuthenticationProvider provider = provider(true);
        for (String tenantId : java.util.Arrays.asList("other", "DEFAULT", "", null)) {
            SysUser other = user("local-user", "Local2026x");
            other.setTenantId(tenantId);
            when(sysUserMapper.selectByUsername("local-user")).thenReturn(other);
            assertRefusedWithoutCounting(provider, "local-user", "Local2026x");
        }

        // break-glass・bootstrap の許可があっても、tenant が違えば拒否する
        SysUser breakGlass = user(BREAK_GLASS, "BreakGlass2026x");
        breakGlass.setTenantId("other");
        when(sysUserMapper.selectByUsername(BREAK_GLASS)).thenReturn(breakGlass);
        when(breakGlassService.isLoginAllowed(BREAK_GLASS)).thenReturn(true);
        assertRefusedWithoutCounting(provider(false), BREAK_GLASS, "BreakGlass2026x");
        SysUser admin = user("admin", "Bootstrap2026x");
        admin.setTenantId("other");
        when(sysUserMapper.selectByUsername("admin")).thenReturn(admin);
        assertRefusedWithoutCounting(provider(false, bootstrapMode(true, true)), "admin", "Bootstrap2026x");

        // 対照: 同じ構成で、設定の tenant の利用者は通り、誤りは数える
        when(sysUserMapper.selectByUsername("local-user")).thenReturn(user("local-user", "Local2026x"));
        assertAuthenticatesAndCountsFailure(provider, "local-user", "Local2026x");
        // 対照: 設定の tenant が無い構成（tenant を照合できない）は従来どおり照合する
        SysUser unscoped = user("local-user", "Local2026x");
        unscoped.setTenantId("other");
        when(sysUserMapper.selectByUsername("local-user")).thenReturn(unscoped);
        assertThat(provider(true, null, " ", java.util.Set.of()).authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated("local-user", "Local2026x")).isAuthenticated()).isTrue();
    }

    /** 正しいパスワードと誤りで、例外の種類・遷移先・計数のどれも変わらない（パスワードの当否を判定していない）。 */
    private void assertRefusedWithoutCounting(DaoAuthenticationProvider provider, String input, String correctPassword)
            throws Exception {
        AccountLockService lock = mock(AccountLockService.class);
        LoginFailureHandler handler = new LoginFailureHandler(lock);
        for (String password : List.of(correctPassword, "wrong-" + correctPassword)) {
            AuthenticationException failure = authenticate(provider, input, password);
            assertThat(failure).as("%s は照合前に拒否する", input)
                    .isInstanceOf(InternalAuthenticationServiceException.class);
            assertThat(LocalLoginDisabledException.isCauseOf(failure)).as("%s は照合前に拒否する", input).isTrue();
            MockHttpServletResponse response = new MockHttpServletResponse();
            handler.onAuthenticationFailure(loginRequest(input), response, failure);
            assertThat(response.getRedirectedUrl()).isEqualTo("/login?error");
        }
        verify(lock, never()).onLoginFailure(anyString());
    }

    private void assertAuthenticatesAndCountsFailure(DaoAuthenticationProvider provider, String username,
                                                     String correctPassword) throws Exception {
        AccountLockService lock = mock(AccountLockService.class);
        AuthenticationException failure = authenticate(provider, username, "wrong-" + correctPassword);
        assertThat(failure).isInstanceOf(BadCredentialsException.class);
        new LoginFailureHandler(lock).onAuthenticationFailure(loginRequest(username), new MockHttpServletResponse(),
                failure);
        verify(lock).onLoginFailure(username);
        assertThat(provider.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(username, correctPassword)).isAuthenticated()).isTrue();
    }

    private static final java.time.Instant BOOTSTRAP_NOW = java.time.Instant.parse("2026-11-13T09:00:00Z");

    private static ProductionBootstrapMode bootstrapMode(boolean production, boolean enabled) {
        ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
        properties.setEnabled(enabled);
        properties.setExpiresAt("2026-11-13T20:00:00+09:00");
        ProductionBootstrapMode mode = new ProductionBootstrapMode(properties, production,
                java.time.Clock.fixed(BOOTSTRAP_NOW, java.time.ZoneOffset.UTC), ProductionBootstrapModeTest.notCompletedLatch());
        mode.validateAtStartup();
        return mode;
    }

    private static ProductionBootstrapMode expiredBootstrapMode() {
        ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
        properties.setEnabled(true);
        properties.setExpiresAt("2026-11-13T20:00:00+09:00");
        ProductionBootstrapModeTest.MutableClock clock = new ProductionBootstrapModeTest.MutableClock(BOOTSTRAP_NOW);
        ProductionBootstrapMode mode = new ProductionBootstrapMode(properties, true, clock,
                ProductionBootstrapModeTest.notCompletedLatch());
        mode.validateAtStartup();
        clock.set(BOOTSTRAP_NOW.plusSeconds(3 * 3600));
        assertThat(mode.isActive()).isFalse();
        return mode;
    }

    private DaoAuthenticationProvider provider(boolean localLoginEnabled) {
        return provider(localLoginEnabled, null);
    }

    private DaoAuthenticationProvider provider(boolean localLoginEnabled, ProductionBootstrapMode bootstrap) {
        return provider(localLoginEnabled, bootstrap, "default", java.util.Set.of());
    }

    private DaoAuthenticationProvider provider(boolean localLoginEnabled, ProductionBootstrapMode bootstrap,
                                               String tenantId, java.util.Set<String> breakGlassUsernames) {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setLocalLoginEnabled(localLoginEnabled);
        properties.setTenantId(tenantId);
        properties.setBreakGlassUsernames(breakGlassUsernames);
        LocalPasswordLoginPolicy policy = new LocalPasswordLoginPolicy(properties);
        if (bootstrap != null) {
            policy.setProductionBootstrapMode(bootstrap);
        }
        CustomUserDetailsService userDetailsService = new CustomUserDetailsService(sysUserMapper, properties,
                breakGlassService, policy, NoOpPasswordEncoder.getInstance());
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(NoOpPasswordEncoder.getInstance());
        return provider;
    }

    private static AuthenticationException authenticate(DaoAuthenticationProvider provider, String username,
                                                        String password) {
        return catchThrowableOfType(() -> provider.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(username, password)),
                AuthenticationException.class);
    }

    private static MockHttpServletRequest loginRequest(String username) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        request.setParameter("username", username);
        return request;
    }

    private static SysUser user(String username, String password) {
        SysUser user = new SysUser();
        user.setId(31L);
        user.setUsername(username);
        user.setPassword(password);
        user.setRole("管理者");
        user.setStatus(1);
        user.setDeletedFlag(0);
        user.setTenantId("default");
        return user;
    }
}
