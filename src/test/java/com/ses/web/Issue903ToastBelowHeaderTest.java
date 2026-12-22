package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #903: 完了トーストがヘッダーの操作や見出し右の主ボタンを覆わないよう、
 * 画面の下側（スマホは下中央）に出す契約。
 *
 * <p>z-index 1060（モーダル 1055 より上）と pointer-events: none は維持し、
 * モーダル表示中でもトーストが見えること、コンテナが画面操作を塞がないことを守る。
 */
class Issue903ToastBelowHeaderTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void トーストは画面の下側に出てモーダルより前面に残る() throws IOException {
        String base = read("templates/layout/base.html");
        Matcher container = Pattern.compile("<div id=\"toast-container\"[^>]*>").matcher(base);
        assertThat(container.find()).isTrue();
        String tag = container.group();
        assertThat(tag).doesNotContain("top-0").contains("position-fixed").contains("end-0");
        // モーダル（Bootstrap 既定 1055）より前面・コンテナは操作を塞がない。
        assertThat(tag).contains("z-index: 1060").contains("pointer-events: none");

        String css = read("static/css/common.css");
        Matcher rule = Pattern.compile("(?s)#toast-container \\{(.*?)\\}").matcher(css);
        assertThat(rule.find()).as("#toast-container の位置指定").isTrue();
        assertThat(rule.group(1)).contains("bottom:").doesNotContain("top:");
        // 要員画面の未送信パネルが出ている間は、その上に積む
        assertThat(rule.group(1)).contains("var(--ses-toast-lift, 0px)");
        assertThat(read("static/js/common.js")).contains("SES.toastLift.init();")
                .contains("setProperty('--ses-toast-lift'");
        // スマホ幅は下中央
        assertThat(css).containsPattern(
                "@media \\(max-width: 576px\\) \\{\\s*#toast-container \\{\\s*left: 0;\\s*margin-inline: auto;");
        // 閉じる「×」は 32px 四方（#912）
        assertThat(css).containsPattern(
                "#toast-container \\.toast \\.btn-close \\{[^}]*width: 32px;\\s*height: 32px;");
    }
}
