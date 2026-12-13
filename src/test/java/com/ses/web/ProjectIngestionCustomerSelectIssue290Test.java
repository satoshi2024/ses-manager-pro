package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 案件メール取込レビューに顧客を選ぶ欄が無く確定できない問題（#290）の回帰テスト。
 * レビュー画面に顧客選択欄があり、候補取得・選択保持・customerId 送信・
 * 未選択時のエラー表示が JS に配線されていることを検証する。
 */
class ProjectIngestionCustomerSelectIssue290Test {

    @Test
    void レビュー画面に顧客選択欄があり確定時にcustomerIdを送る() throws IOException {
        String html = Files.readString(Paths.get(
                "src/main/resources/templates/project-ingestion/review.html"));
        assertTrue(html.contains("id=\"rv-customerId\""), "顧客選択欄が無い");

        String js = Files.readString(Paths.get(
                "src/main/resources/static/js/modules/project-ingestion.js"));
        assertTrue(js.contains("/api/customers/options"), "顧客候補を取得していない");
        assertTrue(js.contains("loadCustomerOptions(prj.customerId"), "保存済み選択を復元していない");
        assertTrue(js.contains("customerId: parseInt($('#rv-customerId').val())"),
                "確定・一時保存で customerId を送っていない");
        assertTrue(js.contains("error.project.validation.customerRequired"),
                "顧客未選択時のエラー表示が無い");
    }
}
