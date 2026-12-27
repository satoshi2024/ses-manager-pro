package com.ses.service.dispatch;

import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PdfFontUtils;
import com.ses.entity.DispatchMarginSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * マージン率等の情報提供の出力（#1027）。
 * 会社のサイトに貼るHTMLの断片・PDF・CSVを出す。公開ページは作らない。
 * 個人名・派遣先の名前・1人ずつの賃金は入れない。
 * 項目名は日本語の法令の言い方を正とし、出力の言語は日本語に固定する。
 */
@Service
@RequiredArgsConstructor
public class DispatchMarginExportService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy年M月d日");

    private final PdfFontUtils pdfFontUtils;

    /**
     * 出力の行（項目名と値）。HTML・PDF・CSVで共用する。
     * placeholder は空欄の代わりにプログラムが入れた「-」で、CSVの数式化防止の
     * 「'」を付けない（#1114）。入力された文字は placeholder にしない。
     */
    record Row(String label, String value, boolean placeholder) {
        Row(String label, String value) {
            this(label, value, false);
        }
    }

    List<Row> rows(DispatchMarginSnapshot snapshot) {
        List<Row> rows = new ArrayList<>();
        rows.add(new Row("派遣元事業所", snapshot.getOfficeName()));
        rows.add(new Row("対象事業年度",
                snapshot.getFiscalYear() + "年度（" + snapshot.getPeriodStartMonth()
                        + "〜" + snapshot.getPeriodEndMonth() + "）"));
        rows.add(new Row("派遣労働者の数",
                snapshot.getWorkerCount() + "人（" + snapshot.getWorkerCountAsOf().format(DATE_FORMAT)
                        + "現在）"));
        rows.add(new Row("派遣先の数", snapshot.getClientCount() + "件"));
        boolean noResult = Integer.valueOf(1).equals(snapshot.getNoResultFlag());
        String taxLabel = Integer.valueOf(1).equals(snapshot.getFeeTaxIncludedFlag()) ? "税込み" : "税抜き";
        rows.add(amountRow("派遣料金の平均額（1人1日8時間換算・" + taxLabel + "）",
                noResult, snapshot.getFeeAverage()));
        rows.add(amountRow("派遣労働者の賃金の平均額（1人1日8時間換算）",
                noResult, snapshot.getWageAverage()));
        rows.add(new Row("マージン率",
                noResult ? "実績なし" : snapshot.getMarginRate().toPlainString() + "%"));
        if (Integer.valueOf(1).equals(snapshot.getAgreementFlag())) {
            rows.add(new Row("労使協定の締結の有無", "有"));
            rows.add(textRow("労使協定の対象の範囲", snapshot.getAgreementScope()));
            rows.add(snapshot.getAgreementValidTo() == null
                    ? new Row("労使協定の有効期間の末日", "-", true)
                    : new Row("労使協定の有効期間の末日",
                            snapshot.getAgreementValidTo().format(DATE_FORMAT)));
        } else {
            rows.add(new Row("労使協定の締結の有無", "無"));
        }
        rows.add(textRow("教育訓練の内容", snapshot.getTrainingContent()));
        rows.add(textRow("キャリアコンサルティングの相談窓口", snapshot.getConsultationContact()));
        rows.add(textRow("その他参考になる事項", snapshot.getOtherNote()));
        return rows;
    }

    /** 会社のサイトに貼るHTMLの断片。入力した文字はすべてエスケープする。 */
    public String htmlFragment(DispatchMarginSnapshot snapshot) {
        StringBuilder html = new StringBuilder();
        html.append("<table class=\"dispatch-margin-information\">\n");
        html.append("  <caption>マージン率等の情報提供</caption>\n");
        for (Row row : rows(snapshot)) {
            html.append("  <tr><th>").append(escapeHtml(row.label())).append("</th><td>")
                    .append(escapeHtml(row.value()).replace("\n", "<br>"))
                    .append("</td></tr>\n");
        }
        html.append("</table>\n");
        return html.toString();
    }

    /** CSV（項目名と値の2列）。 */
    public byte[] csv(DispatchMarginSnapshot snapshot) {
        StringBuilder csv = new StringBuilder();
        csv.append("項目,内容\n");
        for (Row row : rows(snapshot)) {
            csv.append(escapeCsv(row.label(), false)).append(',')
                    .append(escapeCsv(row.value(), row.placeholder())).append('\n');
        }
        // Excelで開いても文字化けしないようBOMを付ける。
        byte[] body = csv.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] result = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, result, 0, bom.length);
        System.arraycopy(body, 0, result, bom.length, body.length);
        return result;
    }

    /** PDF。 */
    public byte[] pdf(DispatchMarginSnapshot snapshot) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document document = new Document(PageSize.A4, 48, 48, 48, 48);
            PdfWriter.getInstance(document, out);
            document.open();
            Font titleFont = new Font(pdfFontUtils.resolveCjkFont(), 16, Font.BOLD);
            Font font = new Font(pdfFontUtils.resolveCjkFont(), 11, Font.NORMAL);
            document.add(new Paragraph("マージン率等の情報提供", titleFont));
            document.add(new Paragraph(" ", font));
            PdfPTable table = new PdfPTable(new float[]{2f, 3f});
            table.setWidthPercentage(100);
            for (Row row : rows(snapshot)) {
                table.addCell(PdfFontUtils.paragraph(row.label(), font));
                table.addCell(PdfFontUtils.paragraph(row.value(), font));
            }
            document.add(table);
            document.close();
            return out.toByteArray();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("PDFの作成に失敗しました");
        }
    }

    static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private String escapeCsv(String value, boolean placeholder) {
        String text = value == null ? "" : value;
        // 表計算ソフトで数式として動かないようにする。ただし空欄の代わりに
        // プログラムが入れた「-」には付けない（公開資料に「'-」と出るため。#1114）。
        if (!placeholder && !text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    /** 金額の行。実績なし・金額なしはプログラムの表示なので placeholder にする。 */
    private Row amountRow(String label, boolean noResult, Long amount) {
        if (noResult) {
            return new Row(label, "実績なし", true);
        }
        if (amount == null) {
            return new Row(label, "-", true);
        }
        return new Row(label,
                NumberFormat.getNumberInstance(Locale.JAPAN).format(amount) + "円");
    }

    /** 入力文の行。空欄のときだけプログラムの「-」を placeholder として出す。 */
    private Row textRow(String label, String value) {
        return StringUtils.hasText(value)
                ? new Row(label, value.trim())
                : new Row(label, "-", true);
    }
}
