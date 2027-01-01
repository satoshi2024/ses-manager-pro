package com.ses.config;

import com.ses.common.util.SecurityInfrastructureUtils;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CSRF token の cookie を、どの応答で発行するか。
 *
 * <p>ログアウトの直後は cookie が無い。Service Worker の install などが並行して取るファイルの応答が別の token を発行すると、先に開いた
 * ログイン画面の hidden 項目（_csrf）と食い違い、正しいパスワードでも 403 になる（ログインの browser test が時々 30 秒待って失敗した原因）。</p>
 */
class CsrfCookieIssuanceTest {

    @Test
    void 画面とAPIの応答では発行する() throws Exception {
        for (String path : List.of("/login", "/", "/activate", "/api/notifications")) {
            assertNotNull(issue(path).getCookie("XSRF-TOKEN"), path);
        }
    }

    @Test
    void 並行して取るファイルの応答では発行しない() throws Exception {
        for (String path : List.of("/css/common.css", "/js/i18n.js", "/lib/jquery/jquery.min.js", "/service-worker.js")) {
            assertNull(issue(path).getCookie("XSRF-TOKEN"), path);
        }
    }

    /** Service Worker が install で取るファイルを増やした時も、上の扱いから漏れないようにする。 */
    @Test
    void ServiceWorkerが取るファイルはすべて対象にする() throws Exception {
        String script = new ClassPathResource("static/service-worker.js").getContentAsString(StandardCharsets.UTF_8);
        int start = script.indexOf("SHELL_ASSETS = [");
        Matcher matcher = Pattern.compile("'(/[^']+)'").matcher(script.substring(start, script.indexOf("];", start)));
        int count = 0;
        while (matcher.find()) {
            count++;
            assertTrue(SecurityInfrastructureUtils.isBackgroundAsset(new MockHttpServletRequest("GET", matcher.group(1))),
                    matcher.group(1));
        }
        assertTrue(count > 10);
    }

    private static MockHttpServletResponse issue(String path) throws Exception {
        CsrfFilter csrf = new CsrfFilter(CookieCsrfTokenRepository.withHttpOnlyFalse());
        csrf.setRequestHandler(new CsrfTokenRequestAttributeHandler());
        MockHttpServletResponse response = new MockHttpServletResponse();
        csrf.doFilter(new MockHttpServletRequest("GET", path), response, (request, result) ->
                new SecurityConfig.CsrfCookieFilter().doFilter(request, result, (ignored, other) -> { }));
        return response;
    }
}
