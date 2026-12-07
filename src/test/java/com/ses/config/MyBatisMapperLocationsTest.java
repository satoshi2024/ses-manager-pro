package com.ses.config;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MyBatis-Plus の mapper-locations に {@code classpath:}（星なし）の場所を置かないこと。
 *
 * <p>MyBatis-Plus 3.5.7 の {@code MybatisPlusProperties} は JVM で 1 つの static な
 * {@code PathMatchingResourcePatternResolver} を使う。Spring Framework 6.2 からこの resolver は根の directory の
 * Resource を cache する。{@code classpath:mapper/**}{@code /*.xml} の根は、最初に解決した時の thread の
 * class loader を持つ {@code ClassPathResource} になる。最初の context が埋め込みの Tomcat の起動の中で解決すると、
 * その Tomcat の class loader が cache に残り、その context を閉じた後に同じ JVM で起動する context は全て
 * 「web application instance has been stopped already」で起動できなくなる（Spring Boot 3.5 へ上げた時に、
 * 実 Chrome の試験を続けて流して見つかった）。本番は context が 1 つなので当たらないが、試験の JVM では
 * 試験の順番しだいで起きる。XML の mapper は無いので、MyBatis-Plus の既定（{@code classpath*:/mapper/**}{@code /*.xml}。
 * 根は class loader を持たない URL の Resource になる）のままにする。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MyBatisMapperLocationsTest {

    private static final Pattern STARLESS_CLASSPATH_LOCATION =
            Pattern.compile("mapper-locations\\s*[:=]\\s*[\"']?classpath:");

    @Autowired
    private MybatisPlusProperties mybatisPlusProperties;

    @Test
    void 試験のcontextのmapper_locationsに星なしのclasspathの場所が無い() {
        assertThat(mybatisPlusProperties.getMapperLocations())
                .as("mybatis-plus.mapper-locations（application.yml・application-test.yml）")
                .noneMatch(location -> location.startsWith("classpath:"));
    }

    @Test
    void 設定のfileと試験のsourceにも星なしのclasspathのmapper_locationsを書かない() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path root : List.of(Path.of("src", "main", "resources"), Path.of("src", "test", "resources"),
                Path.of("src", "test", "java"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile)
                        .filter(path -> path.toString().matches(".*\\.(ya?ml|properties|java)$")).toList()) {
                    if (file.endsWith(Path.of("MyBatisMapperLocationsTest.java"))) {
                        continue;
                    }
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        if (STARLESS_CLASSPATH_LOCATION.matcher(lines.get(i)).find()) {
                            found.add(file + ":" + (i + 1));
                        }
                    }
                }
            }
        }
        assertThat(found).as("mapper-locations は MyBatis-Plus の既定のままにする").isEmpty();
    }
}
