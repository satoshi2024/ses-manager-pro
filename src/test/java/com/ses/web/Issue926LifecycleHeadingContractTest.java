package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #926: ライフサイクル詳細のM1（390px）で、種別・状態のバッジ2つと案件名見出しが
 * 1行に並び、見出しが約100pxの列に押し込められて5行になっていた。
 * スマホ幅ではバッジを上の行に残し、見出しを幅いっぱいに使う。
 * 同型のマイライフサイクル詳細も同じ作りにする（他の詳細見出しはバッジが下行で同型でない）。
 */
class Issue926LifecycleHeadingContractTest {

    @Test
    void ライフサイクル詳細とマイ詳細の見出し行に共通クラスが付いている() throws IOException {
        for (String template : new String[]{"lifecycle/detail.html", "my/lifecycle-detail.html"}) {
            String html = Files.readString(
                    Path.of("src/main/resources/templates").resolve(template), StandardCharsets.UTF_8);
            assertThat(html).as(template)
                    .contains("class=\"detail-heading-main\"",
                            "detail-heading-with-badges");
        }
    }

    @Test
    void スマホ幅ではバッジが別行になり見出しが幅いっぱいになる() throws IOException {
        String css = Files.readString(Path.of("src/main/resources/static/css/common.css"),
                StandardCharsets.UTF_8);
        int media = css.indexOf("@media (max-width: 576px) {\n    .detail-heading-with-badges");
        assertThat(media).as("スマホ幅の見出し規則").isGreaterThanOrEqualTo(0);
        String block = css.substring(media, css.indexOf("\n}", media));
        assertThat(block).contains("flex-wrap: wrap",
                ".detail-heading-with-badges > :is(h2, h3, h4)",
                "order: 1", "flex: 1 1 100%");
        assertThat(css).contains(".detail-heading-main {", "min-width: 0");
    }
}
