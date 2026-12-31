package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1668: 管理者専用API（マッピング登録・照合・編集・削除、ジョブ再試行・取消、月次照合の除外）の
 * ボタンは、マネージャー等APIで403になる利用者には表示しない。表示とAPI権限の一致を守る。
 */
class AccountingManagerButtonVisibility1668Test {

    private static String read(String path) throws Exception {
        return Files.readString(Paths.get(path), StandardCharsets.UTF_8);
    }

    @Test
    void adminOnlyButtonsAreHiddenFromNonAdmins() throws Exception {
        String html = read("src/main/resources/templates/accounting/integration.html");
        // 新規マッピング登録ボタンは管理者のみ（POST /api/accounting/mappings は管理者限定）
        assertThat(html).contains("id=\"btnNewMapping\" sec:authorize=\"hasRole('管理者')\"");
        assertThat(html).contains("id=\"btnModalRetry\" sec:authorize=\"hasRole('管理者')\"");
        assertThat(html).contains("id=\"btnModalCancel\" sec:authorize=\"hasRole('管理者')\"");
        // 既存の管理者限定表示（接続判定要素・CSV・送信候補種別）も維持する
        assertThat(html).contains("sec:authorize=\"hasRole('管理者')\" id=\"accountingCanManage\"");
        assertThat(html).contains("id=\"btnCsvExport\"");

        String js = read("src/main/resources/static/js/modules/accounting-integration.js");
        // 照合・編集・削除は canManage() のときだけ描画する
        assertThat(js).contains("${canManage() ? `<button class=\"btn btn-xs btn-outline-primary btn-verify-mapping\"");
        assertThat(js).contains("btn-edit-mapping");
        assertThat(js).contains("${canManage() ? `<button class=\"btn btn-xs btn-outline-danger btn-delete-mapping\"");
        // ジョブ再試行・取消、月次照合の除外も管理者のみ
        assertThat(js).contains("if (canManage() && (j.status === 'RETRYABLE' || j.status === 'FAILED'))");
        assertThat(js).contains("if (canManage() && (j.status === 'PENDING'");
        assertThat(js).contains("if (canManage() && it.status !== 'MATCHED' && it.status !== 'IGNORED')");
        // 送信・接続・解除も従来どおり canManage() 判定（判定要素が無ければ出さない=fail closed）
        assertThat(js).contains("return $('#accountingCanManage').length > 0;");
        assertThat(js).contains("let sendHtml = canManage()");
    }

    @Test
    void adminOnlyApisStayAdminOnly() throws Exception {
        String api = read("src/main/java/com/ses/controller/api/AccountingIntegrationApiController.java");
        // 画面は管理者・マネージャー、書込み系は管理者のみという前提が崩れていないこと
        assertThat(api).contains("@PreAuthorize(\"hasAnyRole('管理者', 'マネージャー')\")");
        for (String mapping : new String[]{
                "@PostMapping(\"/mappings\")", "@PostMapping(\"/mappings/{id}/verify\")",
                "@DeleteMapping(\"/mappings/{id}\")", "@PostMapping(\"/jobs/{id}/retry\")",
                "@PostMapping(\"/jobs/{id}/cancel\")", "@PostMapping(\"/reconciliation/ignore\")"}) {
            int idx = api.indexOf(mapping);
            assertThat(idx).as(mapping).isGreaterThanOrEqualTo(0);
            assertThat(api.substring(idx, Math.min(api.length(), idx + 200)))
                    .as(mapping + " は管理者限定").contains("@PreAuthorize(\"hasRole('管理者')\")");
        }
    }
}
