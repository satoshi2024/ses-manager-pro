package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #398: 本人請求一覧の受付番号リンクがライトテーマで白文字にならないこと。 */
class PrivacyDsarListLinkContrastTest {

    @Test
    void 受付番号リンクは白文字クラスを使わずライトテーマの表内リンク色も上書きされる() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/privacy-dsar.js"));
        assertThat(js).doesNotContain("link-light");
        assertThat(js).contains("fw-semibold\" href=\"/privacy/dsar/");

        String css = Files.readString(Path.of("src/main/resources/static/css/common.css"));
        assertThat(css).contains("[data-bs-theme=\"light\"] .table-dark td a.link-light");
        assertThat(css).contains("color: var(--accent-blue) !important;");
    }
}
