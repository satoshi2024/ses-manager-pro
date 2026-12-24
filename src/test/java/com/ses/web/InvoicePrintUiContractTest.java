package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #871: 請求書印刷画面（invoice/print.html）の印刷CSS・金額枠・書式契約。
 * ブラウザ実機／モバイル幅の目視確認は別途必要で、ここではCSS契約と
 * Node実行による描画HTML（負額・日付・thead）を検証する。
 */
class InvoicePrintUiContractTest {

    private static String printHtml() throws IOException {
        return Files.readString(Path.of("src/main/resources/templates/invoice/print.html"),
                StandardCharsets.UTF_8);
    }

    @Test
    void 印刷CSSはA4余白と改ページ制御を持つこと() throws IOException {
        String html = printHtml();
        assertTrue(html.contains("@page { size: A4; margin: 12mm; }"), html);
        assertTrue(html.contains("@media print"), html);
        // 印刷時は画面用余白を解除してブラウザ余白と二重にしない。
        assertTrue(html.contains("body { padding: 0; }"), html);
        assertTrue(html.contains(".invoice-box { max-width: none; padding: 0;"), html);
        assertTrue(html.contains("thead { display: table-header-group; }"), html);
        assertTrue(html.contains("tr { break-inside: avoid; }"), html);
        assertTrue(html.contains(".keep-together { break-inside: avoid; }"), html);
        // 金額枠はflex（float禁止）でモバイル幅でもはみ出さない。
        assertTrue(html.contains(".amount-box { display: flex;"), html);
        assertFalse(html.contains("float: right"), html);
        assertTrue(html.contains("name=\"viewport\""), html);
        assertTrue(html.contains(".table-scroll { overflow-x: auto; }"), html);
        // 明細ヘッダは折り返さず、列幅はcolgroupで固定する。
        assertTrue(html.contains("thead th {"), html);
        assertTrue(html.contains("white-space: nowrap;"), html);
        assertTrue(html.contains("<colgroup>"), html);
    }

    @Test
    void 税区分列は18パーセントで合計100パーセントかつ折り返さないこと() throws IOException {
        // #881: 税区分11%ではEN見出し「Tax Category」が見切れ（実測105px）、
        // JA「8%（軽減）」が語中折返しになった。品目列から移して18%とし、
        // セル自体もnowrapで語中折返しを防ぐ。列幅はpadding込み（border-box）のため、
        // 内容幅はセルpadding左右計10pxを差し引いて判定する。最長は中文ラベル
        // 「8%（优惠税率）」で、全角6文字×16px＋「8%」≒114px。
        String html = printHtml();
        java.util.List<Integer> widths = new java.util.ArrayList<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("<col style=\"width: (\\d+)%\">").matcher(html);
        while (matcher.find()) {
            widths.add(Integer.parseInt(matcher.group(1)));
        }
        // 旧形式（摘要75%・金額25%）の後に新形式7列が続く並びを前提とする。
        assertTrue(widths.size() == 9, widths.toString());
        assertTrue(widths.subList(0, 2).equals(java.util.List.of(75, 25)), widths.toString());
        java.util.List<Integer> columns = widths.subList(2, 9);
        assertTrue(columns.stream().mapToInt(Integer::intValue).sum() == 100, columns.toString());
        assertTrue(columns.get(6) == 18, columns.toString());
        // 最小表幅でも、padding差し引き後の税区分列の内容幅が最長ラベル114pxを下回らないこと。
        assertTrue(html.contains(".items-table { min-width: 720px;"), html);
        assertTrue(html.contains("table td, .invoice-box table th { padding: 5px;"), html);
        assertTrue(720.0 * columns.get(6) / 100 - 10 >= 114, columns.toString());
        assertTrue(html.contains(".items-table td.tax-category { white-space: nowrap;"), html);
        assertTrue(html.contains("class=\"text-center tax-category\""), html);
    }

    @Test
    void 軽減税率ラベルが4言語に存在すること() throws IOException {
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String props = Files.readString(Path.of("src/main/resources").resolve(file),
                    StandardCharsets.UTF_8);
            assertTrue(props.contains("invoice.print.taxReduced="), file);
            assertTrue(props.contains("invoice.print.actual="), file);
            assertTrue(props.contains("invoice.print.settlementRange="), file);
        }
        String ja = Files.readString(Path.of("src/main/resources/messages.properties"),
                StandardCharsets.UTF_8);
        assertTrue(ja.contains("invoice.print.taxReduced=8%（軽減）"), ja);
    }

    @Test
    void 描画HTMLは負額と日付がPDF版書式でtheadを持つこと() throws Exception {
        boolean nodeAvail = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            nodeAvail = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (Exception ignored) {
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvail, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvail, "Node.js が利用できないため skip します");
        }

        String html = printHtml();
        int scriptStart = html.lastIndexOf("<script th:inline=\"javascript\">");
        int codeStart = html.indexOf('\n', scriptStart) + 1;
        int codeEnd = html.indexOf("</script>", codeStart);
        String code = html.substring(codeStart, codeEnd);

        String harness = """
                global.window = {
                    INVOICE_PRINT_LOCALE: 'ja',
                    INVOICE_PRINT_MESSAGES: {
                        documentTitle: '請求書', invoiceNumber: '請求書番号', issueDate: '発行日',
                        billingMonth: '請求月', dueDate: 'お支払期限', customerLine: '{0} 御中',
                        registrationNumber: '登録番号', description: '摘要', amount: '金額',
                        taxableSubtotal: '{0}%対象 小計', taxWithRate: '消費税({0}%)', total: '合計',
                        bankInfo: '振込先', loadFailed: '失敗', returnDocumentTitle: '返還請求書',
                        subject: '件名', totalAmount: 'ご請求金額（税込）', returnTotalAmount: '返還金額（税込）',
                        itemName: '品目・内容', quantity: '数量', unit: '単位', unitPrice: '単価',
                        taxCategory: '税区分', taxExempt: '対象外', exemptAmount: '対象外', remarks: '備考',
                        tel: 'TEL', staff: '担当', honorific: '様', originalInvoiceNo: '元請求書番号',
                        originalTransactionDate: '元取引年月日', actual: '実績', settlementRange: '精算幅',
                        taxReduced: '8%（軽減）'
                    }
                };
                global.__el = {};
                global.document = {
                    addEventListener: () => {},
                    getElementById: () => global.__el
                };
                """ + code + """
                renderInvoice({
                    invoiceType: 'RETURN', invoiceNo: 'INV-202612-0001', issuedDate: '2026-12-21',
                    billingMonth: '2026-12', dueDate: null, subject: '2026年11月分 業務委託料（返還）',
                    originalInvoiceNo: 'INV-202611-0004', originalTransactionDate: '2026-11-30',
                    taxRatePercent: '10', taxable10: -1612886, tax10: -161289,
                    subtotal: -1612886, tax: -161289, total: -1774175,
                    customer: { companyName: '株式会社顧客', address: '東京都' },
                    issuer: { legalName: '株式会社自社' }, companyName: '株式会社自社',
                    companyRegistrationNumber: 'T1234567890123', companyBankInfo: '',
                    items: [{
                        lineType: 'BASE', itemName: 'SES業務委託料（基本）', detailText: '案件: 基幹刷新',
                        engineerDisplayName: 'コ.', workPeriodFrom: '2026-11-01', workPeriodTo: '2026-11-30',
                        actualHours: 190.25, settlementMin: 140, settlementMax: 180,
                        quantity: 1, unit: '式', unitPrice: -900000, amount: -900000, taxCategory: '8R'
                    }]
                });
                console.log(global.__el.innerHTML);
                """;

        Path tmp = Files.createTempFile("invoice-print-test", ".js");
        try {
            Files.writeString(tmp, harness, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", tmp.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), output);
            assertTrue(process.exitValue() == 0, output);
            // 負額はPDF版と同じ -¥…-（￥-… ではない）
            assertTrue(output.contains("-¥1,774,175-"), output);
            assertFalse(output.contains("￥-"), output);
            assertTrue(output.contains("-¥900,000"), output);
            // 日付は年月日表記（ISOをそのまま出さない）
            assertTrue(output.contains("2026年12月21日"), output);
            assertTrue(output.contains("2026年11月30日"), output);
            assertFalse(output.contains("2026-12-21"), output);
            // thead/tbody と軽減税率・金額枠flexクラス
            assertTrue(output.contains("<thead>"), output);
            assertTrue(output.contains("<tbody>"), output);
            assertTrue(output.contains("8%（軽減）"), output);
            assertTrue(output.contains("tax-category"), output);
            assertTrue(output.contains("width: 18%"), output);
            assertTrue(output.contains("amount-box"), output);
            assertFalse(output.contains("float:"), output);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * #1252: 英語のlegacy明細でも定型品目「定型品目名 要員名 様 / 案件名」の
     * 定型部分が変換され（要員名・案件名は原文）、未対応言語 fr では件名・品目・
     * 補足・単位とも日本語の原文のまま（中国語の「（返还）」等が付かない）。
     */
    @Test
    void 英語legacy明細の定型品目が変換され未対応言語frでは原文のままであること() throws Exception {
        String en = renderPrint("en", """
                {
                    documentTitle: 'Invoice', invoiceNumber: 'Invoice No.', issueDate: 'Issue Date',
                    billingMonth: 'Billing Month', dueDate: 'Due Date', customerLine: '{0}',
                    registrationNumber: 'Registration No.', description: 'Description', amount: 'Amount',
                    taxableSubtotal: '{0}% taxable', taxWithRate: 'Tax ({0}%)', total: 'Total',
                    bankInfo: 'Bank', loadFailed: 'Failed', returnDocumentTitle: 'Return Invoice',
                    subject: 'Subject', totalAmount: 'Total Amount', returnTotalAmount: 'Return Amount',
                    itemName: 'Item', quantity: 'Qty', unit: 'Unit', unitPrice: 'Unit Price',
                    taxCategory: 'Tax', taxExempt: 'Exempt', exemptAmount: 'Exempt', remarks: 'Remarks',
                    tel: 'TEL', staff: 'Staff', honorific: 'Mr./Ms.',
                    originalInvoiceNo: 'Original Invoice No.', originalTransactionDate: 'Original Date',
                    actual: 'Actual', settlementRange: 'Settlement range', taxReduced: '8% (reduced)',
                    itemBaseServiceFee: 'SES Service Fee (Base)',
                    itemBaseDispatchFee: 'Staff Dispatch Fee (Base)',
                    itemOverSettlement: 'Overtime Adjustment', itemUnderSettlement: 'Deduction Adjustment',
                    itemOverDispatchFee: 'Staff Dispatch Fee (Overtime Adjustment)',
                    itemUnderDispatchFee: 'Staff Dispatch Fee (Deduction Adjustment)',
                    subjectServiceFee: 'Service Fee', subjectDispatchFee: 'Staff Dispatch Fee',
                    subjectMixedFee: 'Service Fee / Staff Dispatch Fee',
                    project: 'Project', period: 'Period', upperLimit: 'Upper limit',
                    lowerLimit: 'Lower limit', unitLot: 'lot'
                }""", """
                {
                    invoiceNo: 'INV-202612-0001', issuedDate: '2026-12-21', billingMonth: '2026-12',
                    dueDate: null, subject: '2026年11月分 SES業務委託料', taxRatePercent: '10',
                    subtotal: 951250, tax: 95125, total: 1046375,
                    customer: { companyName: 'Customer Inc.', address: '' },
                    issuer: { legalName: 'Issuer Inc.' }, companyName: 'Issuer Inc.',
                    companyRegistrationNumber: '', companyBankInfo: '',
                    items: [
                        { description: 'SES業務委託料（基本） K.Y 様 / 基幹刷新', amount: 900000 },
                        { description: '超過精算 K.Y 様 / 基幹刷新', amount: 51250 }
                    ]
                }""");
        assertTrue(en.contains("SES Service Fee (Base) K.Y / 基幹刷新"), en);
        assertTrue(en.contains("Overtime Adjustment K.Y / 基幹刷新"), en);
        assertTrue(en.contains("2026-11 SES Service Fee"), en);
        assertFalse(en.contains("SES業務委託料（基本） K.Y 様"), en);

        // fr は文言束が日本語へ落ちる前提のラベルで、変換だけが走らないことを見る
        String fr = renderPrint("fr", """
                {
                    documentTitle: '請求書', invoiceNumber: '請求書番号', issueDate: '発行日',
                    billingMonth: '請求月', dueDate: 'お支払期限', customerLine: '{0} 御中',
                    registrationNumber: '登録番号', description: '摘要', amount: '金額',
                    taxableSubtotal: '{0}%対象 小計', taxWithRate: '消費税({0}%)', total: '合計',
                    bankInfo: '振込先', loadFailed: '失敗', returnDocumentTitle: '返還請求書',
                    subject: '件名', totalAmount: 'ご請求金額（税込）', returnTotalAmount: '返還金額（税込）',
                    itemName: '品目・内容', quantity: '数量', unit: '単位', unitPrice: '単価',
                    taxCategory: '税区分', taxExempt: '対象外', exemptAmount: '対象外', remarks: '備考',
                    tel: 'TEL', staff: '担当', honorific: '様', originalInvoiceNo: '元請求書番号',
                    originalTransactionDate: '元取引年月日', actual: '実績', settlementRange: '精算幅',
                    taxReduced: '8%（軽減）',
                    itemBaseServiceFee: 'SES業務委託料（基本）', itemBaseDispatchFee: '派遣料金（基本）',
                    itemOverSettlement: '超過精算', itemUnderSettlement: '控除精算',
                    itemOverDispatchFee: '派遣料金（超過精算）', itemUnderDispatchFee: '派遣料金（控除精算）',
                    subjectServiceFee: '業務委託料', subjectDispatchFee: '派遣料金',
                    subjectMixedFee: '業務委託料・派遣料金',
                    project: '案件', period: '期間', upperLimit: '上限', lowerLimit: '下限', unitLot: '式'
                }""", """
                {
                    invoiceType: 'RETURN', invoiceNo: 'INV-202612-0002', issuedDate: '2026-12-21',
                    billingMonth: '2026-12', dueDate: null, subject: '2026年11月分 業務委託料（返還）',
                    taxRatePercent: '10', subtotal: -900000, tax: -90000, total: -990000,
                    customer: { companyName: '株式会社顧客', address: '' },
                    issuer: { legalName: '株式会社自社' }, companyName: '株式会社自社',
                    companyRegistrationNumber: '', companyBankInfo: '',
                    items: [{
                        lineType: 'BASE', itemName: 'SES業務委託料（基本）',
                        detailText: '案件: 基幹刷新 / 実績 190.25h（精算幅 140.00h〜180.00h）',
                        engineerDisplayName: 'K.Y', quantity: 1, unit: '式',
                        unitPrice: -900000, amount: -900000, taxCategory: '10'
                    }]
                }""");
        assertTrue(fr.contains("2026年11月分 業務委託料（返還）"), fr);
        assertFalse(fr.contains("返还"), fr);
        assertTrue(fr.contains("SES業務委託料（基本） K.Y 様"), fr);
        assertTrue(fr.contains("案件: 基幹刷新 / 実績 190.25h（精算幅 140.00h〜180.00h）"), fr);
        assertTrue(fr.contains(">式<"), fr);
    }

    /** print.html の描画スクリプトを Node で実行し、生成HTMLを返す。 */
    private String renderPrint(String locale, String messagesJs, String dataJs) throws Exception {
        boolean nodeAvail = false;
        try {
            Process check = new ProcessBuilder("node", "-v").start();
            nodeAvail = check.waitFor(5, TimeUnit.SECONDS) && check.exitValue() == 0;
        } catch (Exception ignored) {
        }
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvail, "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvail, "Node.js が利用できないため skip します");
        }

        String html = printHtml();
        int scriptStart = html.lastIndexOf("<script th:inline=\"javascript\">");
        int codeStart = html.indexOf('\n', scriptStart) + 1;
        int codeEnd = html.indexOf("</script>", codeStart);
        String code = html.substring(codeStart, codeEnd);

        String harness = "global.window = { INVOICE_PRINT_LOCALE: '" + locale
                + "', INVOICE_PRINT_MESSAGES: " + messagesJs + " };\n"
                + "global.__el = {};\n"
                + "global.document = { addEventListener: () => {},"
                + " getElementById: () => global.__el };\n"
                + code + "\nrenderInvoice(" + dataJs + ");\n"
                + "console.log(global.__el.innerHTML);\n";

        Path tmp = Files.createTempFile("invoice-print-test", ".js");
        try {
            Files.writeString(tmp, harness, StandardCharsets.UTF_8);
            Process process = new ProcessBuilder("node", tmp.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), output);
            assertTrue(process.exitValue() == 0, output);
            return output;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
