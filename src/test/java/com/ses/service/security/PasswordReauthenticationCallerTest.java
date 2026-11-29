package com.ses.service.security;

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
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-A2（review P2-1）: 再認証の照合（{@link PasswordReauthenticationService}）を transaction の中から呼ばない。呼ぶと、拒否の
 * rollback で失敗の回数が消えるか、別の transaction で数えれば1要求が接続を2本持って pool を詰まらせる。呼出元を増やした時は、この表に
 * 足し、method と class のどちらにも {@code @Transactional} が無いことを確かめる。
 */
class PasswordReauthenticationCallerTest {

    private static final Path MAIN = Path.of("src/main/java");

    /** 呼出元の source と、照合を行う method。 */
    private static final Map<String, String> CALLERS = Map.of(
            "com/ses/controller/api/MyPayrollApiController.java", "reauthenticate",
            "com/ses/controller/api/ProfileApiController.java", "changePassword",
            "com/ses/service/report/impl/ReportDeliveryServiceImpl.java", "reauthenticate");

    @Test
    void 再認証の呼出元は一覧と一致しtransactionを持たない() throws Exception {
        assertThat(callers()).isEqualTo(new TreeSet<>(CALLERS.keySet()));

        for (Map.Entry<String, String> caller : CALLERS.entrySet()) {
            Class<?> type = Class.forName(caller.getKey().replace(".java", "").replace('/', '.'));
            assertThat(AnnotatedElementUtils.hasAnnotation(type, Transactional.class)).as(type.getName()).isFalse();
            int found = 0;
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(caller.getValue())) {
                    found++;
                    assertThat(AnnotatedElementUtils.hasAnnotation(method, Transactional.class)).as(method.toString())
                            .isFalse();
                }
            }
            assertThat(found).as("%s.%s が見つからない", type.getName(), caller.getValue()).isPositive();
        }
    }

    @Test
    void 再認証の部品自身もtransactionを持たない() {
        assertThat(AnnotatedElementUtils.hasAnnotation(PasswordReauthenticationService.class, Transactional.class)).isFalse();
        for (Method method : PasswordReauthenticationService.class.getDeclaredMethods()) {
            assertThat(AnnotatedElementUtils.hasAnnotation(method, Transactional.class)).as(method.toString()).isFalse();
        }
    }

    private static Set<String> callers() throws IOException {
        Set<String> result = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(MAIN)) {
            for (Path path : paths.filter(candidate -> candidate.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(path).toString().replace('\\', '/');
                if (relative.endsWith("/PasswordReauthenticationService.java")) {
                    continue;
                }
                if (Files.readString(path, StandardCharsets.UTF_8).contains("import com.ses.service.security."
                        + "PasswordReauthenticationService;")) {
                    result.add(relative);
                }
            }
        }
        return result;
    }
}
