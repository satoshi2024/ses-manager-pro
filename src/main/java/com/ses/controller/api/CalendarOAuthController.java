package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.service.AuditLogService;
import com.ses.service.interview.CalendarConnectionService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.view.RedirectView;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;

/**
 * Google/Microsoft OAuth（#1256）。freeeと同じ守り方:
 * stateは乱数・session・10分・1回だけ、PKCE、no-store、監査（token/codeは記録しない）。
 * ログインのOIDC許可は使い回さない。
 */
@Controller
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@RequestMapping("/integrations/calendar")
public class CalendarOAuthController {

    public static final String SESSION_STATE = "calendar_oauth_state";
    public static final String SESSION_ISSUED = "calendar_oauth_issued";
    public static final String SESSION_PROVIDER = "calendar_oauth_provider";
    public static final String SESSION_VERIFIER = "calendar_oauth_verifier";
    static final long STATE_TTL_SECONDS = 10 * 60L;
    private static final String PAGE = "/profile/calendar";

    private final CalendarConnectionService calendarService;
    private final AuditLogService auditLogService;

    @GetMapping("/{provider}/authorize")
    public RedirectView authorize(@PathVariable String provider, HttpSession session,
                                  HttpServletResponse response) {
        noStore(response);
        String normalized = provider.toUpperCase(java.util.Locale.ROOT);
        String state = randomToken(32);
        String verifier = randomToken(32);
        session.setAttribute(SESSION_STATE, state);
        session.setAttribute(SESSION_ISSUED, Instant.now().getEpochSecond());
        session.setAttribute(SESSION_PROVIDER, normalized);
        session.setAttribute(SESSION_VERIFIER, verifier);
        try {
            return new RedirectView(calendarService.authorizationUrl(normalized, state,
                    codeChallenge(verifier)));
        } catch (BusinessException e) {
            return new RedirectView(PAGE + "?error=config");
        }
    }

    @GetMapping("/{provider}/callback")
    public RedirectView callback(@PathVariable String provider,
                                 @RequestParam(required = false) String code,
                                 @RequestParam(required = false) String state,
                                 @RequestParam(required = false) String error,
                                 HttpSession session, HttpServletResponse response) {
        noStore(response);
        String normalized = provider.toUpperCase(java.util.Locale.ROOT);
        Object expected = session.getAttribute(SESSION_STATE);
        Object issued = session.getAttribute(SESSION_ISSUED);
        Object sessionProvider = session.getAttribute(SESSION_PROVIDER);
        Object verifier = session.getAttribute(SESSION_VERIFIER);
        session.removeAttribute(SESSION_STATE);
        session.removeAttribute(SESSION_ISSUED);
        session.removeAttribute(SESSION_PROVIDER);
        session.removeAttribute(SESSION_VERIFIER);
        // 失敗の理由を画面で出し分けられるよう種類を分ける（#1408）。
        // 許可を断った／確認が合わない・期限切れ／外部の失敗、を同じ文にしない。
        if (error != null) {
            // 「許可しなかった」はaccess_deniedの時だけ。server_error等は外部の失敗として出す（#1408）。
            return new RedirectView(PAGE + ("access_denied".equals(error)
                    ? "?error=denied" : "?error=provider"));
        }
        if (expected == null || !constantTimeEquals(expected.toString(), state)
                || !normalized.equals(sessionProvider) || issued == null
                || Instant.now().getEpochSecond() - ((Number) issued).longValue() > STATE_TTL_SECONDS
                || code == null || code.isBlank() || verifier == null) {
            return new RedirectView(PAGE + "?error=oauth");
        }
        try {
            calendarService.completeAuthorization(normalized, code, verifier.toString());
            auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), "GET",
                    "/integrations/calendar", 200, "CALENDAR_CONNECT", true);
            return new RedirectView(PAGE + "?connected=" + normalized);
        } catch (RuntimeException e) {
            auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), "GET",
                    "/integrations/calendar", 400, "CALENDAR_CONNECT", false);
            return new RedirectView(PAGE + "?error=provider");
        }
    }

    private void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", CacheControl.noStore().getHeaderValue());
    }

    private String randomToken(int bytes) {
        byte[] raw = new byte[bytes];
        new SecureRandom().nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    static String codeChallenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean constantTimeEquals(String expected, String actual) {
        if (actual == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
