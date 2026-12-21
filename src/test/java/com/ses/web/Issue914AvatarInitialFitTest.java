package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #914: 要員詳細のアバター（100pxの丸）で長いイニシャルが折り返して
 * 上下が切れない契約。折り返し禁止＋文字数に応じた縮小で1行に収める。
 * 一覧の小さいアバターは変更しない。
 */
class Issue914AvatarInitialFitTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 詳細アバターのイニシャルは折り返さず文字数で縮小する() throws IOException {
        String detail = read("templates/engineer/detail.html");
        assertThat(detail).contains("id=\"det-avatar\"").contains("white-space: nowrap;");

        String js = read("static/js/modules/engineer-detail.js");
        assertThat(js).contains("'white-space': 'nowrap'")
                .contains("avatarInitialFontSize(label)")
                // 短いイニシャル（M.Y 等）は従来の40px、長いもの（U.長.Y.花=7文字）は20pxまで縮小
                .contains("if (length <= 3) return '2.5rem';")
                .contains("if (length === 7) return '1.25rem';")
                .contains("return '0.875rem';")
                // 写真表示へ切り替えたら縮小指定を残さない
                .contains("$avatar.css('font-size', '')");

        // 一覧アバター（36px）は詳細専用ルールの対象外で不変
        String listJs = read("static/js/modules/engineer.js");
        assertThat(listJs).contains("width: 36px; height: 36px;")
                .doesNotContain("avatarInitialFontSize");
    }
}
