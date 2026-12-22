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
 * #903: 完了トーストがヘッダーの検索・新規作成・通知・アバター（スマホでは
 * ハンバーガーも）を約3秒覆わないよう、ヘッダーの下に出す契約。
 *
 * <p>z-index 1060（モーダル 1055 より上）と pointer-events: none は維持し、
 * モーダル表示中でもトーストが見えること、コンテナが画面操作を塞がないことを守る。
 */
class Issue903ToastBelowHeaderTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void トーストはヘッダーの下に出てモーダルより前面に残る() throws IOException {
        String base = read("templates/layout/base.html");
        Matcher container = Pattern.compile("<div id=\"toast-container\"[^>]*>").matcher(base);
        assertThat(container.find()).isTrue();
        String tag = container.group();
        // 画面最上部（top-0）には置かない。上余白も付けず、CSS の top がそのまま表示位置になる。
        assertThat(tag).doesNotContain("top-0").doesNotContain("p-3");
        assertThat(tag).contains("position-fixed").contains("end-0");
        // モーダル（Bootstrap 既定 1055）より前面・コンテナは操作を塞がない。
        assertThat(tag).contains("z-index: 1060").contains("pointer-events: none");

        String css = read("static/css/common.css");
        // ヘッダー高さは --header-height（64px）で、スマホでも min-height として同じ値が効く。
        assertThat(css).contains("--header-height: 64px;");
        Matcher rule = Pattern.compile("(?s)#toast-container \\{(.*?)\\}").matcher(css);
        assertThat(rule.find()).as("#toast-container の位置指定").isTrue();
        assertThat(rule.group(1)).contains(
                "top: calc(var(--header-height) + 8px"
                        + " + var(--administrator-alert-height, 0px));");

        // 管理者不足アラートが出ている間は、その高さ分だけさらに下へずらし、
        // アラートとヘッダーに重ならない（実高さは common.js が測って入れる）
        assertThat(css).contains("body:has(> #administrator-readiness) #toast-container {");
        String js = read("static/js/common.js");
        assertThat(js).contains("_syncAlertOffset: function()")
                .contains("document.getElementById('administrator-readiness')")
                .contains("'--administrator-alert-height', alert.offsetHeight + 'px'")
                .contains("SES.toast.init();");
    }
}
