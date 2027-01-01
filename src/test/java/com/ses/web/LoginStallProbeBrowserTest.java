package com.ses.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ENT-AUTH-F1: ログインの方式 LOCAL の最初の設定を、実 Chrome（CDP）の 375px 幅で一通り操作する。login の画面の入口は form と
 * 「初めての方」だけ（企業の SSO の入口は無い）→ 「初めての方」から設定の画面 → 管理者から受け取った設定コードを入力 → パスワード →
 * 認証アプリ → 回復コードの保管 → ログイン → 確認コード（端末を覚える）→ 業務の画面 → ログアウト → パスワードだけで業務の画面（#1527）。判定の部品は差し替えず、方式 LOCAL の本物の判定
 * （{@code DefaultMfaRequirementPolicy}）で、作った利用者を一般の local の利用者として扱う。
 */
@Tag("browser")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"app.security.login-mode=LOCAL",
        "app.security.login-throttle.per-source-restricted=5000", "app.security.login-throttle.per-source=5000"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LoginStallProbeBrowserTest {

    private String USERNAME;
    private static volatile int MODE;
    private static boolean ACTIVATION;
    /** 修正前の応答（静的ファイルでも token を発行する）を再現するか。 */
    private static volatile boolean OLD;
    private static final String PASSWORD = "Local-Mode-First-2026";
    private static final String DB_NAME = "login_stall_" + UUID.randomUUID().toString().replace("-", "");
    private static final AdvancingClock CLOCK = new AdvancingClock();
    private static final Path UPLOAD_DIR = createTempDirectory("local-mode-first-uploads-");

    @TestConfiguration
    static class ClockConfiguration {

        /** 遅い server を再現する（調査用）。 */
        @Bean
        jakarta.servlet.Filter probeDelay() {
            return (request, response, chain) -> {
                int mode = MODE;
                var http = (jakarta.servlet.http.HttpServletRequest) request;
                if (OLD && com.ses.common.util.SecurityInfrastructureUtils.isBackgroundAsset(http)
                        && (http.getCookies() == null || java.util.Arrays.stream(http.getCookies()).noneMatch(c -> "XSRF-TOKEN".equals(c.getName())))) {
                    ((jakarta.servlet.http.HttpServletResponse) response).addHeader("Set-Cookie", "XSRF-TOKEN=" + UUID.randomUUID() + "; Path=/; SameSite=Lax");
                }
                boolean asset = ((jakarta.servlet.http.HttpServletRequest) request).getRequestURI().matches("/(css|js|lib)/.*");
                int max = mode == 1 && asset ? 150 : mode == 2 && asset ? 600 : mode == 3 ? 250 : 0;
                if (max > 0) {
                    try { Thread.sleep(java.util.concurrent.ThreadLocalRandom.current().nextInt(max)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                chain.doFilter(request, response);
            };
        }

        @Bean
        @Primary
        Clock localModeFirstSetupClock() {
            return CLOCK;
        }
    }

    /** 確認コードの次の区切りへ、待たずに進める時計。 */
    private static final class AdvancingClock extends Clock {

        private volatile Duration offset = Duration.ZERO;

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.offset(Clock.system(zone), offset);
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset);
        }

        private void advance(Duration duration) {
            offset = offset.plus(duration);
        }
    }

    @DynamicPropertySource
    static void registerIsolatedProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:" + DB_NAME + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL");
        registry.add("app.upload.base-path", () -> UPLOAD_DIR.toAbsolutePath().toString());
    }

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private UserActivationService activationService;

    @AfterAll
    static void removeTempUploadDir() {
        deleteRecursively(UPLOAD_DIR);
    }

    @Test
    @DisplayName("ENT-AUTH-F1: LOCAL の方式で「初めての方」から設定コード・パスワード・認証アプリを設定してログインする（375px）")
    void repeat() throws Exception {
        int failed = 0;
        for (int i = 0; i < 8; i++) {
            USERNAME = "stall_user_" + i;
            MODE = i % 2;
            OLD = false;
            ACTIVATION = false;
            java.util.List<Thread> load = new java.util.ArrayList<>();
            if (MODE >= 4) {
                for (int t = 0; t < (MODE == 4 ? 4 : 12); t++) {
                    Thread thread = new Thread(() -> { while (!Thread.currentThread().isInterrupted()) { Math.sin(System.nanoTime()); } });
                    thread.setDaemon(true); thread.start(); load.add(thread);
                }
            }
            try { once(); } catch (AssertionError | Exception e) { failed++; System.err.println("[PROBE] " + i + " old=" + OLD + " activation=" + ACTIVATION + " mode=" + MODE + " " + e.getMessage()); }
            load.forEach(Thread::interrupt);
        }
        System.err.println("[PROBE] failed " + failed + "/8");
        assertEquals(0, failed);
    }

    void once() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'not-known-to-anyone', '最初の利用者', '要員', 1, 0, 0, 0)",
                USERNAME);
        Long userId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, USERNAME);
        String code = activationService.issue(userId, "admin", userId, UserActivationPurpose.INITIAL, false).code();
        String baseUrl = "http://localhost:" + port;
        Path evidence = Path.of("target", "browser-m-evidence", "local-login-mode-first-setup");
        Files.createDirectories(evidence);
        Path profile = createTempDirectory("chrome-profile-local-mode-");
        try (CdpBrowser browser = CdpBrowser.launch(chrome, profile, 375, 812)) {
            browser.setDeviceMetrics(375, 812, true, 2);
            browser.navigate(baseUrl + "/login");
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && document.querySelector('#username') !== null",
                    Duration.ofSeconds(30)), "login の form");
            assertFalse(browser.evaluateStrict("document.querySelector('a[href^=\"/oauth2/authorization\"]') !== null").asBoolean(true),
                    "企業の SSO の入口は出さない");
            assertTrue(browser.evaluateStrict("document.getElementById('login-activation-link') !== null").asBoolean(false),
                    "「初めての方」の入口");
            Files.write(evidence.resolve("01-login.png"), browser.screenshot());

            browser.evaluateStrict("document.getElementById('login-activation-link').click(); true");
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && window.location.pathname === '/activate'"
                    + " && document.getElementById('activation-code') !== null", Duration.ofSeconds(30)), "設定の画面");
            browser.evaluateStrict("(function(){document.getElementById('activation-code').value='" + code + "';"
                    + "document.getElementById('activation-code-submit').click();return true;})()");
            assertTrue(browser.waitForStrict("!document.getElementById('activation-form').classList.contains('d-none')"
                    + " && document.querySelector('#activation-qr svg') !== null", Duration.ofSeconds(30)), "設定の form と QR");
            assertFalse(browser.evaluateStrict("document.documentElement.scrollWidth > window.innerWidth").asBoolean(true),
                    "375px 幅で横にはみ出さない");
            String secret = browser.evaluateStrict("document.getElementById('activation-secret').textContent").asText("").replace(" ", "");
            browser.evaluateStrict("(function(){"
                    + "document.getElementById('activation-new-password').value='" + PASSWORD + "';"
                    + "document.getElementById('activation-new-password2').value='" + PASSWORD + "';"
                    + "document.getElementById('activation-confirmation-code').value='" + code(secret) + "';"
                    + "document.getElementById('activation-submit').click();return true;})()");
            assertTrue(browser.waitForStrict("document.querySelectorAll('#recovery-codes-list li').length === 10",
                    Duration.ofSeconds(30)), "回復コードが10個出る");
            browser.evaluateStrict("(function(){var saved=document.getElementById('recovery-codes-saved');saved.checked=true;"
                    + "saved.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "document.getElementById('recovery-codes-done').click();return true;})()");
            assertTrue(browser.waitForStrict("!document.getElementById('activation-done').classList.contains('d-none')",
                    Duration.ofSeconds(10)), "完了の表示");
            Files.write(evidence.resolve("02-done.png"), browser.screenshot());

            browser.navigate(baseUrl + "/login");
            assertTrue(browser.waitFor("document.querySelector('#username') !== null", Duration.ofSeconds(30)), "login form");
            browser.evaluateStrict("(function(){document.querySelector('#username').value='" + USERNAME + "';"
                    + "document.querySelector('#password').value='" + PASSWORD + "';document.querySelector('form').submit();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname === '/mfa/challenge' && document.readyState === 'complete'",
                    Duration.ofSeconds(30)), "第二要素の画面");
            // #1527: 「この端末では省略する」は初めは印が無く、375px 幅で収まる。印を付けて入る
            assertFalse(browser.evaluateStrict("document.getElementById('mfa-remember-device').checked").asBoolean(true), "既定は印なし");
            assertFalse(browser.evaluateStrict("document.documentElement.scrollWidth > window.innerWidth").asBoolean(true),
                    "375px 幅で横にはみ出さない");
            Files.write(evidence.resolve("02b-challenge.png"), browser.screenshot());
            browser.evaluateStrict("document.querySelector('label[for=\"mfa-remember-device\"]').click(); true");
            assertTrue(browser.evaluateStrict("document.getElementById('mfa-remember-device').checked").asBoolean(false),
                    "文言を押しても印が付く");
            CLOCK.advance(Duration.ofSeconds(30));
            browser.evaluateStrict("(function(){document.getElementById('mfa-verify-code').value='" + code(secret) + "';"
                    + "document.getElementById('mfa-verify-button').click();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname !== '/mfa/challenge' && window.location.pathname !== '/login'",
                    Duration.ofSeconds(30)), "業務の画面へ進む");
            if (!ACTIVATION) Files.write(evidence.resolve("03-signed-in.png"), browser.screenshot());

            if (ACTIVATION) {
                jdbc.update("UPDATE t_user_session SET revoked_at = CURRENT_TIMESTAMP, revoke_reason = 'TEST' WHERE user_id = ?", userId);
                String second = activationService.issue(userId, "admin", userId, UserActivationPurpose.PASSWORD_RESET, false).code();
                browser.navigate(baseUrl + "/activate#" + second);
                assertTrue(browser.waitForStrict("document.readyState === 'complete' && window.location.pathname === '/activate'"
                        + " && !document.getElementById('activation-form').classList.contains('d-none')", Duration.ofSeconds(30)),
                        "失効した session の browser でも設定の form が出る");
                return;
            }
            // #1527: ログアウトしても端末は覚えたままで、次はパスワードだけで業務の画面へ進む（実 browser が cookie を保存して送る）
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && (document.getElementById('logoutButton') !== null"
                    + " || document.querySelector('form[action$=\"/logout\"]') !== null)", Duration.ofSeconds(30)), "ログアウトの操作");
            browser.evaluateStrict("(function(){var form=document.querySelector('form[action$=\"/logout\"]');"
                    + "if(form){form.submit();}else{document.getElementById('logoutButton').click();}return true;})()");
            assertTrue(browser.waitFor("window.location.pathname === '/login' && document.readyState === 'complete'"
                    + " && document.querySelector('#username') !== null", Duration.ofSeconds(30)), "ログアウトの後の login の form");
            browser.evaluateStrict("(function(){document.querySelector('#username').value='" + USERNAME + "';"
                    + "document.querySelector('#password').value='" + PASSWORD + "';document.querySelector('form').submit();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname !== '/login' && document.readyState === 'complete'",
                    Duration.ofSeconds(30)), "パスワードだけで login が終わる");
            assertFalse(browser.evaluateStrict("window.location.pathname.indexOf('/mfa/') === 0").asBoolean(true),
                    "確認コードの画面を出さない");
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE username = ? "
                    + "AND application_code = 'LOGIN_SUCCESS_REMEMBERED_DEVICE'", Integer.class, USERNAME), "省略した login の監査");
            Files.write(evidence.resolve("04-remembered-sign-in.png"), browser.screenshot());

            // #1527: スマートフォンを無くした時は、重要な変更の前の確認の画面から省略を終えて、回復コードの入口へ戻れる
            assertTrue(browser.waitForStrict("window.SesSecurity !== undefined && document.getElementById('step-up-dialog') !== null",
                    Duration.ofSeconds(30)), "確認の画面の部品");
            browser.evaluateStrict("(function(){window.confirm=function(){return true;};window.SesSecurity.stepUp();return true;})()");
            assertTrue(browser.waitForStrict("document.getElementById('step-up-sign-out-all').getClientRects().length > 0",
                    Duration.ofSeconds(30)), "覚えた端末では出口が見える");
            Files.write(evidence.resolve("05-step-up-way-out.png"), browser.screenshot());
            System.err.println("[PROBE2] before " + browser.evaluateStrict("(function(){window.__log=[];"
                    + "window.addEventListener('unhandledrejection',function(e){window.__log.push('rejection '+(e.reason&&e.reason.stack||e.reason));});"
                    + "window.addEventListener('error',function(e){window.__log.push('error '+e.message);});"
                    + "window.__confirm=String(window.confirm);"
                    + "var f=window.fetch;window.fetch=function(u,o){window.__log.push('fetch '+u+' '+JSON.stringify(o||{}));"
                    + "return f.apply(this,arguments).then(function(r){window.__log.push('response '+r.status+' '+r.url);return r;},function(e){window.__log.push('fail '+e);throw e;});};"
                    + "var b=document.getElementById('step-up-sign-out-all');"
                    + "return JSON.stringify({confirm:window.__confirm,disabled:b.disabled,open:document.getElementById('step-up-dialog').open,"
                    + "cookie:document.cookie,controller:!!navigator.serviceWorker.controller,dialogs:document.querySelectorAll('#step-up-sign-out-all').length});})()").asText());
            browser.evaluateStrict("document.getElementById('step-up-sign-out-all').click(); true");
            Thread.sleep(3000);
            System.err.println("[PROBE2] after " + browser.evaluate("JSON.stringify({log:window.__log,path:location.pathname,cookie:document.cookie,"
                    + "message:(document.getElementById('step-up-message')||{}).textContent,disabled:(document.getElementById('step-up-sign-out-all')||{}).disabled,"
                    + "open:(document.getElementById('step-up-dialog')||{}).open})").asText());
            assertTrue(browser.waitFor("window.location.pathname === '/login' && document.readyState === 'complete'"
                    + " && document.querySelector('#username') !== null", Duration.ofSeconds(30)), "全ての端末からログアウトして login の画面へ戻る");
            browser.evaluateStrict("(function(){document.querySelector('#username').value='" + USERNAME + "';"
                    + "document.querySelector('#password').value='" + PASSWORD + "';document.querySelector('form').submit();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname === '/mfa/challenge' && document.readyState === 'complete'"
                    + " && document.getElementById('mfa-use-recovery') !== null", Duration.ofSeconds(30)), "次の login は回復コードの入口がある画面を通る");

            assertTrue(browser.networkRequests().stream().noneMatch(event -> event.path("params").path("request").path("url")
                    .asText("").contains(code)), "コードはどの要求の URL にも出ない");
            List<JsonNode> errors = browser.consoleEvents().stream()
                    .filter(event -> "error".equals(event.path("params").path("type").asText(""))
                            && event.toString().contains("activat")).toList();
            assertEquals(List.of(), errors, "設定の画面の console error");
        } finally {
            deleteRecursively(profile);
        }
    }

    private static String code(String secret) {
        return TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    private static Path createTempDirectory(String prefix) {
        try {
            return Files.createTempDirectory(prefix);
        } catch (IOException e) {
            throw new IllegalStateException("一時 directory を作成できません", e);
        }
    }

    private static void deleteRecursively(Path directory) {
        ChromeProfiles.deleteQuietly(directory);
    }
}
