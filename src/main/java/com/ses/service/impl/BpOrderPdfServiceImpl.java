package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.dto.bporder.BpOrderSnapshot;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.service.DocumentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BP注文書PDF生成（#827）。発行時点snapshotだけから描く日本語固定の帳票で、
 * 共通レイアウト（{@link FormLayout}）を使う。顧客名・売単価・粗利は
 * snapshot に無いため、内容モデルにも現れない。
 *
 * <p>未定事項は該当項目の欄に「未定（理由。決定予定日までに決定し通知します）」と
 * 明示する。補充版（versionNo &gt; 1）は補充の明示を冒頭に出す。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BpOrderPdfServiceImpl {

    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<DocumentService> documentServiceProvider;

    /** 明細1行の内容モデル（番号・項目・内容）。 */
    public record Row(String no, String label, String value) {
    }

    /** 注文書PDFの内容モデル。描画前にテストで突き合わせられる。 */
    public record Model(FormLayout.Header header, String supplementText, List<Row> rows) {
    }

    public byte[] generate(BpOrderSnapshot snapshot) {
        Model model = buildModel(snapshot);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, snapshot.issuer());
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1]);

        BaseFont baseFont = pdfFontUtils.resolveCjkFont();
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            if (StringUtils.hasText(model.supplementText())) {
                document.add(new Paragraph(model.supplementText(), FormLayout.boldFont(baseFont)));
                document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            }
            document.add(new Paragraph("下記のとおり発注いたします。", FormLayout.normalFont(baseFont)));
            document.add(new Paragraph(" ", FormLayout.smallFont(baseFont)));
            document.add(buildItemsTable(model, baseFont));
            document.close();
            return baos.toByteArray();
        } catch (DocumentException e) {
            log.error("BP注文書PDF生成に失敗しました: orderNo={}", snapshot.orderNo(), e);
            throw BusinessException.of(500, "error.bpOrder.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（純粋関数）。 */
    public static Model buildModel(BpOrderSnapshot s) {
        // 宛名: 代表者がいれば会社名に御中を付けず代表者に様を付ける（AddresseeSnapshot規約）。
        AddresseeSnapshot addressee = new AddresseeSnapshot(
                s.bpCompanyName(), null, s.bpRepresentative(), null, s.bpAddress());
        FormLayout.Header header = new FormLayout.Header(
                "注 文 書", s.orderNo(), s.orderDate(), addressee, s.issuer(),
                null, "委託料（月額・税抜）", s.monthlyAmount(),
                null, null, false, null, Locale.JAPANESE);

        String supplementText = s.versionNo() != null && s.versionNo() > 1
                ? "補充の明示（第" + s.versionNo() + "版）: 本書は注文書 " + nz(s.orderNo())
                        + " の補充として、未定事項の決定内容等を明示するものです。"
                : null;

        List<Row> rows = new ArrayList<>();
        // 委託日は見出しの発行日と別に明示する。未定なら未定明示を出し、
        // 発行日（注文日）が委託日に見える状態にしない。
        rows.add(new Row("1", "委託日", contractDateText(s)));
        rows.add(new Row("2", "業務内容", valueOrUndecided(s, s.jobDescription(), "jobDescription")));
        rows.add(new Row("3", "作業者", nz(s.engineerName())));
        rows.add(new Row("4", "作業期間", periodText(s)));
        rows.add(new Row("5", "作業場所", valueOrUndecided(s, s.workLocation(), "workLocation")));
        rows.add(new Row("6", "委託料・精算", feeText(s)));
        rows.add(new Row("7", "検査完了期日", inspectionText(s)));
        rows.add(new Row("8", "支払期日", paymentText(s)));
        rows.add(new Row("9", "支払方法", paymentMethodText(s)));
        rows.add(new Row("10", "契約形態", contractTypeText(s)));
        rows.add(new Row("11", "備考・未定事項", remarksText(s)));
        return new Model(header, supplementText, rows);
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{1, 3, 7},
                new String[]{"No", "項目", "内容"},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        for (Row row : model.rows()) {
            table.addCell(FormLayout.centerCell(row.no(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.label(), FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(row.value(), FormLayout.normalFont(baseFont)));
        }
        return table;
    }

    // ---- 項目ごとの文組み立て ----

    private static String contractDateText(BpOrderSnapshot s) {
        if (s.contractDate() != null) {
            return FormFormats.date(s.contractDate(), Locale.JAPANESE);
        }
        return undecidedOrDash(s, "contractDate", "MISSING_CONTRACT_DATE");
    }

    private static String periodText(BpOrderSnapshot s) {
        if (s.startDate() == null) {
            return undecidedOrDash(s, "period", "MISSING_SERVICE_PERIOD");
        }
        String start = FormFormats.date(s.startDate(), Locale.JAPANESE);
        if (s.endDate() == null) {
            // 期間が未定事項なら終了日側も未定と明示する（「期間の定めなし」と
            // 備考の未定明示が矛盾しないように）。未定でなければ定めなし。
            BpOrderIssueRequest.UndecidedItem undecided =
                    findUndecided(s, "period", "MISSING_SERVICE_PERIOD");
            return undecided != null
                    ? start + " 〜 " + undecidedText(undecided)
                    : start + " 〜（期間の定めなし）";
        }
        return start + " 〜 " + FormFormats.date(s.endDate(), Locale.JAPANESE);
    }

    private static String feeText(BpOrderSnapshot s) {
        if (s.monthlyAmount() == null) {
            return undecidedOrDash(s, "costPrice", "MISSING_REMUNERATION");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("月額 ").append(FormFormats.yen(s.monthlyAmount(), Locale.JAPANESE)).append("（税抜）");
        if (s.settlementMin() != null && s.settlementMax() != null) {
            sb.append("\n精算幅 ").append(FormFormats.hours(s.settlementMin()))
                    .append(" 〜 ").append(FormFormats.hours(s.settlementMax()));
            if (s.overUnitPrice() != null) {
                sb.append("\n超過単価 ").append(FormFormats.yen(s.overUnitPrice(), Locale.JAPANESE)).append("/h");
            }
            if (s.underUnitPrice() != null) {
                sb.append("\n控除単価 ").append(FormFormats.yen(s.underUnitPrice(), Locale.JAPANESE)).append("/h");
            }
        } else {
            sb.append("\n精算幅の定めなし（固定額）");
        }
        if (StringUtils.hasText(s.fractionRule())) {
            sb.append("\n端数処理: ").append(s.fractionRule().trim());
        }
        return sb.toString();
    }

    private static String inspectionText(BpOrderSnapshot s) {
        if (StringUtils.hasText(s.inspectionRuleText())) {
            return s.inspectionRuleText().trim();
        }
        if (s.inspectionDueDate() != null) {
            return FormFormats.date(s.inspectionDueDate(), Locale.JAPANESE);
        }
        return undecidedOrDash(s, "inspectionDueDate", "MISSING_INSPECTION_DUE_DATE");
    }

    private static String paymentText(BpOrderSnapshot s) {
        if (StringUtils.hasText(s.paymentRuleText())) {
            return s.paymentRuleText().trim();
        }
        return undecidedOrDash(s, "terms", "paymentDay", "paymentDueDate",
                "MISSING_TERMS", "VAGUE_PAYMENT_DAY", "MISSING_PAYMENT_DUE_DATE");
    }

    private static String paymentMethodText(BpOrderSnapshot s) {
        String method = StringUtils.hasText(s.paymentMethodText())
                ? s.paymentMethodText().trim()
                : undecidedOrDash(s, "paymentMethod", "MISSING_PAYMENT_METHOD");
        if (StringUtils.hasText(s.feeBearerText())) {
            return method + "\n" + s.feeBearerText().trim();
        }
        return method;
    }

    private static String contractTypeText(BpOrderSnapshot s) {
        String type = nz(s.contractType());
        if (StringUtils.hasText(s.basicContractText())) {
            return type.isEmpty() ? s.basicContractText().trim()
                    : type + "\n" + s.basicContractText().trim();
        }
        return type;
    }

    private static String remarksText(BpOrderSnapshot s) {
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(s.remarks())) {
            parts.add(s.remarks().trim());
        }
        if (s.undecidedItems() != null) {
            for (BpOrderIssueRequest.UndecidedItem item : s.undecidedItems()) {
                if (item != null && StringUtils.hasText(item.getField())) {
                    // 内部キー（inspectionDueDate等）は交付書面に印字せず、
                    // 画面と同じ表示名（bpOrder.undecided.field.*）で出す。
                    parts.add("未定事項（" + undecidedFieldLabel(item.getField().trim())
                            + "）: " + undecidedText(item));
                }
            }
        }
        return String.join("\n", parts);
    }

    /**
     * 未定事項の表示名。画面の bpOrder.undecided.field.* と同値
     * （本帳票は日本語固定のため messages.properties の値を写す）。
     * 許可リスト外の旧snapshot値は内部キーを出さず「その他」とする。
     */
    private static String undecidedFieldLabel(String field) {
        return switch (field) {
            case "contractDate" -> "委託日";
            case "period" -> "役務の提供期間";
            case "jobDescription" -> "役務内容";
            case "workLocation" -> "提供場所";
            case "inspectionDueDate" -> "検査完了期日";
            case "paymentMethod" -> "支払方法";
            case "costPrice" -> "委託料（月額）";
            case "paymentDay" -> "支払日";
            case "terms" -> "支払条件";
            case "paymentDueDate" -> "支払期日";
            default -> "その他";
        };
    }

    // ---- 未定事項 ----

    /** 値があれば値、無ければ対応する未定事項の明示、どちらも無ければ空。 */
    private static String valueOrUndecided(BpOrderSnapshot s, String value, String... fields) {
        if (StringUtils.hasText(value)) {
            return value.trim();
        }
        String undecided = undecidedOrDash(s, fields);
        return "-".equals(undecided) ? "" : undecided;
    }

    private static String undecidedOrDash(BpOrderSnapshot s, String... fields) {
        BpOrderIssueRequest.UndecidedItem item = findUndecided(s, fields);
        return item == null ? "-" : undecidedText(item);
    }

    private static BpOrderIssueRequest.UndecidedItem findUndecided(BpOrderSnapshot s, String... fields) {
        if (s.undecidedItems() == null) {
            return null;
        }
        for (BpOrderIssueRequest.UndecidedItem item : s.undecidedItems()) {
            if (item == null || !StringUtils.hasText(item.getField())) {
                continue;
            }
            for (String field : fields) {
                if (field.equals(item.getField().trim())) {
                    return item;
                }
            }
        }
        return null;
    }

    /** 未定の明示文: 未定（理由。決定予定日までに決定し通知します）。 */
    static String undecidedText(BpOrderIssueRequest.UndecidedItem item) {
        String reason = StringUtils.hasText(item.getReason()) ? item.getReason().trim() : "";
        String decideBy = item.getDecideBy() == null
                ? "" : FormFormats.date(item.getDecideBy(), Locale.JAPANESE);
        StringBuilder sb = new StringBuilder("未定（");
        if (!reason.isEmpty()) {
            sb.append(reason);
            if (!reason.endsWith("。")) {
                sb.append("。");
            }
        }
        if (!decideBy.isEmpty()) {
            sb.append(decideBy).append("までに決定し通知します");
        }
        return sb.append("）").toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }
}
