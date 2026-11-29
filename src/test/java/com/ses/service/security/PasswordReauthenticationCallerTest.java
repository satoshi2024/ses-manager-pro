package com.ses.service.security;

import com.ses.testsupport.JavaSourceText;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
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
 * ENT-AUTH-A2（review P2-1）・A3（micro review P3-4）: 再認証の照合（{@link PasswordReauthenticationService}）を transaction の中から
 * 呼ばない。呼ぶと、拒否の rollback で失敗の回数が消えるか、別の transaction で数えれば1要求が接続を2本持って pool を詰まらせる。
 * 呼出元を増やした時は、この表に足して確かめる。
 *
 * <p>呼出元は、注釈を除いた source に型の名前が出てくる file の全て（import・同じ package・wildcard・完全修飾名のどれでも名前は出る）。
 * 照合の呼出しは表の method の中だけにあり、その method・class・interface のどれにも {@code @Transactional} が無く、method の中で
 * 照合より前に transaction を始めないこと。service の呼出元（{@code ReportDeliveryService#reauthenticate}）は、その外側の呼出元も同じに
 * 見る。変数を経由した間接の呼出し（method 参照・reflection）と、さらに外側の呼出元は静的な走査の外（残る盲点）。
 */
class PasswordReauthenticationCallerTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Pattern TYPE_NAME = Pattern.compile("\\bPasswordReauthenticationService\\b");
    private static final Pattern COMPARE = Pattern.compile("\\bpasswordReauthenticationService\\s*\\.\\s*(?:verify|matches)\\s*\\(");
    private static final Pattern METHOD_REFERENCE = Pattern.compile("\\bpasswordReauthenticationService\\s*::");
    private static final Pattern TRANSACTION_START = Pattern.compile("\\bTransactionTemplate\\b|\\bgetTransaction\\s*\\(");
    private static final String REPORT_SERVICE = "com/ses/service/report/impl/ReportDeliveryServiceImpl.java";

    /** 呼出元の source と、照合を行う method。 */
    private static final Map<String, String> CALLERS = Map.of(
            "com/ses/controller/api/MyPayrollApiController.java", "reauthenticate",
            "com/ses/controller/api/ProfileApiController.java", "changePassword",
            REPORT_SERVICE, "reauthenticate");

    /** {@code ReportDeliveryService#reauthenticate} の外側の呼出元。 */
    private static final Map<String, String> REPORT_CALLERS = Map.of(
            "com/ses/controller/api/ManagementReportDeliveryApiController.java", "reauthenticate");

    @Test
    void 再認証の呼出元は一覧と一致し照合は表のmethodの中でtransactionの外で行う() throws Exception {
        Map<String, String> sources = sources();
        Set<String> callers = new TreeSet<>();
        sources.forEach((path, source) -> {
            if (!path.endsWith("/service/security/PasswordReauthenticationService.java") && TYPE_NAME.matcher(source).find()) {
                callers.add(path);
            }
        });
        assertThat(callers).isEqualTo(new TreeSet<>(CALLERS.keySet()));

        for (Map.Entry<String, String> caller : CALLERS.entrySet()) {
            String source = sources.get(caller.getKey());
            String body = methodBody(source, caller.getValue());
            assertThat(count(COMPARE, body)).as("%s.%s が照合する", caller.getKey(), caller.getValue()).isPositive();
            assertThat(count(COMPARE, source)).as("%s は表の method の外で照合しない", caller.getKey())
                    .isEqualTo(count(COMPARE, body));
            assertThat(METHOD_REFERENCE.matcher(source).find()).as("%s は照合を method 参照で渡さない", caller.getKey()).isFalse();
            String beforeLastCompare = body.substring(0, lastIndex(COMPARE, body));
            assertThat(TRANSACTION_START.matcher(beforeLastCompare).find())
                    .as("%s は照合より前に transaction を始めない", caller.getKey()).isFalse();
            assertNotTransactional(caller.getKey(), caller.getValue());
        }
    }

    @Test
    void レポートの再認証の外側の呼出元もtransactionを持たない() throws Exception {
        Set<String> outer = new TreeSet<>();
        sources().forEach((path, source) -> {
            if (!path.equals(REPORT_SERVICE) && Pattern.compile("\\bReportDeliveryService\\b").matcher(source).find()
                    && Pattern.compile("\\.\\s*reauthenticate\\s*\\(").matcher(source).find()) {
                outer.add(path);
            }
        });
        assertThat(outer).isEqualTo(new TreeSet<>(REPORT_CALLERS.keySet()));
        for (Map.Entry<String, String> caller : REPORT_CALLERS.entrySet()) {
            assertNotTransactional(caller.getKey(), caller.getValue());
        }
    }

    @Test
    void 再認証の部品自身もtransactionを持たない() throws Exception {
        for (String method : Set.of("verify", "matches")) {
            assertNotTransactional("com/ses/service/security/PasswordReauthenticationService.java", method);
        }
    }

    /** class（基底 class・interface を含む）と method（interface の宣言を含む）のどちらにも @Transactional が無い。 */
    private static void assertNotTransactional(String path, String methodName) throws ClassNotFoundException {
        Class<?> type = Class.forName(path.replace(".java", "").replace('/', '.'));
        assertThat(AnnotatedElementUtils.hasAnnotation(type, Transactional.class)).as(type.getName()).isFalse();
        int found = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(methodName) && !method.isSynthetic()) {
                found++;
                assertThat(AnnotatedElementUtils.hasAnnotation(method, Transactional.class)).as(method.toString()).isFalse();
            }
        }
        assertThat(found).as("%s.%s が見つからない", type.getName(), methodName).isPositive();
    }

    /** 宣言 {@code name(...) {...}} の本体（同名の overload は無い前提。2つ以上あれば失敗させる）。 */
    private static String methodBody(String source, String name) {
        Matcher declaration = Pattern.compile("\\b(?:public|protected|private)\\b[^;{}=]*\\b" + name + "\\s*\\([^{};]*\\{")
                .matcher(source);
        assertThat(declaration.find()).as("%s の宣言が見つからない", name).isTrue();
        int depth = 1;
        int i = declaration.end();
        while (i < source.length() && depth > 0) {
            char c = source.charAt(i);
            if (c == '"') {
                i++;
                while (i < source.length() && source.charAt(i) != '"') {
                    i += source.charAt(i) == '\\' ? 2 : 1;
                }
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
            i++;
        }
        String body = source.substring(declaration.end(), i);
        assertThat(declaration.find()).as("%s の overload がある", name).isFalse();
        return body;
    }

    private static int count(Pattern pattern, String text) {
        return (int) pattern.matcher(text).results().count();
    }

    private static int lastIndex(Pattern pattern, String text) {
        return pattern.matcher(text).results().mapToInt(result -> result.start()).max().orElse(0);
    }

    private static Map<String, String> sources() throws IOException {
        Map<String, String> result = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(MAIN)) {
            for (Path path : paths.filter(candidate -> candidate.toString().endsWith(".java")).toList()) {
                result.put(MAIN.relativize(path).toString().replace('\\', '/'),
                        JavaSourceText.stripComments(Files.readString(path, StandardCharsets.UTF_8)));
            }
        }
        assertThat(result).as("走査の空振り").hasSizeGreaterThan(500);
        return result;
    }
}
