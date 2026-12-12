package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 稼動分析・Bench一覧のページネーション UI 契約。
 */
@DisplayName("Analytics bench list pagination UI contract")
class AnalyticsBenchPaginationUiContractTest {

    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    @Test
    @DisplayName("Bench一覧にページ情報とページネーション枠があり、JS がページ分割する")
    void benchList_hasClientSidePagination() throws Exception {
        String html = Files.readString(RESOURCE_ROOT.resolve("templates/analytics/index.html"),
                StandardCharsets.UTF_8);
        assertTrue(html.contains("id=\"bench-page-info\""), "件数表示枠があること");
        assertTrue(html.contains("id=\"bench-pagination\""), "ページネーション枠があること");

        String js = Files.readString(RESOURCE_ROOT.resolve("static/js/modules/analytics.js"),
                StandardCharsets.UTF_8);
        assertTrue(js.contains("showBenchPage"), "ページ切替関数があること");
        assertTrue(js.contains("benchPage"), "ページ状態があること");
        assertTrue(js.contains("SES.pagination.render"), "共通ページネーションを使うこと");
        assertTrue(js.contains("common.page.info"), "件数メッセージを使うこと");
        assertTrue(js.contains("filteredBenchList.slice"), "クライアント側でページ分割すること");
    }

    @Test
    @DisplayName("グラフの契約ベース人数は「契約なし数」と表示し、待機一覧との定義差を注記する")
    void chartBenchLabel_distinguishesContractBasedCountFromBenchList() throws Exception {
        String messages = Files.readString(RESOURCE_ROOT.resolve("messages.properties"),
                StandardCharsets.UTF_8);
        // 契約ベースの人数（提案中・退場予定を含む）を、ステータスBenchの待機一覧と同じ「待機数」と呼ばない
        assertTrue(messages.contains("analytics.chart.benchCount=契約なし数"),
                "グラフの凡例は契約なし数であること");
        assertTrue(messages.contains("analytics.chart.benchNote="), "定義差の注記キーがあること");

        String html = Files.readString(RESOURCE_ROOT.resolve("templates/analytics/index.html"),
                StandardCharsets.UTF_8);
        assertTrue(html.contains("#{analytics.chart.benchNote}"), "グラフ下に注記を表示すること");

        String js = Files.readString(RESOURCE_ROOT.resolve("static/js/modules/analytics.js"),
                StandardCharsets.UTF_8);
        assertTrue(js.contains("analytics.chart.benchCount"), "グラフ凡例が契約なし数キーを使うこと");
    }
}
