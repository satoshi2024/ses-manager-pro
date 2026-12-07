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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MyBatis-Plus の mapper-locations には {@code classpath*:} の場所だけを置くこと。
 *
 * <p>MyBatis-Plus の {@code MybatisPlusProperties}（3.5.7、Spring Boot 4 の 3.5.19 も同じ）は JVM で 1 つの static な
 * {@code PathMatchingResourcePatternResolver} を使う。Spring Framework 6.2 から（7.1 も同じ）この resolver は根の directory の
 * Resource を cache する。星なしの {@code classpath:} や接頭辞の無い path の根は、解決した時の thread の class loader
 * を持つ Resource（{@code ClassPathResource} 等）になる。最初にそれを解決した context が埋め込みの Tomcat を起動して
 * いた（RANDOM_PORT 等）と、その Tomcat の class loader が cache に残り、その context を閉じた後に同じ JVM で起動する
 * context は全て「web application instance has been stopped already」で起動できなくなる（Spring Boot 3.5 へ上げた
 * 時に、実 Chrome の試験を続けて流して見つかった）。{@code classpath*:} の根は class loader を持たない URL の
 * Resource になるので当たらない。本番は context が 1 つなので当たらないが、試験の JVM では順番しだいで起きる。
 * XML の mapper は無いので、MyBatis-Plus の既定（{@code classpath*:/mapper/**}{@code /*.xml}）のままにする。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MyBatisMapperLocationsTest {

    /** mapper-locations の key（kebab・camel・snake の書き方）。 */
    private static final Pattern MAPPER_LOCATIONS_KEY =
            Pattern.compile("mapper[-_]?locations", Pattern.CASE_INSENSITIVE);
    /** key の後ろ（同じ行と、続く YAML の list の行）に書かれた XML の場所。ASCII の文字だけで区切る。 */
    private static final Pattern XML_LOCATION = Pattern.compile("(?<![A-Za-z0-9_./*:-])([A-Za-z0-9_./*:-]+\\.xml)");
    private static final Pattern YAML_LIST_ITEM = Pattern.compile("^\\s*-\\s+(.*)$");

    @Autowired
    private MybatisPlusProperties mybatisPlusProperties;

    @Test
    void 試験のcontextのmapper_locationsはclasspath星の場所だけ() {
        assertThat(mybatisPlusProperties.getMapperLocations())
                .as("mybatis-plus.mapper-locations（application.yml・application-test.yml）")
                .allMatch(location -> location.startsWith("classpath*:"));
    }

    @Test
    void 設定のfileとsourceのmapper_locationsにもclasspath星のほかの場所を書かない() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path root : List.of(Path.of("src", "main", "resources"), Path.of("src", "main", "java"),
                Path.of("src", "test", "resources"), Path.of("src", "test", "java"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile)
                        .filter(path -> path.toString().matches(".*\\.(ya?ml|properties|java)$")).toList()) {
                    if (file.endsWith(Path.of("MyBatisMapperLocationsTest.java"))) {
                        continue;
                    }
                    found.addAll(nonStarredLocations(file, Files.readAllLines(file, StandardCharsets.UTF_8)));
                }
            }
        }
        assertThat(found).as("mapper-locations は MyBatis-Plus の既定のままにする").isEmpty();
    }

    /** key を含む行の key より後ろと、それに続く YAML の list の行から、classpath*: で始まらない XML の場所を拾う。 */
    static List<String> nonStarredLocations(Path file, List<String> lines) {
        List<String> found = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher key = MAPPER_LOCATIONS_KEY.matcher(lines.get(i));
            if (!key.find()) {
                continue;
            }
            List<String> values = new ArrayList<>();
            values.add(lines.get(i).substring(key.end()));
            for (int j = i + 1; j < lines.size(); j++) {
                Matcher item = YAML_LIST_ITEM.matcher(lines.get(j));
                if (!item.matches()) {
                    break;
                }
                values.add(item.group(1));
            }
            for (String value : values) {
                Matcher location = XML_LOCATION.matcher(value);
                while (location.find()) {
                    if (!location.group(1).startsWith("classpath*:")) {
                        found.add(file + ":" + (i + 1) + " " + location.group(1));
                    }
                }
            }
        }
        return found;
    }

    @Test
    void 拾う側の検査は書き方を変えた星なしの場所も見逃さない() {
        Path file = Path.of("example.yml");
        assertThat(nonStarredLocations(file, List.of("  mapper-locations: classpath:mapper/**/*.xml"))).hasSize(1);
        assertThat(nonStarredLocations(file, List.of("  mapper-locations: mapper/**/*.xml"))).hasSize(1);
        assertThat(nonStarredLocations(file, List.of("  mapper-locations:", "    - classpath*:/a/**/*.xml",
                "    - classpath:mapper/**/*.xml"))).hasSize(1);
        assertThat(nonStarredLocations(file, List.of("mybatis-plus.mapperLocations=classpath*:/a/**/*.xml,/mapper/**/*.xml")))
                .hasSize(1);
        assertThat(nonStarredLocations(file, List.of(
                "registry.add(\"mybatis-plus.mapper-locations\", () -> \"classpath:mapper/**/*.xml\");"))).hasSize(1);
        assertThat(nonStarredLocations(file, List.of("  mapper-locations: classpath*:/mapper/**/*.xml"))).isEmpty();
        assertThat(nonStarredLocations(file, List.of("# mapper-locations は書かない（既定 classpath*:/mapper/**/*.xml）。"))).isEmpty();
    }
}
