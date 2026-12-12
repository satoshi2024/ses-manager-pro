package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #236 会計・支払連携の英語内部コード表示の回帰テスト。 */
class AccountingCodeLabelIssue236UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 月次照合の種別とジョブ状態遷移は表示名で出す() throws Exception {
        String js = read("static/js/modules/accounting-integration.js");

        // data-category属性の生コード（除外保存用）は対象外。表示バッジだけを表示名にする。
        assertThat(js).contains("reconcileCategoryLabel(it.category)",
                "jobStatusLabel(e.fromStatus || 'INIT')", "jobStatusLabel(e.toStatus)",
                "localizeJobEventDetail(e.safeDetail)")
                .doesNotContain("border\">${escapeHtml(it.category)}", "escapeHtml(e.fromStatus", "escapeHtml(e.toStatus)");

        // 表示名キーは4言語すべてに存在する（キー欠落時は内部コードがそのまま出る）。
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read(bundle);
            assertThat(messages).as(bundle).contains(
                    "accounting.jobStatus.PENDING=", "accounting.jobStatus.FAILED=",
                    "accounting.reconcileCategory.EXPENSE=", "accounting.reconcileCategory.PAYMENT=",
                    "accounting.reconcileCategory.EXTERNAL_FETCH_ERROR=",
                    "accounting.jobEvent.transition=");
        }
        assertThat(read("messages.properties")).contains(
                "accounting.jobStatus.PENDING=待機中", "accounting.jobStatus.FAILED=失敗",
                "accounting.reconcileCategory.EXPENSE=経費", "accounting.reconcileCategory.PAYMENT=支払",
                "accounting.reconcileCategory.EXTERNAL_FETCH_ERROR=外部取得エラー");
    }
}
