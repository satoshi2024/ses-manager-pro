package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1012: 資産CSV・外部アカウントCSVの出力リンクが画面の絞り込みを渡すことの守衛。
 *
 * <p>どちらも backend は絞り込みを受け付けていたが、画面のリンクが固定で
 * 全件出ていた。リンクのhrefを現在の検索条件で組み立てる配線が外れると
 * 同じ不具合へ戻るため、JSとテンプレートの契約を固定する。
 * 実際の行の絞り込みは AssetApiControllerTest の結合テストが検証する。</p>
 */
class AssetExportFilterContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 資産CSVリンクは検索条件を反映する_1012() throws IOException {
        String js = read("static/js/modules/asset.js");
        String html = read("templates/asset/list.html");

        assertThat(html).contains("id=\"btnExportCsv\"");
        // 一覧と出力で同じ検索条件の定義を共有する。
        assertThat(js).contains("function currentSearchParams()");
        assertThat(js).contains("keyword: $('#searchKeyword').val().trim()");
        assertThat(js).contains("category: $('#searchCategory').val()");
        assertThat(js).contains("status: $('#searchStatus').val()");
        assertThat(js).contains("function updateAssetExportLink()");
        assertThat(js).contains("$('#btnExportCsv').attr('href', '/api/assets/export'");
        // 入力・変更のたびと、一覧読み込み（リセット・初期表示）のたびに追随する。
        assertThat(js).contains("$('#searchKeyword').on('input', updateAssetExportLink)");
        assertThat(js).contains("$('#searchCategory, #searchStatus').on('change', updateAssetExportLink)");
        assertThat(js).contains("updateAssetExportLink();");
    }

    @Test
    void 外部アカウントCSVリンクは検索条件を反映しOUTBOXでは隠れる_1012() throws IOException {
        String js = read("static/js/modules/asset-accounts.js");
        String html = read("templates/asset/accounts.html");

        assertThat(html).contains("id=\"btnExportExternalAccountsCsv\"");
        assertThat(js).contains("function updateExternalAccountExportLink()");
        assertThat(js).contains("params.set('systemId', systemId)");
        assertThat(js).contains("params.set('status', status)");
        assertThat(js).contains("link.attr('href', '/api/external-accounts/export.csv'");
        assertThat(js).contains(
                "$('#filterSystemSelect, #filterStatusSelect').on('change', updateExternalAccountExportLink)");
        assertThat(js).contains("updateExternalAccountExportLink();");
        // OUTBOX一覧はexportの母集団と違うため、違う内容を出さずリンクを隠す。
        assertThat(js).contains("if (status === 'OUTBOX')");
        assertThat(js).contains("link.addClass('d-none')");
    }
}
