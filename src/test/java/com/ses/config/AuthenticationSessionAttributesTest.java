package com.ses.config;

import com.ses.controller.api.FreeeOAuthController;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.SecondFactorPending;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-D A5: 認証の主体に属する session の属性は1つの一覧にあり、login のたびに消える。main で新しい属性を session に置いたら、
 * どちらかの一覧に足すまで失敗する。互換の印（{@code SES_MFA_VERIFIED}）は判定に使わない。
 */
class AuthenticationSessionAttributesTest {

    private static final Path MAIN = Path.of("src/main/java");
    /** HTTP session へ置く書き方（{@code session.setAttribute(}・{@code request.getSession(true).setAttribute(} 等）。 */
    private static final Pattern SESSION_WRITE = Pattern.compile(
            "(?:[sS]ession|getSession\\((?:true|false)?\\))\\s*\\.setAttribute\\(\\s*([A-Za-z_][\\w.]*)\\s*,");

    /** source の定数名 → 一覧の値（一覧に無ければ null）。 */
    private static final Map<String, String> KNOWN = Map.ofEntries(
            Map.entry("MfaSessionEvidence.SESSION_ATTRIBUTE", MfaSessionEvidence.SESSION_ATTRIBUTE),
            Map.entry("SecondFactorPending.SESSION_ATTRIBUTE", SecondFactorPending.SESSION_ATTRIBUTE),
            Map.entry("MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE", MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE),
            Map.entry("MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE", MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE),
            Map.entry("MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE", MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE),
            Map.entry("ProductionBootstrapMode.SESSION_ATTRIBUTE", ProductionBootstrapMode.SESSION_ATTRIBUTE),
            Map.entry("ProductionBootstrapMode.SESSION_USER_ATTRIBUTE", ProductionBootstrapMode.SESSION_USER_ATTRIBUTE),
            Map.entry("PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE",
                    PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE),
            Map.entry("FreeeOAuthController:SESSION_STATE", FreeeOAuthController.SESSION_STATE),
            Map.entry("FreeeOAuthController:SESSION_STATE_ISSUED", FreeeOAuthController.SESSION_STATE_ISSUED),
            Map.entry("FreeeOAuthController:SESSION_TARGET", FreeeOAuthController.SESSION_TARGET),
            Map.entry("FreeeOAuthController:SESSION_CONNECTION_ID", FreeeOAuthController.SESSION_CONNECTION_ID),
            Map.entry("MyPayrollApiController:SESSION_REAUTH_AT",
                    com.ses.controller.api.MyPayrollApiController.SESSION_REAUTH_AT),
            Map.entry("PwaRestoreAuthorizationService:SESSION_STATE_ATTRIBUTE",
                    com.ses.service.pwa.PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE),
            Map.entry("ReportReauthenticationGrant:SESSION_ATTRIBUTE",
                    com.ses.service.report.ReportReauthenticationGrant.SESSION_ATTRIBUTE),
            Map.entry("BreakGlassServiceImpl:INCIDENT_ID_ATTRIBUTE", BreakGlassService.INCIDENT_ID_ATTRIBUTE),
            Map.entry("BreakGlassServiceImpl:EXPIRES_AT_ATTRIBUTE", BreakGlassService.EXPIRES_AT_ATTRIBUTE),
            Map.entry("PersistentSessionServiceImpl:SESSION_HASH_ATTRIBUTE",
                    com.ses.service.security.PersistentSessionService.SESSION_HASH_ATTRIBUTE),
            Map.entry("PersistentSessionServiceImpl:TRACKED_ATTRIBUTE",
                    com.ses.service.security.PersistentSessionService.TRACKED_ATTRIBUTE),
            Map.entry("PersistentSessionServiceImpl:QUIESCE_LAST_USE_ATTRIBUTE",
                    com.ses.service.security.PersistentSessionService.QUIESCE_LAST_USE_ATTRIBUTE));

    @Test
    void mainでsessionに置く属性は全てどちらかの一覧にある() throws IOException {
        Map<String, String> writes = sessionWrites();
        assertThat(writes).as("走査が空振りしていない").hasSizeGreaterThan(15);
        for (Map.Entry<String, String> write : writes.entrySet()) {
            String value = KNOWN.get(write.getKey());
            assertThat(value).as("%s の session の属性 %s を、AuthenticationSessionAttributes の一覧とこの試験に足すこと",
                    write.getValue(), write.getKey()).isNotNull();
            assertThat(AuthenticationSessionAttributes.CLEARED_AT_LOGIN.contains(value)
                    ^ AuthenticationSessionAttributes.KEPT_AT_LOGIN.containsKey(value))
                    .as("%s はどちらか一方の一覧にある", write.getKey()).isTrue();
        }
        assertThat(AuthenticationSessionAttributes.KEPT_AT_LOGIN.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    @Test
    void 一覧の全ての属性をloginで消し残す属性は残す() {
        MockHttpSession session = new MockHttpSession();
        AuthenticationSessionAttributes.CLEARED_AT_LOGIN.forEach(name -> session.setAttribute(name, "value"));
        AuthenticationSessionAttributes.KEPT_AT_LOGIN.keySet().forEach(name -> session.setAttribute(name, "value"));
        AuthenticationSessionAttributes.clear(session);
        AuthenticationSessionAttributes.CLEARED_AT_LOGIN.forEach(name -> assertThat(session.getAttribute(name)).as(name).isNull());
        AuthenticationSessionAttributes.KEPT_AT_LOGIN.keySet()
                .forEach(name -> assertThat(session.getAttribute(name)).as(name).isEqualTo("value"));
        AuthenticationSessionAttributes.clear(null);
        assertThat(AuthenticationSessionAttributes.CLEARED_AT_LOGIN)
                .contains(BreakGlassService.EXPIRES_AT_ATTRIBUTE, FreeeOAuthController.SESSION_STATE,
                        MfaSessionEvidence.SESSION_ATTRIBUTE, SecondFactorPending.SESSION_ATTRIBUTE)
                .startsWith(MfaSessionEvidence.SESSION_ATTRIBUTE);
        assertThat(LoginSuccessHandler.AUTHENTICATION_SCOPED_ATTRIBUTES)
                .isSameAs(AuthenticationSessionAttributes.CLEARED_AT_LOGIN);
    }

    /** 互換の印は、置く所（第二要素の完了）と消す所（一覧）と定義だけが参照する。判定に使うと、証拠の無い session を認めてしまう。 */
    @Test
    void 互換の検証済みの印を判定に使うmainのcodeは無い() throws IOException {
        Set<String> users = new TreeSet<>();
        for (Path file : sources()) {
            String text = Files.readString(file);
            if (text.contains("MFA_VERIFIED_ATTRIBUTE") || text.contains("MFA_VERIFIED_USER_ATTRIBUTE")
                    || text.contains("\"SES_MFA_VERIFIED")) {
                users.add(file.getFileName().toString());
            }
        }
        assertThat(users).containsExactlyInAnyOrder("AuthenticationSessionAttributes.java", "MfaEnforcementFilter.java",
                "SecondFactorLoginService.java");
        assertThat(Files.readString(MAIN.resolve("com/ses/config/MfaEnforcementFilter.java")))
                .doesNotContain("getAttribute(MFA_VERIFIED");
        assertThat(Files.readString(MAIN.resolve("com/ses/config/SecondFactorLoginService.java")))
                .doesNotContain("getAttribute(MfaEnforcementFilter.MFA_VERIFIED");
    }

    /** 証拠を置くのは第二要素の完了だけ（別の所が置くと、確認を飛ばした session を作れる）。 */
    @Test
    void 第二要素の証拠を置くmainのcodeは完了の処理だけである() throws IOException {
        Set<String> creators = new TreeSet<>();
        for (Path file : sources()) {
            if (Files.readString(file).contains("new MfaSessionEvidence(")) {
                creators.add(file.getFileName().toString());
            }
        }
        assertThat(creators).containsExactly("SecondFactorLoginService.java");
    }

    private static Map<String, String> sessionWrites() throws IOException {
        Map<String, String> writes = new TreeMap<>();
        for (Path file : sources()) {
            String className = file.getFileName().toString().replace(".java", "");
            Matcher matcher = SESSION_WRITE.matcher(Files.readString(file));
            while (matcher.find()) {
                String name = matcher.group(1);
                String[] parts = name.split("\\.");
                String key = parts.length == 1 ? className + ":" + name
                        : parts[parts.length - 2] + "." + parts[parts.length - 1];
                writes.put(key, className);
            }
        }
        return writes;
    }

    private static java.util.List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }
}
