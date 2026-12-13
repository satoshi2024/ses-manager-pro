package com.ses.common.i18n;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ライフサイクルの業務例外キーが4言語バンドルすべてに定義されていることの回帰テスト（#345）。
 * キーが無いと {@code BusinessException.of(400, key, "日本語")} の第3引数は差し込み値でしかないため、
 * 画面には汎用の「入力内容を確認してください。」だけが出て拒否理由が分からなくなる。
 */
class LifecycleErrorMessageKeysTest {

    private static final Pattern KEY_PATTERN = Pattern.compile("\"(error\\.lifecycle\\.[A-Za-z0-9_.]+)\"");

    @Test
    void 全てのライフサイクルエラーキーが4言語に定義されている() throws Exception {
        Set<String> usedKeys = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(Path.of("src/main/java"))) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher matcher = KEY_PATTERN.matcher(Files.readString(path, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    usedKeys.add(matcher.group(1));
                }
            }
        }
        assertTrue(usedKeys.size() > 40, "走査できていない疑いがあります: " + usedKeys.size());

        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource(bundle));
            Set<String> missing = new TreeSet<>(usedKeys);
            missing.removeAll(properties.stringPropertyNames());
            assertTrue(missing.isEmpty(), bundle + " に未定義のライフサイクルエラーキー: " + missing);
            for (String key : usedKeys) {
                assertTrue(!properties.getProperty(key).isBlank(), bundle + " の " + key + " が空です");
            }
        }
    }
}
