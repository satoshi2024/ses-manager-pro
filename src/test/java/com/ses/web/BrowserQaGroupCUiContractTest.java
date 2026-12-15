package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ブラウザQA #519・#664・#665・#666・#669・#671・#675・#684・#686 の画面契約。
 *
 * <p>JSの分岐はNodeで実際に実行し、テンプレートでしか決まらない文言キー・列幅・
 * 折り返しをここで固定する。実ブラウザの描画確認ではないため、#666は列幅の合計が
 * 報告された1440px表示のコンテンツ幅1130px以下であることまでを数値で示す。
 */
class BrowserQaGroupCUiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> BUNDLES = List.of(
            "messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");

    private static final List<String> NEW_KEYS = List.of(
            "common.page.sizeOption",
            "oneOnOne.hrOnly", "oneOnOne.record", "oneOnOne.searchPlaceholder",
            "oneOnOne.cancelReason", "error.oneOnOne.cancelReasonRequired",
            "error.oneOnOne.cancelReasonTooLong",
            "workRecord.approveConfirm.title", "workRecord.approveConfirm.text",
            "workRecord.rejectConfirm.title", "workRecord.rejectConfirm.text",
            "workRecord.toast.approved", "workRecord.toast.rejected",
            "invoice.print.title", "invoice.print.pdfDownload", "invoice.print.documentTitle",
            "invoice.print.dueDate", "invoice.print.customerLine",
            "invoice.print.registrationNumber", "invoice.print.description",
            "invoice.print.taxableSubtotal", "invoice.print.taxWithRate",
            "invoice.print.bankInfo", "invoice.print.loadFailed");

    private static String read(String path) throws IOException {
        return Files.readString(RESOURCES.resolve(path), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(RESOURCES.resolve(name), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    @Test
    void 画面JSの分岐がNodeで動く() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process process = new ProcessBuilder("node", "src/test/resources/js/browser-qa-group-c-test.js")
                .redirectErrorStream(true).directory(Path.of(".").toFile()).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    private static boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return process.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    void 新しい文言キーが4言語すべてにある() throws IOException {
        for (String name : BUNDLES) {
            Properties properties = bundle(name);
            for (String key : NEW_KEYS) {
                assertThat(properties.getProperty(key)).as(name + " の " + key).isNotBlank();
            }
        }
    }

    @Test
    void 勤怠の状態と表示件数はテンプレートで翻訳する() throws IOException {
        String html = read("templates/work-record/list.html");
        // #664: DBへ送る value は日本語のまま、表示だけを既存の状態キーで翻訳する。
        for (String status : List.of("未入力", "入力中", "提出済", "確定", "差戻し")) {
            assertThat(html).contains("<option value=\"" + status + "\" th:text=\"#{workRecord.status."
                    + status + "}\">");
        }
        assertThat(html).contains("#{common.page.sizeOption(20)}",
                "#{common.page.sizeOption(50)}", "#{common.page.sizeOption(100)}");
        assertThat(bundle("messages_en.properties").getProperty("common.page.sizeOption"))
                .isEqualTo("{0} items");
    }

    @Test
    void 実績グリッドの列幅合計が1440px表示のコンテンツ幅に収まる() throws IOException {
        String html = read("templates/work-record/list.html");
        String js = read("static/js/modules/work-record.js");

        Matcher colgroup = Pattern.compile("<colgroup>(.*?)</colgroup>", Pattern.DOTALL).matcher(html);
        assertThat(colgroup.find()).isTrue();
        List<Integer> widths = new ArrayList<>();
        Matcher width = Pattern.compile("width: (\\d+)px").matcher(colgroup.group(1));
        while (width.find()) {
            widths.add(Integer.parseInt(width.group(1)));
        }
        assertThat(widths).containsExactly(200, 126, 90, 100, 96, 96, 88, 94, 214);
        int total = widths.stream().mapToInt(Integer::intValue).sum();
        // #666の実測: 1440x900 で .table-responsive の clientWidth は1130px。
        assertThat(total).isEqualTo(1104).isLessThanOrEqualTo(1130);
        assertThat(html).contains("table-layout: fixed;", "min-width: 1104px;",
                ".work-record-grid .actual-hours-input { min-width: 88px; }",
                ".work-record-grid .remarks-input { min-width: 80px; }");
        // セルの左右余白6pxずつを引いても、実績88px・備考80pxの入力欄が列内に収まる。
        assertThat(widths.get(3) - 12).isGreaterThanOrEqualTo(88);
        assertThat(widths.get(7) - 12).isGreaterThanOrEqualTo(80);
        // 備考の旧140px固定と、操作ボタンの1行固定を戻さない。
        assertThat(js).doesNotContain("min-width: 140px", "d-inline-flex flex-nowrap");
        assertThat(js).contains("d-flex flex-wrap justify-content-end");
        // #665: ブラウザ標準ダイアログを戻さない。
        assertThat(js).doesNotContain("prompt(", "alert(");
    }

    @Test
    void 請求書印刷は全項目をサーバ解決した文言で描き日本語の帳票表記を保つ() throws IOException {
        String html = read("templates/invoice/print.html");
        assertThat(html).contains("th:inline=\"javascript\"", "window.INVOICE_PRINT_MESSAGES",
                "#{invoice.print.title}", "#{common.btn.print}", "#{invoice.print.pdfDownload}",
                "#{invoice.print.documentTitle}", "#{invoice.table.invoiceNumber}",
                "#{invoice.table.issueDate}", "#{invoice.table.month}", "#{invoice.print.dueDate}",
                "#{invoice.print.customerLine}", "#{invoice.print.registrationNumber}",
                "#{invoice.print.description}", "#{invoice.table.amount}",
                "#{invoice.print.taxableSubtotal}", "#{invoice.print.taxWithRate}",
                "#{invoice.table.total}", "#{invoice.print.bankInfo}", "#{invoice.print.loadFailed}",
                "new Intl.DateTimeFormat(locale");
        // 描画JS側に日本語ラベルの直書きを残さない（th:text の初期表示は除く）。
        String script = html.substring(html.indexOf("function renderInvoice"));
        assertThat(script).doesNotContain("請求書番号:", "発行日:", "対象月:", "お支払期限",
                "御中", "登録番号:", "<td>摘要</td>", "対象 小計", "消費税(", "合計:", "振込先:");

        Properties ja = bundle("messages.properties");
        assertThat(ja.getProperty("invoice.print.documentTitle")).isEqualTo("請求書");
        assertThat(ja.getProperty("invoice.print.dueDate")).isEqualTo("お支払期限");
        assertThat(ja.getProperty("invoice.print.customerLine")).isEqualTo("{0} 御中");
        assertThat(ja.getProperty("invoice.print.taxableSubtotal")).isEqualTo("{0}%対象 小計");
        assertThat(ja.getProperty("invoice.print.taxWithRate")).isEqualTo("消費税({0}%)");
        Properties en = bundle("messages_en.properties");
        assertThat(en.getProperty("invoice.print.documentTitle")).isEqualTo("Invoice");
        assertThat(en.getProperty("invoice.print.customerLine")).isEqualTo("To: {0}");

        assertThat(read("static/js/modules/invoice.js"))
                .contains("invoicePaginationInfo(data.data)")
                .doesNotContain("件中 ${data.data.records.length} 件を表示");
    }

    @Test
    void 原価権限はモーダル表示前に固定し契約ページングはスマホ幅で折り返す() throws IOException {
        String contractJs = read("static/js/modules/contract.js");
        String edit = contractJs.substring(contractJs.indexOf("function openEditContract"));
        // #684: shown.bs.modal が読む前に、この応答の canViewCost を固定する。
        assertThat(edit.indexOf("window.contractCanViewCost = c.canViewCost === true;"))
                .isGreaterThanOrEqualTo(0)
                .isLessThan(edit.indexOf("bootstrap.Modal.getOrCreateInstance"));
        String priceJs = read("static/js/modules/contract-price-revision.js");
        assertThat(priceJs).contains("$('#priceRevisionArea').toggle(window.contractCanViewCost === true);",
                "window.contractCanViewCost !== true")
                .doesNotContain("alert(");

        // #686: フッターだけでなく、件数選択を含む内側とページ番号の一覧も折り返す。
        String html = read("templates/contract/list.html");
        assertThat(html).contains(
                "class=\"d-flex flex-wrap align-items-center justify-content-end gap-2 ms-auto mw-100\"",
                "class=\"pagination pagination-sm mb-0 flex-wrap justify-content-end\" id=\"contract-pagination\"");
    }
}
