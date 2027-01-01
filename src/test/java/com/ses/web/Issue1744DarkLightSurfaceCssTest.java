package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1744 ダークモードで .bg-light / .bg-white が白いまま残り、明るい文字が読めなくなるのを防ぐ。
 * 実ブラウザの描画ではなく、common.css の規則と配色の値で固定する。
 */
class Issue1744DarkLightSurfaceCssTest {

    private static final Path COMMON_CSS = Path.of("src/main/resources/static/css/common.css");
    private static final String[] DARK = {":root:not([data-bs-theme=\"light\"])", "[data-bs-theme=\"dark\"]"};

    @Test
    void 場所を問わずbgLightとbgWhiteを暗い面にする() throws Exception {
        String css = Files.readString(COMMON_CSS);
        for (String dark : DARK) {
            for (String surface : new String[] {".bg-light", ".bg-white"}) {
                // ロゴ・角印の画像の下地だけは白のまま残す。
                String base = dark + " " + surface + ":not(.img-thumbnail)";
                assertThat(ruleOf(css, base)).as(base)
                        .contains("background-color: var(--bg-tertiary) !important");
                // .text-muted は控えめな色のまま残し、ほかは本文の色にする。
                assertThat(ruleOf(css, base + ":not(.text-muted)")).as(base)
                        .contains("color: var(--text-primary) !important");
            }
        }
    }

    @Test
    void 暗い面の上で本文と控えめな文字がどちらも読める() throws Exception {
        String css = Files.readString(COMMON_CSS);
        double surface = luminance(darkValue(css, "--bg-tertiary"));
        assertThat(contrast(luminance(darkValue(css, "--text-primary")), surface)).isGreaterThan(4.5);
        assertThat(contrast(luminance(darkValue(css, "--text-muted")), surface)).isGreaterThan(4.5);
    }

    private static String ruleOf(String css, String selector) {
        Matcher m = Pattern.compile("(?:^|[,}/])\\s*" + Pattern.quote(selector) + "\\s*(?:,[^{}]*)?\\{([^}]*)\\}")
                .matcher(css);
        assertThat(m.find()).as(selector + " の規則がある").isTrue();
        return m.group(1);
    }

    /** ダークの値は最初の :root にある。 */
    private static String darkValue(String css, String name) {
        Matcher m = Pattern.compile(Pattern.quote(name) + ":\\s*(#[0-9a-fA-F]{6})").matcher(css);
        assertThat(m.find()).as(name).isTrue();
        return m.group(1);
    }

    private static double luminance(String hex) {
        double[] weight = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + i * 2, 3 + i * 2), 16) / 255.0;
            sum += weight[i] * (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return sum;
    }

    private static double contrast(double a, double b) {
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }
}
