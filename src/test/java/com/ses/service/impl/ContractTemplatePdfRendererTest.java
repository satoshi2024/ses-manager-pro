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
    void 数値文字参照はBMP外の文字もサロゲートペアで戻す() {
        // 絵文字 U+1F600・異体字 U+20BB7（𠮷）・異体字セレクタ U+E0100 は (char) 切り捨てで壊れない
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#128512;"))
                .isEqualTo("\uD83D\uDE00");
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#134071;野家"))
                .isEqualTo("\uD842\uDFB7野家");
        assertThat(ContractTemplatePdfRenderer.decodeEntities("葛&#917760;"))
                .isEqualTo("葛\uDB40\uDD00");
    }

    @Test
    void 数値文字参照は16進も戻す() {
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#x1F600;"))
                .isEqualTo("\uD83D\uDE00");
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#x20BB7;野家"))
                .isEqualTo("\uD842\uDFB7野家");
        // 大文字の X・BMP内の文字も同じ
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#X3042;&#x30A2;"))
                .isEqualTo("あア");
    }

    @Test
    void 範囲外の数値文字参照は落として周りを残し参照の形でないものはそのまま残す() {
        // 既存仕様: 0・U+10FFFF超・桁あふれは落とす（描画を止めない）
        assertThat(ContractTemplatePdfRenderer.decodeEntities(
                "a&#0;b&#1114112;c&#x110000;d&#99999999999999999999;e&#xFFFFFFFFFFFFFFFF;f"))
                .isEqualTo("abcdef");
        // 参照の形をしていないものは素通しする
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&#xZZ; &#; &#x; &unknown;"))
                .isEqualTo("&#xZZ; &#; &#x; &unknown;");
    }

    @Test
    void 基本の名前付き参照を戻し二重にはデコードしない() {
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&lt;a&gt;&nbsp;&quot;b&quot;&#39;c&apos;&amp;d"))
                .isEqualTo("<a> \"b\"'c'&d");
        assertThat(ContractTemplatePdfRenderer.decodeEntities("&amp;#128512;"))
                .isEqualTo("&#128512;");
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

    @Test
    void 用紙幅に連動して余白が縮む() {
        assertThat(ContractTemplatePdfRenderer.marginsFor("A4")).containsExactly(50f, 55f);
        assertThat(ContractTemplatePdfRenderer.marginsFor("B5")).containsExactly(42f, 48f);
        assertThat(ContractTemplatePdfRenderer.marginsFor("A5")).containsExactly(36f, 42f);
    }

    @Test
    void A5でも署名下線が折り返さず甲乙欄が揃う() throws Exception {
        ContractTemplatePdfRenderer.Signature signature = new ContractTemplatePdfRenderer.Signature(
                new ContractTemplatePdfRenderer.Party("株式会社顧客",
                        "東京都千代田区丸の内一丁目一番一号丸の内ビルディング五階", null, "顧客太郎"),
                new ContractTemplatePdfRenderer.Party("株式会社当社", "東京都新宿区2-2",
                        "代表取締役", "当社花子"),
                false, null);
        byte[] pdf = renderer().render("<p>本文</p>", "A5", "契約書", signature);
        assertThat(pagesOf(pdf)).isEqualTo(1);
        String text = textOf(pdf, 1);
        // 下線はセル下罫線方式のため "_" の文字列は出ない
        assertThat(text).doesNotContain("____");
        assertThat(text.split("記名・押印", -1)).hasSize(3);
        assertThat(text).contains("株式会社顧客").contains("株式会社当社");
    }

    @Test
    void 句読点と閉じ括弧が行頭に落ちない() throws Exception {
        // A4本文幅495pt・10pt全角で1行49文字。49文字目直後に句読点を置き、
        // 禁則が無ければ句読点が行頭に落ちる配置にする
        String html = "<p>" + "あ".repeat(49) + "。" + "い".repeat(49) + "、"
                + "う".repeat(48) + "（返還）" + "え".repeat(60) + "</p>";
        byte[] pdf = renderer().render(html, "A4", "契約書", null);
        String text = textOf(pdf, 1);
        assertThat(text).contains("。").contains("、").contains("（返還）");
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            assertThat(trimmed).doesNotStartWith("。").doesNotStartWith("、")
                    .doesNotStartWith("）");
        }
    }

    @Test
    void 署名ブロックは見出しと甲乙欄が同じページに残る() throws Exception {
        String html = "<p>" + "あ".repeat(49 * 42) + "</p>";
        ContractTemplatePdfRenderer.Signature signature = new ContractTemplatePdfRenderer.Signature(
                new ContractTemplatePdfRenderer.Party("株式会社顧客", "東京都港区1-1", null, "顧客太郎"),
                new ContractTemplatePdfRenderer.Party("株式会社当社", "東京都新宿区2-2", null, "当社花子"),
                false, null);
        byte[] pdf = renderer().render(html, "A4", "契約書", signature);
        int pages = pagesOf(pdf);
        boolean headingWithParties = false;
        for (int page = 1; page <= pages; page++) {
            String text = textOf(pdf, page);
            if (text.contains("署名欄")) {
                headingWithParties = text.contains("株式会社顧客")
                        && text.contains("株式会社当社") && text.contains("記名・押印");
            }
        }
        assertThat(headingWithParties).isTrue();
    }
}
