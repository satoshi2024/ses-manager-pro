package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 結合テストR6 労働期限の画面側の回帰（#1392・#1393・#1394・#1396・#1397）。
 * サーバー側の判定は {@code LaborDeadlineBug1392To1397Test} で確かめる。
 */
class LaborDeadlineBug1392To1397UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative),
                StandardCharsets.UTF_8);
    }

    private String js() throws Exception {
        return read("static/js/modules/labor-contract-deadlines.js");
    }

    private String html() throws Exception {
        return read("templates/labor-contract-deadlines/list.html");
    }

    /** #1392: 申込み済みを表示し、ボタンは出さず、送信中は二度押しを止める。 */
    @Test
    void 申込み済み表示と二度押し防止がある() throws Exception {
        String js = js();
        assertThat(js).contains("item.conversionApplied",
                "laborDeadline.conversionApplied",
                "if (!item.conversionApplied && item.termType !== 'INDEFINITE')",
                "if (submitting) return;",
                "submitButton.disabled = true");
    }

    /** #1393: 対象でない・クーリング確認が必要な人でも申込みを記録できる。 */
    @Test
    void 対象でない人にも申込みボタンと注意が出る() throws Exception {
        String js = js();
        // ボタンの表示条件に conversionApplicable を使わない。
        assertThat(js).doesNotContain("item.conversionApplicable\n                    ? '<button",
                "item.conversionApplicable ? '<button");
        assertThat(js).contains("laborDeadline.conversionNotApplicableShort",
                "laborDeadline.conversionNotApplicable",
                "laborDeadline.conversionCoolingNote",
                "ld-conversion-note");
        assertThat(html()).contains("id=\"ld-conversion-note\"");
    }

    /** #1394: マネージャーには記録ボタン・見せない情報の絞り込みと列を出さない。 */
    @Test
    void マネージャーには記録操作と絞り込みを出さない() throws Exception {
        String html = html();
        String js = js();
        assertThat(html).contains("id=\"labor-deadline-can-record\"",
                "sec:authorize=\"hasAnyRole('管理者','HR')\" data-filter=\"noticeRequiredOnly=true\"",
                "sec:authorize=\"hasAnyRole('管理者','HR')\" data-filter=\"conversionOnly=true\"",
                "sec:authorize=\"hasAnyRole('管理者','HR')\" data-filter=\"undeliveredOnly=true\"");
        // 予告・無期転換・クーリングの列と記録の窓も管理者・HRだけ。
        assertThat(html).contains(
                "sec:authorize=\"hasAnyRole('管理者','HR')\" th:text=\"#{laborDeadline.colNoticeDeadline}\"",
                "sec:authorize=\"hasAnyRole('管理者','HR')\" th:text=\"#{laborDeadline.colConversion}\"",
                "sec:authorize=\"hasAnyRole('管理者','HR')\" th:text=\"#{laborDeadline.colCooling}\"",
                "id=\"labor-deadline-modal\" tabindex=\"-1\" aria-hidden=\"true\" "
                        + "sec:authorize=\"hasAnyRole('管理者','HR')\"");
        assertThat(js).contains("function canRecord()",
                "document.getElementById('labor-deadline-can-record')",
                "if (!record) {");
    }

    /** #1396: 判断・申込みを保存しても絞り込みが外れない。 */
    @Test
    void 保存後も絞り込みを保つ() throws Exception {
        String js = js();
        assertThat(js).contains("let currentFilter = '';",
                "currentFilter = filter || '';",
                "load(currentFilter);");
        assertThat(js).doesNotContain("load('');\n                    } else");
    }

    /** #1397: 窓に対象の氏名と契約期間が出る。 */
    @Test
    void 窓に氏名と契約期間が出る() throws Exception {
        String js = js();
        assertThat(html()).contains("id=\"ld-target\"");
        assertThat(js).contains("function fillTarget(item)",
                "item.engineerName",
                "item.contractStartDate",
                "item.contractEndDate",
                "laborDeadline.contractPeriod",
                "fillTarget(item);");
    }

    /** #1395: 本人へ伝えた日に未来の日を入れられない（サーバーでも断る）。 */
    @Test
    void 本人へ伝えた日は未来日を選べない() throws Exception {
        assertThat(js()).contains(
                "document.getElementById('ld-notified-date').max = todayLocal();");
    }
}
