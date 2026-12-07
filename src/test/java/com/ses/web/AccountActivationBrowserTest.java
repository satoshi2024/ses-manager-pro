package com.ses.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.MfaRequirementPolicy;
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
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ENT-AUTH-E A3: 設定コードの画面（{@code /activate}）を、実 Chrome（CDP）の 375px 幅で一通り操作する。管理者が発行した URL → パスワード →
 * 認証アプリ → 回復コードの保管 → ログイン → 確認コード → 業務の画面。コードは URL の fragment から消え、どの要求の URL にも出ない。
 * 失効した session の残る browser でも開ける（ENT-AUTH-E2 P2-8）。利用者の modal の上の理由の入力も同じ context で確かめる（同 P2-1）。
 */
@Tag("browser")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AccountActivationBrowserTest {

    private static final String USERNAME = "activation_browser_user";
    private static final String ADMIN = "activation_browser_admin";
    private static final String CREATED = "activation_browser_new";
    private static final String PASSWORD = "Correct-Horse-2026";
    private static final String DB_NAME = "activation_browser_" + UUID.randomUUID().toString().replace("-", "");
    private static final AdvancingClock CLOCK = new AdvancingClock();
    private static final Path UPLOAD_DIR = createTempDirectory("activation-browser-uploads-");

    @TestConfiguration
    static class LocalUserConfiguration {

        /** 一般の local の利用者（次の batch で判定の部品が返す値）。 */
        @Bean
        @Primary
        MfaRequirementPolicy activationBrowserPolicy() {
            // 作成する利用者も一般の local の利用者（password は設定コードで本人が決める。管理者は入力しない）
            return authentication -> java.util.Set.of(USERNAME, ADMIN, CREATED, "new-user").contains(authentication.getName())
                    ? MfaRequirementPolicy.Requirement.LOCAL_USER : MfaRequirementPolicy.Requirement.NONE;
        }

        @Bean
        @Primary
        Clock activationBrowserClock() {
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
    @DisplayName("ENT-AUTH-E: 設定コードの URL からパスワード・認証アプリ・回復コードを設定してログインする（375px・console error 0）")
    void activatesAndSignsIn() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'not-known-to-anyone', '設定の本人', '営業', 1, 0, 0, 0)",
                USERNAME);
        Long userId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, USERNAME);
        String code = activationService.issue(userId, "admin", userId, UserActivationPurpose.INITIAL, false).code();
        String baseUrl = "http://localhost:" + port;
        Path evidence = Path.of("target", "browser-m-evidence", "account-activation");
        Files.createDirectories(evidence);
        Path profile = createTempDirectory("chrome-profile-activation-");
        try (CdpBrowser browser = CdpBrowser.launch(chrome, profile, 375, 812)) {
            browser.setDeviceMetrics(375, 812, true, 2);
            browser.navigate(baseUrl + "/activate#" + code);
            assertTrue(browser.waitForStrict("document.readyState === 'complete'"
                    + " && !document.getElementById('activation-form').classList.contains('d-none')"
                    + " && document.querySelector('#activation-qr svg') !== null", Duration.ofSeconds(30)), "設定の form と QR が出る");
            assertEquals("", browser.evaluateStrict("location.hash").asText("x"), "fragment は読んだらすぐに消す");
            assertFalse(browser.evaluateStrict("document.documentElement.outerHTML.indexOf('" + code + "') !== -1").asBoolean(true),
                    "画面にコードを出さない");
            assertNoHorizontalOverflow(browser);
            Files.write(evidence.resolve("01-form.png"), browser.screenshot());

            String secret = browser.evaluateStrict("document.getElementById('activation-secret').textContent").asText("").replace(" ", "");
            browser.evaluateStrict("(function(){"
                    + "document.getElementById('activation-new-password').value='" + PASSWORD + "';"
                    + "document.getElementById('activation-new-password2').value='" + PASSWORD + "';"
                    + "document.getElementById('activation-confirmation-code').value='" + code(secret) + "';"
                    + "document.getElementById('activation-submit').click();return true;})()");
            assertTrue(browser.waitForStrict("document.querySelectorAll('#recovery-codes-list li').length === 10",
                    Duration.ofSeconds(30)), "回復コードが10個出る");
            assertTrue(browser.evaluateStrict("document.getElementById('recovery-codes-done').disabled").asBoolean(false),
                    "保管の確認が付くまで完了できない");
            assertNoHorizontalOverflow(browser);
            browser.evaluateStrict("(function(){var saved=document.getElementById('recovery-codes-saved');saved.checked=true;"
                    + "saved.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "document.getElementById('recovery-codes-done').click();return true;})()");
            assertTrue(browser.waitForStrict("!document.getElementById('activation-done').classList.contains('d-none')"
                    + " && document.querySelectorAll('#recovery-codes-list li').length === 0", Duration.ofSeconds(10)), "完了の表示");
            Files.write(evidence.resolve("02-done.png"), browser.screenshot());

            browser.navigate(baseUrl + "/login");
            assertTrue(browser.waitFor("document.querySelector('#username') !== null", Duration.ofSeconds(30)), "login form");
            browser.evaluateStrict("(function(){document.querySelector('#username').value='" + USERNAME + "';"
                    + "document.querySelector('#password').value='" + PASSWORD + "';document.querySelector('form').submit();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname === '/mfa/challenge' && document.readyState === 'complete'",
                    Duration.ofSeconds(30)), "第二要素の画面");
            CLOCK.advance(Duration.ofSeconds(30));
            browser.evaluateStrict("(function(){document.getElementById('mfa-verify-code').value='" + code(secret) + "';"
                    + "document.getElementById('mfa-verify-button').click();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname !== '/mfa/challenge' && window.location.pathname !== '/login'",
                    Duration.ofSeconds(30)), "業務の画面へ進む");

            // ENT-AUTH-E2 P2-8: 失効した session の残る browser でも、設定の URL がそのまま使える（login の画面へ戻されない）
            jdbc.update("UPDATE t_user_session SET revoked_at = CURRENT_TIMESTAMP, revoke_reason = 'TEST' WHERE user_id = ?", userId);
            String second = activationService.issue(userId, "admin", userId, UserActivationPurpose.PASSWORD_RESET, false).code();
            browser.navigate(baseUrl + "/activate#" + second);
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && window.location.pathname === '/activate'"
                    + " && !document.getElementById('activation-form').classList.contains('d-none')", Duration.ofSeconds(30)),
                    "失効した session の browser でも設定の form が出る");
            assertEquals(USERNAME, browser.evaluateStrict("document.getElementById('activation-account').textContent").asText(""));
            assertEquals("", browser.evaluateStrict("location.hash").asText("x"));
            browser.navigate(baseUrl + "/login#" + second);
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && window.location.hash === ''", Duration.ofSeconds(30)),
                    "login の画面は fragment を消す");

            assertTrue(browser.networkRequests().stream().noneMatch(event -> event.path("params").path("request").path("url")
                    .asText("").replaceFirst("#.*$", "").contains(code)), "コードはどの要求の URL にも出ない");
            List<JsonNode> errors = browser.consoleEvents().stream().filter(AccountActivationBrowserTest::isActivationError).toList();
            assertTrue(errors.isEmpty(), "設定の画面の console error: " + errors);
        } finally {
            deleteRecursively(profile);
        }
    }

    /** ENT-AUTH-E2 P2-1: 利用者の modal が開いている時に、理由を実際の keyboard の入力で書けて、管理者を作れる。 */
    @Test
    @DisplayName("ENT-AUTH-E2: 利用者の modal の上の理由の入力欄に focus が留まり、入力して管理者を作成できる")
    void reasonCanBeTypedOverTheUserModal() throws Exception {
        Path chrome = CdpBrowser.chromeExecutable();
        assertNotNull(chrome, "Chrome実行ファイルが見つかりません");
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'not-known-to-anyone', '管理者', '管理者', 1, 0, 0, 0)", ADMIN);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM m_permission_group WHERE group_key = 'role-admin'", Integer.class) == 0) {
            jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                    + "VALUES ('default', 'role-admin', 'ENT-AUTH-E2', 1, 0)");
        }
        Long adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, ADMIN);
        String code = activationService.issue(adminId, "admin", adminId, UserActivationPurpose.INITIAL, false).code();
        String secret = activationService.prepareAuthenticator(code).secret();
        activationService.complete(code, null, PASSWORD, code(secret), new org.springframework.mock.web.MockHttpServletRequest());
        CLOCK.advance(Duration.ofSeconds(30));
        String baseUrl = "http://localhost:" + port;
        Path profile = createTempDirectory("chrome-profile-reason-");
        try (CdpBrowser browser = CdpBrowser.launch(chrome, profile, 1280, 900)) {
            browser.navigate(baseUrl + "/login");
            assertTrue(browser.waitFor("document.querySelector('#username') !== null", Duration.ofSeconds(30)), "login form");
            browser.evaluateStrict("(function(){document.querySelector('#username').value='" + ADMIN + "';"
                    + "document.querySelector('#password').value='" + PASSWORD + "';document.querySelector('form').submit();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname === '/mfa/challenge' && document.readyState === 'complete'",
                    Duration.ofSeconds(30)), "第二要素の画面");
            browser.evaluateStrict("(function(){document.getElementById('mfa-verify-code').value='" + code(secret) + "';"
                    + "document.getElementById('mfa-verify-button').click();return true;})()");
            assertTrue(browser.waitFor("window.location.pathname !== '/mfa/challenge'", Duration.ofSeconds(30)), "login");
            browser.navigate(baseUrl + "/user/list");
            assertTrue(browser.waitForStrict("document.readyState === 'complete' && typeof window.adminOperation === 'function'",
                    Duration.ofSeconds(30)), "利用者管理");
            browser.evaluateStrict("document.querySelector('[data-bs-target=\"#userModal\"]').click(); true");
            assertTrue(browser.waitForStrict("(function(){var m=document.getElementById('userModal');"
                    + "var inst=window.bootstrap&&bootstrap.Modal.getInstance(m);"
                    + "return m.classList.contains('show') && !!inst && !inst._isTransitioning;})()", Duration.ofSeconds(15)), "modal が開く");
            assertEquals("true,true", browser.evaluateStrict("(document.getElementById('user-password-required') === null) + ',' "
                    + "+ (document.getElementById('user-password-create-hint').offsetParent !== null)").asText(""),
                    "password の必須の印が無く、空欄で作る案内が見える");
            browser.evaluateStrict("(function(){document.getElementById('user-username').value='activation_browser_new';"
                    + "document.getElementById('user-realName').value='新しい管理者';document.getElementById('user-role').value='管理者';"
                    + "saveUser();return true;})()");
            assertTrue(browser.waitForStrict("(function(){var t=document.querySelector('.swal2-textarea');"
                    + "return t!==null && getComputedStyle(t).display!=='none' && document.activeElement===t;})()",
                    Duration.ofSeconds(15)), "理由の入力欄に focus がある");
            // focus を奪い返す処理が動く時間を置いてから、focus のある要素へ keyboard で入力する
            Thread.sleep(500);
            browser.send("Input.insertText", java.util.Map.of("text", "後任の管理者の登録"));
            assertEquals("後任の管理者の登録", browser.evaluateStrict("document.querySelector('.swal2-textarea').value").asText(""),
                    "入力が理由の欄に入る（modal の button へ focus を奪われない）");
            browser.evaluateStrict("document.querySelector('.swal2-confirm').click(); true");
            assertTrue(browser.waitForStrict("!document.getElementById('userModal').classList.contains('show')", Duration.ofSeconds(30)),
                    "作成が終わり modal が閉じる");
            assertEquals("後任の管理者の登録", jdbc.queryForObject("SELECT e.reason FROM t_account_security_event e JOIN sys_user u "
                    + "ON u.id = e.user_id WHERE u.username = 'activation_browser_new'", String.class));
        } finally {
            deleteRecursively(profile);
        }
    }

    private static String code(String secret) {
        return TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    private static void assertNoHorizontalOverflow(CdpBrowser browser) throws Exception {
        assertFalse(browser.evaluateStrict("document.documentElement.scrollWidth > window.innerWidth").asBoolean(true),
                "375px 幅で横にはみ出さない");
    }

    /** 設定・ログインの画面の console error（業務の画面の部品の応答は、この試験の対象ではない）。 */
    private static boolean isActivationError(JsonNode event) {
        JsonNode params = event.path("params");
        boolean error = "error".equals(params.path("type").asText("")) || "error".equals(params.path("entry").path("level").asText(""));
        return error && event.toString().contains("activat");
    }

    private static Path createTempDirectory(String prefix) {
        try {
            return Files.createTempDirectory(prefix);
        } catch (IOException e) {
            throw new IllegalStateException("一時 directory を作成できません", e);
        }
    }

    private static void deleteRecursively(Path directory) {
        // Chrome の終了の直後は、子の process が profile の中の file を消している最中のことがある。Files.walk の走査中に
        // file が消えると UncheckedIOException（NoSuchFileException）になるので、少し待ってやり直す。片付けは best effort で、
        // 試験の成否を決めない（Windows での終了直後の lock も同じ）。
        for (int attempt = 0; attempt < 5 && Files.exists(directory); attempt++) {
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
                return;
            } catch (IOException | UncheckedIOException retry) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
