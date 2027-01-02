package com.ses.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.InvoiceItem;
import com.ses.service.InvoicePdfService;
import com.ses.service.IssuerProfileService;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 請求書PDF生成（#823 共通レイアウト＋#824 インボイス記載事項）。
 * 発行者は issuer snapshot 優先・無ければ {@link IssuerProfileService#resolveForDocument}、
 * 宛名は請求先担当者 snapshot 優先。明細は line_type を持つ新形式（基本／超過／控除／立替等）と
 * 既存請求書の旧形式（摘要・金額）の両方を描く。旧形式は再計算しない。
 * 原価・支払額・BP名は内容モデルに一切入れない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvoicePdfServiceImpl implements InvoicePdfService {

    private final SystemConfigService systemConfigService;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<FormIssueHistoryService> formIssueHistoryProvider;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 帳票ラベル（i18n解決済み）。キーが無い間はロケール既定文言を使う。 */
    public record Labels(String title, String returnTitle, String amountLabel, String returnAmountLabel, String dueLabel,
                         String intro, String returnIntro, String bankLabel, String remarksLabel,
                         String colNo, String colItem, String colQuantity, String colUnit,
                         String colUnitPrice, String colAmount, String colTax,
                         String colDescription, String totalLabel,
                         String originalInvoiceNoLabel, String originalTransactionDateLabel,
                         String settlementRangeLabel, String actualHoursLabel,
                         String taxableLabel, String taxLabel, String exemptLabel, String nonTaxableLabel,
                         String reducedLabel,
                         String projectLabel, String periodLabel,
                         String upperLimitLabel, String lowerLimitLabel,
                         String unitLotLabel) {

        /** 追加ラベルを持たない旧シグネチャ（既定値で補う）。 */
        public Labels(String title, String returnTitle, String amountLabel, String returnAmountLabel,
                      String dueLabel, String intro, String returnIntro, String bankLabel,
                      String remarksLabel, String colNo, String colItem, String colQuantity,
                      String colUnit, String colUnitPrice, String colAmount, String colTax,
                      String colDescription, String totalLabel,
                      String originalInvoiceNoLabel, String originalTransactionDateLabel) {
            this(title, returnTitle, amountLabel, returnAmountLabel, dueLabel, intro, returnIntro,
                    bankLabel, remarksLabel, colNo, colItem, colQuantity, colUnit, colUnitPrice,
                    colAmount, colTax, colDescription, totalLabel, originalInvoiceNoLabel,
                    originalTransactionDateLabel,
                    "精算幅", "実績", "対象 小計", "消費税", "対象外", "非課税", "軽減",
                    "案件", "期間", "上限", "下限", "式");
        }
        static Labels defaults(Locale locale) {
            boolean en = locale != null && "en".equals(locale.getLanguage());
            return en
                    ? new Labels("Invoice", "Return Invoice", "Total Amount (incl. tax)", "Return Amount (incl. tax)", "Due Date:",
                            "Please remit payment as follows.", "We hereby return the following amount.",
                            "Bank Transfer: ", "Remarks: ",
                            "No", "Item / Description", "Qty", "Unit", "Unit Price", "Amount", "Tax",
                            "Description", "Total (incl. tax)",
                            "Original Invoice No.: ", "Original Transaction Date: ",
                            "Settlement range", "Actual", "taxable", "Tax", "Out of scope", "Non-taxable", "reduced",
                            "Project", "Period", "Upper limit", "Lower limit", "lot")
                    : new Labels("請求書", "返還請求書", "ご請求金額（税込）", "返還金額（税込）", "お支払期限:",
                            "下記のとおりご請求申し上げます。", "下記のとおり返還いたします。",
                            "振込先: ", "備考: ",
                            "No", "品目・内容", "数量", "単位", "単価", "金額", "税率",
                            "摘要", "合計（税込）",
                            "元請求書番号: ", "元取引年月日: ",
                            "精算幅", "実績", "対象 小計", "消費税", "対象外", "非課税", "軽減",
                            "案件", "期間", "上限", "下限", "式");
        }
    }

    /** 明細1行の内容モデル（書式適用済み文字列）。 */
    public record Row(String no, String content, String quantity, String unit,
                      String unitPrice, String amount, String taxLabel) {
    }

    /** 請求書PDFの内容モデル。描画前にテストで突き合わせられる。 */
    public record Model(FormLayout.Header header, Labels labels, boolean legacy,
                        List<Row> rows, List<String> totalLines, String bankLine, String remarks,
                        String originalInfo) {
    }

    @Override
    public byte[] generate(InvoiceDetailDto detail) {
        return generate(detail, Locale.JAPANESE);
    }

    @Override
    public byte[] generate(InvoiceDetailDto detail, Locale locale) {
        Locale targetLocale = FormLayout.normalizeLocale(locale);
        IssuerSnapshot issuer = resolveIssuer(detail);
        String tenantId = detail.getCustomer() == null ? null : detail.getCustomer().getTenantId();
        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        // 未送付は送付前の確認用プレビューであり発行ではないため数えない
        // （見積書の下書き・作業報告書の入力中／差戻しと同様。PR #961 中1）。
        // 返還請求書も未送付の間は同じ扱い。
        if (history == null || detail.getId() == null || "未送付".equals(detail.getStatus())) {
            return render(detail, targetLocale, issuer, null);
        }
        // 発行回数・初回発行日と担当者名snapshot（#858項目4・5）。
        // 生成成功後にだけ回数が残り、並行発行時は実数で描き直される。
        return history.issue(tenantId, FormIssueHistoryService.INVOICE, detail.getId(),
                issuer == null ? null : issuer.staffName(), null, null,
                state -> render(detail, targetLocale,
                        issuer == null ? null : issuer.withStaffName(state.staffName()), state));
    }

    @Override
    public void archiveSent(InvoiceDetailDto detail) {
        // render が文書台帳への登録まで行う。控えは日本語で残す。
        render(detail, Locale.JAPANESE, resolveIssuer(detail), null);
    }

    private byte[] render(InvoiceDetailDto detail, Locale locale, IssuerSnapshot issuer,
                          FormIssueHistoryService.IssueState issueState) {
        Labels labels = labels(locale);
        AddresseeSnapshot addressee = resolveAddressee(detail);
        String bankLine = resolveBankLine(detail, issuer);
        Model model = buildModel(detail, issuer, addressee, bankLine, labels, locale);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1])
                .withReissueDate(issueState == null ? null : issueState.reissueDate());

        BaseFont baseFont = pdfFontUtils.resolveCjkFont(locale);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            document.add(FormLayout.spacer(baseFont));
            boolean isReturn = "RETURN".equals(detail.getInvoiceType());
            document.add(FormLayout.paragraph(isReturn ? labels.returnIntro() : labels.intro(),
                    FormLayout.normalFont(baseFont)));
            if (StringUtils.hasText(model.originalInfo())) {
                document.add(FormLayout.paragraph(model.originalInfo(), FormLayout.normalFont(baseFont)));
            }
            document.add(FormLayout.spacer(baseFont));
            document.add(buildItemsTable(model, baseFont));
            document.add(FormLayout.spacer(baseFont));
            // 合計・振込先・備考は改ページで分断させない（#873）
            List<com.lowagie.text.Element> closing = new ArrayList<>();
            for (String line : model.totalLines()) {
                Paragraph p = FormLayout.paragraph(line,
                        line.startsWith(labels.totalLabel())
                                ? FormLayout.boldFont(baseFont) : FormLayout.normalFont(baseFont));
                p.setAlignment(Element.ALIGN_RIGHT);
                closing.add(p);
            }
            if (StringUtils.hasText(model.bankLine())) {
                closing.add(FormLayout.spacer(baseFont));
                closing.add(FormLayout.paragraph(
                        FormLayout.labelled(labels.bankLabel(), model.bankLine()),
                        FormLayout.normalFont(baseFont)));
            }
            if (StringUtils.hasText(model.remarks())) {
                closing.add(FormLayout.paragraph(
                        FormLayout.labelled(labels.remarksLabel(), model.remarks()),
                        FormLayout.normalFont(baseFont)));
            }
            document.add(FormLayout.keepTogether(closing));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            registerInvoiceToLedger(detail, pdfBytes);
            return pdfBytes;
        } catch (DocumentException e) {
            log.error("請求書PDF生成に失敗しました: invoiceNo={}", detail.getInvoiceNo(), e);
            throw BusinessException.of("error.invoice.pdfGenerateFailed");
        }
    }

    /** 内容モデル組み立て（DB・設定に触れない純粋関数）。 */
    public static Model buildModel(InvoiceDetailDto detail, IssuerSnapshot issuer,
                                   AddresseeSnapshot addressee, String bankLine,
                                   Labels labels, Locale locale) {
        // 直接呼び出しでも未対応言語は日本語へ寄せ、税行等の日本語併記を重ねない（#1252）
        locale = FormLayout.normalizeLocale(locale);
        boolean isReturn = "RETURN".equals(detail.getInvoiceType());
        String subject = StringUtils.hasText(detail.getSubject())
                ? localizeSubject(detail.getSubject(), locale)
                : defaultSubject(detail.getBillingMonth(), locale, detail.getItems());
        FormLayout.Header header = new FormLayout.Header(
                isReturn ? labels.returnTitle() : labels.title(),
                detail.getInvoiceNo(), detail.getIssuedDate(), addressee, issuer,
                subject, isReturn ? labels.returnAmountLabel() : labels.amountLabel(), detail.getTotal(),
                isReturn ? null : labels.dueLabel(), isReturn ? null : detail.getDueDate(),
                false, null, locale);

        List<InvoiceItem> items = detail.getItems() == null ? List.of() : detail.getItems();
        boolean legacy = items.stream().noneMatch(i -> StringUtils.hasText(i.getLineType()));
        List<Row> rows = new ArrayList<>();
        if (legacy) {
            for (InvoiceItem item : items) {
                rows.add(new Row("", localizeItemName(nz(item.getDescription()), locale), "", "", "",
                        FormFormats.yenPlain(item.getAmount()), ""));
            }
        } else {
            List<InvoiceItem> sorted = new ArrayList<>(items);
            sorted.sort(Comparator.comparing(i -> i.getLineNo() == null ? Integer.MAX_VALUE : i.getLineNo()));
            int no = 1;
            for (InvoiceItem item : sorted) {
                rows.add(new Row(String.valueOf(no++), contentOf(item, labels, locale),
                        FormFormats.quantity(item.getQuantity()),
                        localizeUnit(item.getUnit(), labels, locale),
                        item.getUnitPrice() == null ? "" : FormFormats.yenPlain(item.getUnitPrice()),
                        FormFormats.yenPlain(item.getAmount()),
                        taxLabel(item.getTaxCategory(), detail.getTaxRatePercent(), labels, locale)));
            }
        }

        String remarks = joinRemarks(issuer == null ? null : issuer.defaultRemarks(), detail.getRemarks());
        // 返還請求書は元請求書番号・元取引年月日を印字する（適格返還請求書の記載事項。#824）。
        String originalInfo = null;
        if (isReturn && (StringUtils.hasText(detail.getOriginalInvoiceNo())
                || detail.getOriginalTransactionDate() != null)) {
            List<String> parts = new ArrayList<>();
            if (StringUtils.hasText(detail.getOriginalInvoiceNo())) {
                parts.add(labels.originalInvoiceNoLabel() + detail.getOriginalInvoiceNo());
            }
            if (detail.getOriginalTransactionDate() != null) {
                parts.add(labels.originalTransactionDateLabel()
                        + FormFormats.date(detail.getOriginalTransactionDate(), locale));
            }
            originalInfo = String.join("　", parts);
        }
        // 返還請求書に振込先は出さない（返還先口座の案内ではないため）。
        return new Model(header, labels, legacy, rows, totalLines(detail, labels, locale),
                isReturn ? null : bankLine, remarks, originalInfo);
    }

    /**
     * 明細内容。#863: 旧データは item_name / detail_text に要員名・期間・実績が
     * 埋め込まれたまま専用列にも値を持つため、埋込み済みの要素は専用列から
     * 再描画しない（各要素1回だけ）。新規データは専用列だけから描く。
     */
    private static String contentOf(InvoiceItem item, Labels labels, Locale locale) {
        StringBuilder sb = new StringBuilder();
        String name = StringUtils.hasText(item.getItemName()) ? item.getItemName().trim() : nz(item.getDescription());
        String display = StringUtils.hasText(item.getEngineerDisplayName())
                ? item.getEngineerDisplayName().trim() : null;
        if (display != null) {
            // 旧データの「品目名 要員名 様」埋込みを剥がし、下で1回だけ付け直す。
            for (String suffix : List.of(" " + display + " 様", "　" + display + " 様",
                    " " + display, "　" + display)) {
                if (name.endsWith(suffix)) {
                    name = name.substring(0, name.length() - suffix.length()).trim();
                    break;
                }
            }
        }
        sb.append(localizeItemName(name, locale));
        if (display != null) {
            sb.append(" ").append(display);
            if (locale == null || "ja".equals(locale.getLanguage())) {
                sb.append(" 様");
            }
        }
        String detail = StringUtils.hasText(item.getDetailText()) ? item.getDetailText().trim() : "";
        if (!detail.isEmpty()) {
            sb.append("\n").append(localizeDetail(detail, labels, locale));
        }
        List<String> meta = new ArrayList<>();
        // detail_text に旧形式で期間が埋込み済みなら専用列の期間は出さない。
        if ((item.getWorkPeriodFrom() != null || item.getWorkPeriodTo() != null)
                && !hasEmbeddedPeriod(detail)) {
            meta.add(FormFormats.date(item.getWorkPeriodFrom(), locale)
                    + "〜" + FormFormats.date(item.getWorkPeriodTo(), locale));
        }
        boolean hasRange = item.getSettlementMin() != null || item.getSettlementMax() != null;
        String range = hasRange
                ? labels.settlementRangeLabel() + " " + FormFormats.quantity(item.getSettlementMin())
                        + "h〜" + FormFormats.quantity(item.getSettlementMax()) + "h"
                : null;
        if (item.getActualHours() != null && !hasEmbeddedActual(detail)) {
            String hours = labels.actualHoursLabel() + " " + FormFormats.hours(item.getActualHours());
            if (range != null && !hasEmbeddedRange(detail)) {
                hours += "（" + range + "）";
            }
            meta.add(hours);
        } else if (range != null && !hasEmbeddedRange(detail)) {
            // 超過／控除行の detail（実績−上限 等）に精算幅が無い場合は幅だけ補う。
            meta.add(range);
        }
        if (!meta.isEmpty()) {
            sb.append("\n").append(String.join(" / ", meta));
        }
        return sb.toString();
    }

    // #863旧形式の埋込み判定。部分一致だと新規detail「案件: {案件名}」に
    // 「期間」「実績」「精算幅」を含む案件名で専用列が消えるため、旧生成形式
    // （InvoiceServiceImpl 旧 workDetailText／超過・控除行）の書式に厳密に合わせる。
    // 同じ判定が invoice/print.html と invoice.js にもある（正規表現を揃えること）。
    private static final java.util.regex.Pattern EMBEDDED_PERIOD =
            java.util.regex.Pattern.compile("(^| / )期間 \\d{4}/\\d{1,2}/\\d{1,2}〜");
    private static final java.util.regex.Pattern EMBEDDED_ACTUAL =
            java.util.regex.Pattern.compile(
                    "(^| / )実績 \\d+(\\.\\d+)?h(（| − 上限 |$)"
                            + "|^下限 \\d+(\\.\\d+)?h − 実績 \\d+(\\.\\d+)?h$");
    private static final java.util.regex.Pattern EMBEDDED_RANGE =
            java.util.regex.Pattern.compile("（精算幅 \\d+(\\.\\d+)?h〜\\d+(\\.\\d+)?h）");

    static boolean hasEmbeddedPeriod(String detail) {
        return detail != null && EMBEDDED_PERIOD.matcher(detail).find();
    }

    static boolean hasEmbeddedActual(String detail) {
        return detail != null && EMBEDDED_ACTUAL.matcher(detail).find();
    }

    static boolean hasEmbeddedRange(String detail) {
        return detail != null && EMBEDDED_RANGE.matcher(detail).find();
    }

    /** 法定文言の日本語併記。ラベル自体がその日本語を含む場合は重ねない（#1252）。 */
    private static String japaneseSuffix(String label, String japanese) {
        return label != null && label.contains(japanese) ? "" : "（" + japanese + "）";
    }

    /**
     * 定型文言を変換してよい言語か（#1252）。対応は en/zh/ko のみで、ja と
     * 未対応言語（fr 等）は日本語の原文をそのまま出す。buildModel は
     * normalizeLocale 済みだが、直接呼び出しでも中途半端に変換しない。
     */
    private static boolean isLocalizable(Locale locale) {
        return locale != null && switch (locale.getLanguage()) {
            case "en", "zh", "ko" -> true;
            default -> false;
        };
    }

    /**
     * システム生成の明細補足（detail_text）の定型部分だけをロケール表示へ変換する（#1252）。
     * 対象は「案件: {案件名}」「実績 {h} − 上限 {h}」「下限 {h} − 実績 {h}」と
     * 旧形式埋込みの「期間 {日付}〜」「実績 {h}（精算幅 …）」で、案件名等の
     * 自由入力部分は原文のまま。数値が続く書式に厳密に合わせ、手入力の
     * 文章中の「実績」等は変換しない。
     */
    static String localizeDetail(String detail, Labels labels, Locale locale) {
        if (detail == null || !isLocalizable(locale)) {
            return detail;
        }
        String result = detail;
        if (result.startsWith("案件: ")) {
            result = labels.projectLabel() + FormFormats.labelSeparator(locale)
                    + result.substring("案件: ".length());
        }
        result = replaceDetailWord(result, "(^| / )期間 (?=\\d{4}/)", labels.periodLabel());
        result = replaceDetailWord(result, "(^| / )実績 (?=\\d)", labels.actualHoursLabel());
        result = replaceDetailWord(result, " − 実績 (?=\\d)", " − " + labels.actualHoursLabel());
        result = replaceDetailWord(result, "^下限 (?=\\d)", labels.lowerLimitLabel());
        result = replaceDetailWord(result, " − 上限 (?=\\d)", " − " + labels.upperLimitLabel());
        result = replaceDetailWord(result, "（精算幅 (?=\\d)", labels.settlementRangeLabel());
        return result;
    }

    /**
     * detail 定型語の置換。置換先ラベル中の $ や \ を正規表現として解釈させない。
     * マッチに含まれる接頭辞（区切り「 / 」・開き括弧「（」）は落とさず保持する
     * （旧形式「実績 {h}（精算幅 …）」で括弧が消えないように。#1252）。
     */
    private static String replaceDetailWord(String text, String regex, String label) {
        return java.util.regex.Pattern.compile(regex).matcher(text)
                .replaceAll(m -> java.util.regex.Matcher.quoteReplacement(
                        m.group().startsWith(" / ") ? " / " + label + " "
                                : m.group().startsWith("（") ? "（" + label + " "
                                : m.group().endsWith(" ") ? label + " " : label));
    }

    /**
     * 単位のロケール表示（#1252）。システム・手入力既定の「式」だけを変換し、
     * 「h」や手入力の単位は原文のまま。
     */
    static String localizeUnit(String unit, Labels labels, Locale locale) {
        if (unit == null) {
            return "";
        }
        if (!isLocalizable(locale)) {
            return unit;
        }
        return "式".equals(unit.trim()) ? labels.unitLotLabel() : unit;
    }

    private static String taxLabel(String taxCategory, String taxRatePercent, Labels labels,
                                   Locale locale) {
        if (taxCategory == null || taxCategory.isBlank() || "10".equals(taxCategory)) {
            return (StringUtils.hasText(taxRatePercent) ? taxRatePercent : "10") + "%";
        }
        boolean ja = locale == null || "ja".equals(locale.getLanguage());
        return switch (taxCategory) {
            // 軽減税率・対象外は法定記載事項のため非日本語でも日本語を併記する（#858項目9）。
            // ラベル自体が日本語（未対応言語のフォールバック等）なら重ねない（#1252）。
            case "8R", "8" -> ja ? "8%（" + labels.reducedLabel() + "）"
                    : "8% (" + labels.reducedLabel() + ")"
                            + japaneseSuffix(labels.reducedLabel(), "軽減");
            case "EXEMPT" -> ja ? labels.exemptLabel()
                    : labels.exemptLabel() + japaneseSuffix(labels.exemptLabel(), "対象外");
            // #1682: 非課税は対象外（不課税）と分けて印字する。
            case "NONTAX" -> ja ? labels.nonTaxableLabel()
                    : labels.nonTaxableLabel() + japaneseSuffix(labels.nonTaxableLabel(), "非課税");
            default -> taxCategory;
        };
    }

    private static List<String> totalLines(InvoiceDetailDto detail, Labels labels, Locale locale) {
        List<String> lines = new ArrayList<>();
        boolean ja = locale == null || "ja".equals(locale.getLanguage());
        // 区切りコロンはロケール書式（zh/ko は全角。ASCII のままだと描画が □ になる）
        String sep = FormFormats.labelSeparator(locale);
        boolean hasSummary = detail.getTaxable10() != null || detail.getTaxable8() != null
                || detail.getExemptAmount() != null;
        if (hasSummary) {
            if (detail.getTaxable10() != null && detail.getTaxable10().signum() != 0) {
                lines.add("10%" + (ja ? "" : " ") + labels.taxableLabel() + sep
                        + FormFormats.yen(detail.getTaxable10(), locale)
                        + "  " + labels.taxLabel()
                        + (ja ? sep : japaneseSuffix(labels.taxLabel(), "消費税") + sep)
                        + FormFormats.yen(detail.getTax10(), locale));
            }
            if (detail.getTaxable8() != null && detail.getTaxable8().signum() != 0) {
                lines.add("8%" + (ja ? "" : " ") + labels.taxableLabel() + sep
                        + FormFormats.yen(detail.getTaxable8(), locale)
                        + "  " + labels.taxLabel()
                        + (ja ? sep : japaneseSuffix(labels.taxLabel(), "消費税") + sep)
                        + FormFormats.yen(detail.getTax8(), locale));
            }
            // #1682: 内訳がある場合は対象外（不課税）と非課税を分けて出す。
            // 内訳が無い旧データは従来どおり exempt_amount を一括表示する。
            if (detail.getOutOfScopeAmount() != null || detail.getNonTaxableAmount() != null) {
                if (detail.getOutOfScopeAmount() != null && detail.getOutOfScopeAmount().signum() != 0) {
                    lines.add(labels.exemptLabel()
                            + (ja ? sep : japaneseSuffix(labels.exemptLabel(), "対象外") + sep)
                            + FormFormats.yen(detail.getOutOfScopeAmount(), locale));
                }
                if (detail.getNonTaxableAmount() != null && detail.getNonTaxableAmount().signum() != 0) {
                    lines.add(labels.nonTaxableLabel()
                            + (ja ? sep : japaneseSuffix(labels.nonTaxableLabel(), "非課税") + sep)
                            + FormFormats.yen(detail.getNonTaxableAmount(), locale));
                }
            } else if (detail.getExemptAmount() != null && detail.getExemptAmount().signum() != 0) {
                lines.add(labels.exemptLabel()
                        + (ja ? sep : japaneseSuffix(labels.exemptLabel(), "対象外") + sep)
                        + FormFormats.yen(detail.getExemptAmount(), locale));
            }
        } else {
            String taxPct = StringUtils.hasText(detail.getTaxRatePercent()) ? detail.getTaxRatePercent() : "10";
            lines.add(taxPct + "%" + (ja ? "" : " ") + labels.taxableLabel() + sep
                    + FormFormats.yen(detail.getSubtotal(), locale));
            lines.add(labels.taxLabel()
                    + (ja ? "(" : japaneseSuffix(labels.taxLabel(), "消費税") + "(")
                    + taxPct + "%)" + sep
                    + FormFormats.yen(detail.getTax(), locale));
        }
        lines.add(labels.totalLabel() + sep + FormFormats.yen(detail.getTotal(), locale));
        return lines;
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        Font normal = FormLayout.normalFont(baseFont);
        Font headerFont = FormLayout.headerFont(baseFont);
        Labels labels = model.labels();
        if (model.legacy()) {
            PdfPTable table = FormLayout.styledTable(new float[]{3, 1},
                    new String[]{labels.colDescription(), labels.colAmount()}, headerFont, normal);
            for (Row row : model.rows()) {
                table.addCell(FormLayout.textCell(row.content(), normal));
                table.addCell(FormLayout.rightCell(row.amount(), normal));
            }
            return table;
        }
        PdfPTable table = FormLayout.styledTable(new float[]{0.5f, 3.05f, 0.8f, 0.6f, 1.2f, 1.2f, 1.25f},
                new String[]{labels.colNo(), labels.colItem(), labels.colQuantity(), labels.colUnit(),
                        labels.colUnitPrice(), labels.colAmount(), labels.colTax()},
                headerFont, normal);
        for (Row row : model.rows()) {
            table.addCell(FormLayout.centerCell(row.no(), normal));
            table.addCell(FormLayout.textCell(row.content(), normal));
            table.addCell(FormLayout.rightCell(row.quantity(), normal));
            table.addCell(FormLayout.centerCell(row.unit(), normal));
            table.addCell(FormLayout.rightCell(row.unitPrice(), normal));
            table.addCell(FormLayout.rightCell(row.amount(), normal));
            table.addCell(FormLayout.centerCell(row.taxLabel(), normal));
        }
        return table;
    }

    // ---- snapshot / profile 解決 ----

    private IssuerSnapshot resolveIssuer(InvoiceDetailDto detail) {
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(
                    detail.getIssuerSnapshotJson(), detail.getLegalEntityId(), "INVOICE");
            if (resolved != null) {
                return resolved;
            }
        }
        // profile未整備時のフォールバック: detailの会社情報→システム設定（legacy）
        String name = firstText(detail.getCompanyName(),
                systemConfigService.getString("company.name", "SES Manager Pro"));
        String address = firstText(detail.getCompanyAddress(),
                systemConfigService.getString("company.address", ""));
        String registration = firstText(detail.getCompanyRegistrationNumber(),
                systemConfigService.getString("company.invoice-registration-number", ""));
        String bank = firstText(detail.getCompanyBankInfo(),
                systemConfigService.getString("company.bank-info", ""));
        return new IssuerSnapshot(detail.getLegalEntityId(), name, null, address, null,
                null, null, null, null, registration,
                null, null, null, null, null, bank, null, null, null, null);
    }

    private AddresseeSnapshot resolveAddressee(InvoiceDetailDto detail) {
        AddresseeSnapshot fromSnapshot = parseAddressee(detail.getBillingContactSnapshotJson());
        if (fromSnapshot != null && StringUtils.hasText(fromSnapshot.companyName())) {
            return fromSnapshot;
        }
        if (detail.getCustomer() != null) {
            return new AddresseeSnapshot(detail.getCustomer().getCompanyName(), null, null,
                    null, detail.getCustomer().getAddress());
        }
        return fromSnapshot;
    }

    private String resolveBankLine(InvoiceDetailDto detail, IssuerSnapshot issuer) {
        String fromSnapshot = parseBankLine(detail.getBankAccountSnapshotJson());
        if (StringUtils.hasText(fromSnapshot)) {
            return fromSnapshot;
        }
        if (issuer != null && StringUtils.hasText(issuer.bankLine())) {
            return issuer.bankLine();
        }
        // company.bank-info へ無条件に倒さない。複数法人で発行法人の口座が未登録のとき、
        // 他法人の振込先を印字しながら送付警告だけ出る食い違いになるため。
        // detail.companyBankInfo は snapshot／プロフィール解決結果由来の値だけを使う。
        return firstText(detail.getCompanyBankInfo(), "");
    }

    static AddresseeSnapshot parseAddressee(String json) {
        JsonNode node = parseJson(json);
        if (node == null) {
            return null;
        }
        return new AddresseeSnapshot(text(node, "companyName"), text(node, "department"),
                text(node, "contactName"), text(node, "postalCode"), text(node, "address"));
    }

    static String parseBankLine(String json) {
        JsonNode node = parseJson(json);
        if (node == null) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        List<String> parts = new ArrayList<>();
        for (String field : List.of("bankName", "branchName", "accountType", "accountNumber",
                "accountHolderKana")) {
            String v = text(node, field);
            if (StringUtils.hasText(v)) {
                parts.add(v.trim());
            }
        }
        if (!parts.isEmpty()) {
            return String.join(" ", parts);
        }
        return firstText(text(node, "bankInfoLegacy"), text(node, "bankLine"), text(node, "text"));
    }

    private static JsonNode parseJson(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    // ---- 文書台帳（検索3項目: 取引年月日・取引金額・取引先） ----

    private void registerInvoiceToLedger(InvoiceDetailDto detail, byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || detail == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        // 未送付のPDFは送付前の確認で、発行ではない。台帳へ入れると確定・10年保存になり、
        // 後で明細を直しても確認時の金額が控えとして残る（#1879。見積書の下書きと同じ扱い）。
        if ("未送付".equals(detail.getStatus())) {
            return;
        }
        try {
            LocalDate transactionDate = detail.getIssuedDate() != null
                    ? detail.getIssuedDate() : billingMonthEnd(detail.getBillingMonth());
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("INVOICE_OUT")
                    .title("請求書 PDF: " + nz(detail.getInvoiceNo()))
                    .documentNo(detail.getInvoiceNo())
                    .counterpartyType("CUSTOMER")
                    .counterpartyId(detail.getCustomerId())
                    .counterpartyNameSnapshot(detail.getCustomer() == null
                            ? null : detail.getCustomer().getCompanyName())
                    .legalEntityId(detail.getLegalEntityId())
                    .transactionDate(transactionDate)
                    .amount(detail.getTotal())
                    .direction("OUTGOING")
                    .originalName("invoice_" + nz(detail.getInvoiceNo()) + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("INVOICE:" + detail.getId())
                    // 以前の固定の識別子。送付の後に作られた版なら、内容が同じなのでそのまま使う。
                    .versionDiscriminator("inv-" + detail.getId())
                    .legacyVersionValidSince(detail.getSentAt())
                    .targetType("INVOICE")
                    .targetId(detail.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                com.ses.entity.Document doc = docService.registerGeneratedRevision(req, contentFingerprint(detail), is);
                // 発行済み請求書は下書きのまま残さず確定し、保存期限（取引日+10年）を付ける（#1470）。
                if (doc != null && doc.getId() != null) {
                    docService.confirmIfDraft(doc.getId());
                }
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 請求書PDFの法定文書台帳登録失敗: invoiceId={} error={}", detail.getId(), e.getMessage());
        }
    }

    /**
     * 請求書の内容の指紋。未送付へ戻して直し、送り直した時に、台帳へ新しい版を残すために使う（#1879）。
     * 出力言語・再発行日・入金の状況は請求の内容の変更ではないため含めない。
     */
    static String contentFingerprint(InvoiceDetailDto detail) {
        StringBuilder sb = new StringBuilder();
        java.util.function.Consumer<Object> add = v -> sb.append(
                v instanceof java.math.BigDecimal d ? d.stripTrailingZeros().toPlainString() : String.valueOf(v))
                .append('\u001f');
        java.util.stream.Stream.of(detail.getInvoiceNo(), detail.getInvoiceType(), detail.getCustomerId(),
                detail.getBillingMonth(), detail.getSubject(), detail.getRemarks(), detail.getIssuedDate(),
                detail.getDueDate(), detail.getSubtotal(), detail.getTax(), detail.getTotal(),
                detail.getOriginalInvoiceNo()).forEach(add);
        List<InvoiceItem> items = new ArrayList<>(detail.getItems() == null ? List.of() : detail.getItems());
        items.sort(Comparator.comparing(InvoiceItem::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        for (InvoiceItem item : items) {
            java.util.stream.Stream.of(item.getLineType(), item.getItemName(), item.getDescription(),
                    item.getDetailText(), item.getEngineerDisplayName(), item.getQuantity(), item.getUnit(),
                    item.getUnitPrice(), item.getAmount(), item.getTaxCategory(), item.getWorkPeriodFrom(),
                    item.getWorkPeriodTo(), item.getActualHours(), item.getSettlementMin(),
                    item.getSettlementMax()).forEach(add);
        }
        return "inv-" + DocumentServiceImpl.computeSha256(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static LocalDate billingMonthEnd(String billingMonth) {
        if (StringUtils.hasText(billingMonth)) {
            try {
                return YearMonth.parse(billingMonth.trim()).atEndOfMonth();
            } catch (Exception ignored) {
                // 形式不正は発行日側へ倒す
            }
        }
        return null;
    }

    private static String defaultSubject(String billingMonth, Locale locale) {
        return defaultSubject(billingMonth, locale, null);
    }

    /**
     * 件名が無い旧請求書の既定件名（#1129）。明細に派遣料金行があれば
     * 業務委託料だけの件名にしない。
     */
    private static String defaultSubject(String billingMonth, Locale locale,
                                         List<InvoiceItem> items) {
        if (StringUtils.hasText(billingMonth)) {
            try {
                YearMonth ym = YearMonth.parse(billingMonth.trim());
                boolean hasDispatch = items != null && items.stream().anyMatch(i ->
                        i.getItemName() != null && i.getItemName().startsWith("派遣料金"));
                boolean hasService = items == null || items.stream().anyMatch(i ->
                        i.getItemName() == null || !i.getItemName().startsWith("派遣料金"));
                String fee = feeLabel(hasDispatch, hasService, locale);
                return switch (locale == null ? "ja" : locale.getLanguage()) {
                    case "en" -> ym + " " + fee;
                    case "zh" -> ym.getYear() + "年" + ym.getMonthValue() + "月 " + fee;
                    case "ko" -> ym.getYear() + "년 " + ym.getMonthValue() + "월 " + fee;
                    default -> ym.getYear() + "年" + ym.getMonthValue() + "月分 " + fee;
                };
            } catch (Exception ignored) {
                // 下の既定へ
            }
        }
        return null;
    }

    /** 対価の呼び名（#1129）。派遣のみ／混在／業務委託のみを4言語で言い分ける。 */
    static String feeLabel(boolean hasDispatch, boolean hasService, Locale locale) {
        String lang = locale == null ? "ja" : locale.getLanguage();
        if (hasDispatch && hasService) {
            return switch (lang) {
                case "en" -> "Service Fee / Staff Dispatch Fee";
                case "zh" -> "业务委托费、派遣费";
                case "ko" -> "업무위탁료·인력공급료";
                default -> "業務委託料・派遣料金";
            };
        }
        if (hasDispatch) {
            return switch (lang) {
                case "en" -> "Staff Dispatch Fee";
                case "zh" -> "派遣费";
                case "ko" -> "인력공급료";
                default -> "派遣料金";
            };
        }
        return switch (lang) {
            case "en" -> "Service Fee";
            case "zh" -> "业务委托费";
            case "ko" -> "업무위탁료";
            default -> "業務委託料";
        };
    }

    private static final java.util.regex.Pattern SYSTEM_SUBJECT =
            java.util.regex.Pattern.compile(
                    "^(\\d{4})年(\\d{1,2})月分 "
                            + "(SES業務委託料・派遣料金|業務委託料・派遣料金"
                            + "|SES業務委託料|業務委託料|派遣料金)(（返還）)?$");

    /**
     * 保存済み件名のうちシステム既定の形だけをロケール表示へ変換する（#1129）。
     * 顧客既定件名・手編集件名は原文のまま出す。
     */
    static String localizeSubject(String subject, Locale locale) {
        if (subject == null || !isLocalizable(locale)) {
            return subject;
        }
        java.util.regex.Matcher m = SYSTEM_SUBJECT.matcher(subject.trim());
        if (!m.matches()) {
            return subject;
        }
        int year = Integer.parseInt(m.group(1));
        int month = Integer.parseInt(m.group(2));
        boolean hasDispatch = m.group(3).contains("派遣料金");
        boolean hasService = m.group(3).contains("業務委託料");
        String fee = feeLabel(hasDispatch, hasService, locale);
        // 顧客既定件名「SES業務委託料」由来の SES 表記は落とさない（#1252）
        if (m.group(3).startsWith("SES")) {
            fee = "SES" + ("zh".equals(locale.getLanguage()) ? "" : " ") + fee;
        }
        String localized = switch (locale.getLanguage()) {
            case "en" -> String.format("%04d-%02d %s", year, month, fee);
            case "zh" -> year + "年" + month + "月 " + fee;
            case "ko" -> year + "년 " + month + "월 " + fee;
            default -> subject;
        };
        if (m.group(4) == null) {
            return localized;
        }
        return localized + switch (locale.getLanguage()) {
            case "en" -> " (Return)";
            case "zh" -> "（返还）";
            case "ko" -> "(반환)";
            default -> m.group(4);
        };
    }

    /**
     * システム生成の品目名だけをロケール表示へ変換する（#1129）。
     * 手入力行の品目名は原文のまま。保存値は日本語の正本のまま変えない。
     */
    static String localizeItemName(String name, Locale locale) {
        if (name == null || !isLocalizable(locale)) {
            return name;
        }
        // 旧データの「定型品目名 要員名 様」埋込み（表示名列と一致せず剥がせなかった場合）と、
        // システム生成 description の「定型品目名 要員名 様 / 案件名」
        // （InvoiceServiceImpl。legacy明細の品目はこの形）は定型部分だけを変換し、
        // 要員名・案件名は原文のまま残す（#1252）。
        for (String systemName : List.of("SES業務委託料（基本）", "派遣料金（基本）",
                "派遣料金（超過精算）", "派遣料金（控除精算）", "超過精算", "控除精算")) {
            if (name.startsWith(systemName + " ") || name.startsWith(systemName + "　")) {
                String rest = name.substring(systemName.length()).trim();
                for (String separator : List.of(" 様 / ", "　様 / ")) {
                    int at = rest.indexOf(separator);
                    if (at >= 0) {
                        String engineer = rest.substring(0, at).trim();
                        String project = rest.substring(at + separator.length()).trim();
                        String localized = localizeItemName(systemName, locale)
                                + (engineer.isEmpty() ? "" : " " + engineer);
                        return project.isEmpty() ? localized : localized + " / " + project;
                    }
                }
                if (rest.endsWith("様")) {
                    String engineer = rest.substring(0, rest.length() - 1).trim();
                    return localizeItemName(systemName, locale)
                            + (engineer.isEmpty() ? "" : " " + engineer);
                }
            }
        }
        String lang = locale.getLanguage();
        return switch (name) {
            case "SES業務委託料（基本）" -> switch (lang) {
                case "en" -> "SES Service Fee (Base)";
                case "zh" -> "SES业务委托费（基本）";
                case "ko" -> "SES 업무위탁료(기본)";
                default -> name;
            };
            case "派遣料金（基本）" -> switch (lang) {
                case "en" -> "Staff Dispatch Fee (Base)";
                case "zh" -> "派遣费（基本）";
                case "ko" -> "인력공급료(기본)";
                default -> name;
            };
            case "超過精算" -> switch (lang) {
                case "en" -> "Overtime Adjustment";
                case "zh" -> "超额结算";
                case "ko" -> "초과 정산";
                default -> name;
            };
            case "控除精算" -> switch (lang) {
                case "en" -> "Deduction Adjustment";
                case "zh" -> "扣除结算";
                case "ko" -> "공제 정산";
                default -> name;
            };
            case "派遣料金（超過精算）" -> switch (lang) {
                case "en" -> "Staff Dispatch Fee (Overtime Adjustment)";
                case "zh" -> "派遣费（超额结算）";
                case "ko" -> "인력공급료(초과 정산)";
                default -> name;
            };
            case "派遣料金（控除精算）" -> switch (lang) {
                case "en" -> "Staff Dispatch Fee (Deduction Adjustment)";
                case "zh" -> "派遣费（扣除结算）";
                case "ko" -> "인력공급료(공제 정산)";
                default -> name;
            };
            default -> name;
        };
    }

    private Labels labels(Locale locale) {
        Labels d = Labels.defaults(locale);
        Labels labels = new Labels(
                msg("invoice.pdf.title", locale, d.title()),
                msg("invoice.pdf.returnTitle", locale, d.returnTitle()),
                msg("invoice.pdf.amountLabel", locale, d.amountLabel()),
                msg("invoice.pdf.returnAmountLabel", locale, d.returnAmountLabel()),
                msg("invoice.pdf.dueLabel", locale, d.dueLabel()),
                msg("invoice.pdf.intro", locale, d.intro()),
                msg("invoice.pdf.returnIntro", locale, d.returnIntro()),
                msg("invoice.pdf.bankLabel", locale, d.bankLabel()),
                msg("invoice.pdf.remarksLabel", locale, d.remarksLabel()),
                msg("invoice.pdf.col.no", locale, d.colNo()),
                msg("invoice.pdf.col.item", locale, d.colItem()),
                msg("invoice.pdf.col.quantity", locale, d.colQuantity()),
                msg("invoice.pdf.col.unit", locale, d.colUnit()),
                msg("invoice.pdf.col.unitPrice", locale, d.colUnitPrice()),
                msg("invoice.pdf.col.amount", locale, d.colAmount()),
                msg("invoice.pdf.col.tax", locale, d.colTax()),
                msg("invoice.pdf.col.description", locale, d.colDescription()),
                msg("invoice.pdf.totalLabel", locale, d.totalLabel()),
                msg("invoice.pdf.originalInvoiceNo", locale, d.originalInvoiceNoLabel()),
                msg("invoice.pdf.originalTransactionDate", locale, d.originalTransactionDateLabel()),
                msg("invoice.pdf.settlementRange", locale, d.settlementRangeLabel()),
                msg("invoice.pdf.actualHours", locale, d.actualHoursLabel()),
                msg("invoice.pdf.taxable", locale, d.taxableLabel()),
                msg("invoice.pdf.tax", locale, d.taxLabel()),
                msg("invoice.pdf.exempt", locale, d.exemptLabel()),
                msg("invoice.pdf.nonTaxable", locale, d.nonTaxableLabel()),
                msg("invoice.pdf.reduced", locale, d.reducedLabel()),
                msg("invoice.pdf.project", locale, d.projectLabel()),
                msg("invoice.pdf.period", locale, d.periodLabel()),
                msg("invoice.pdf.upperLimit", locale, d.upperLimitLabel()),
                msg("invoice.pdf.lowerLimit", locale, d.lowerLimitLabel()),
                msg("invoice.pdf.unitLot", locale, d.unitLotLabel()));
        // 適格請求書の法定記載事項（表題・元請求書情報）は非日本語でも日本語を併記する（#858項目9）
        if (locale != null && !"ja".equals(locale.getLanguage())) {
            return new Labels(
                    withJapanese(labels.title(), "請求書", locale),
                    withJapanese(labels.returnTitle(), "返還請求書", locale),
                    labels.amountLabel(), labels.returnAmountLabel(), labels.dueLabel(),
                    labels.intro(), labels.returnIntro(), labels.bankLabel(), labels.remarksLabel(),
                    labels.colNo(), labels.colItem(), labels.colQuantity(), labels.colUnit(),
                    labels.colUnitPrice(), labels.colAmount(),
                    withJapanese(labels.colTax(), "税率", locale),
                    labels.colDescription(), labels.totalLabel(),
                    withJapanese(labels.originalInvoiceNoLabel(), "元請求書番号", locale),
                    withJapanese(labels.originalTransactionDateLabel(), "元取引年月日", locale),
                    labels.settlementRangeLabel(), labels.actualHoursLabel(), labels.taxableLabel(),
                    labels.taxLabel(), labels.exemptLabel(), labels.nonTaxableLabel(), labels.reducedLabel(),
                    labels.projectLabel(), labels.periodLabel(), labels.upperLimitLabel(),
                    labels.lowerLimitLabel(), labels.unitLotLabel());
        }
        return labels;
    }

    /** 法定文言の日本語併記。既に含む場合は重ねない。末尾コロンはロケール書式で付け直す。 */
    private static String withJapanese(String text, String japanese, Locale locale) {
        if (text == null || text.contains(japanese)) {
            return text;
        }
        String trimmed = text.trim();
        boolean colon = trimmed.endsWith(":") || trimmed.endsWith("：");
        String body = colon ? trimmed.substring(0, trimmed.length() - 1).trim() : trimmed;
        return body + "（" + japanese + "）" + (colon ? FormFormats.labelSeparator(locale) : "");
    }

    private String msg(String key, Locale locale, String defaultText) {
        if (messageSource == null) {
            return defaultText;
        }
        return messageSource.getMessage(key, null, defaultText, locale);
    }

    private static String joinRemarks(String defaultRemarks, String remarks) {
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(defaultRemarks)) {
            parts.add(defaultRemarks.trim());
        }
        if (StringUtils.hasText(remarks)) {
            parts.add(remarks.trim());
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v;
            }
        }
        return null;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
