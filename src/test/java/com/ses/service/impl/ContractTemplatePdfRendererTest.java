package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.util.PdfFontUtils;
import com.ses.config.PdfProperties;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約書テンプレートHTMLの許可タグ保持・フッタ・署名欄の検証（#829）。 */
class ContractTemplatePdfRendererTest {

    private ContractTemplatePdfRenderer renderer() {
        PdfFontUtils fontUtils = new PdfFontUtils(new PdfProperties());
        return new ContractTemplatePdfRenderer(fontUtils.resolveCjkFont(), "C-202612-0001",
                ContractTemplatePdfRenderer.SignatureLabels.japanese());
    }

    private static String textOf(byte[] pdf, int page) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return new PdfTextExtractor(reader).getTextFromPage(page);
        } finally {
            reader.close();
        }
    }

    private static int pagesOf(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return reader.getNumberOfPages();
        } finally {
            reader.close();
        }
    }

    @Test
    void 見出しと表と箇条書きがPDFに残る() throws Exception {
        String html = "<h1>個別契約書</h1>"
                + "<h2>第1条（目的）</h2><p>本契約の<b>目的</b>を定める。</p>"
                + "<table><tr><th>項目</th><th>内容</th></tr>"
                + "<tr><td>作業場所</td><td>東京都港区</td></tr></table>"
                + "<ul><li>秘密保持</li><li>損害賠償</li></ul>"
                + "<ol><li>第一</li><li>第二</li></ol>";
        byte[] pdf = renderer().render(html, "A4", "個別契約書", null);
        String text = textOf(pdf, 1);
        assertThat(text).contains("個別契約書").contains("第1条（目的）").contains("目的")
                .contains("項目").contains("作業場所").contains("東京都港区")
                .contains("秘密保持").contains("損害賠償").contains("第一").contains("第二");
    }

    @Test
    void フッタに契約番号とページ番号が出る() throws Exception {
        String html = "<p>1ページ目</p><div class=\"page-break\"></div><p>2ページ目</p>";
        byte[] pdf = renderer().render(html, "A4", "契約書", null);
        assertThat(pagesOf(pdf)).isEqualTo(2);
        assertThat(textOf(pdf, 1)).contains("C-202612-0001").contains("1 / 2");
        assertThat(textOf(pdf, 2)).contains("C-202612-0001").contains("2 / 2");
    }

    @Test
    void 署名欄に甲乙が出て電子署名時は締結日も出る() throws Exception {
        ContractTemplatePdfRenderer.Signature signature = new ContractTemplatePdfRenderer.Signature(
                new ContractTemplatePdfRenderer.Party("株式会社顧客", "東京都港区1-1", null, "顧客太郎"),
                new ContractTemplatePdfRenderer.Party("株式会社当社", "東京都新宿区2-2", "代表取締役", "当社花子"),
                true, LocalDate.of(2026, 12, 20));
        byte[] pdf = renderer().render("<p>本文</p>", "A4", "契約書", signature);
        String text = textOf(pdf, 1);
        assertThat(text).contains("署名欄").contains("甲").contains("乙")
                .contains("株式会社顧客").contains("株式会社当社")
                .contains("電子署名により締結").contains("2026年12月20日");
    }

    @Test
    void 下書き署名欄には記名押印欄が出る() throws Exception {
        ContractTemplatePdfRenderer.Signature signature = new ContractTemplatePdfRenderer.Signature(
                new ContractTemplatePdfRenderer.Party("株式会社顧客", null, null, null),
                new ContractTemplatePdfRenderer.Party("株式会社当社", null, null, null),
                false, null);
        byte[] pdf = renderer().render("<p>本文</p>", "A4", "契約書", signature);
        assertThat(textOf(pdf, 1)).contains("記名・押印").doesNotContain("電子署名により締結");
    }
}
