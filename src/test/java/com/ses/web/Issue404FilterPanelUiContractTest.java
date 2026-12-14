package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #404: スマホ幅の絞り込み折りたたみは検索フォームだけを隠し、
 * 同じカード内の一覧テーブル（請求・支払の全タブ等）を消さないこと。
 */
class Issue404FilterPanelUiContractTest {

    @Test
    void 折りたたみ対象は検索フォームのみでcardBody全体ではない() throws IOException {
        String css = Files.readString(
                Path.of("src/main/resources/static/css/common.css"), StandardCharsets.UTF_8);
        assertThat(css).contains(".filter-card[data-filter-collapsed=\"true\"] #searchForm");
        assertThat(css).doesNotContain(".filter-card[data-filter-collapsed=\"true\"] > .card-body");
    }

    @Test
    void トグルのariaControlsは検索フォームを指す() throws IOException {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/common.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("toggle.setAttribute('aria-controls', form.id)");
        assertThat(js).doesNotContain("filterPanelBody");
    }
}
