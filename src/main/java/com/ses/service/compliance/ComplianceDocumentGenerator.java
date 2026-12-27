package com.ses.service.compliance;

import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.service.labor.RevertDraftNote;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 法定帳票の内容モデル構築とPDF生成。
 * 帳票はcontract compliance snapshotのtyped列から生成し、current masterを再読しない（design §5.1）。
 * sensitive行（待遇・保険・苦情詳細・雇用安定措置・抵触日例外・worker PII）は
 * maskLevel != FULL の場合に「—」へ置換する（R4.2: export/PDFも同じfield permission）。
 * 法的適否は自動確定せず、項目の対応だけを出力する。
 *
 * <p>#1024: 派遣先通知書・就業条件明示書・個別契約書を様式例の並びの表に作り直し、
 * 不足していた法定項目を足した。PDFの言語は4帳票とも日本語に固定し（日付・曜日を含む）、
 * 画面の言語で項目名を変えない。派遣先は顧客の会社名、就業場所は事業所の
 * 名称・所在地・電話・組織単位を分けて出す。台帳も #1023 で21項目の表に作り直した。</p>
 */
@Component
public class ComplianceDocumentGenerator {

    /** 帳票種別定数（MissingDocumentDeliveryRuleと共有）。 */
    public static final String TYPE_EMPLOYMENT_CONDITIONS = "EMPLOYMENT_CONDITIONS_STATEMENT";
    public static final String TYPE_DISPATCH_NOTICE = "DISPATCH_NOTICE";
    public static final String TYPE_DISPATCH_LEDGER = "DISPATCH_LEDGER";
    public static final String TYPE_INDIVIDUAL_CONTRACT = "INDIVIDUAL_CONTRACT";
    /** 雇入れ時の待遇明示書（#1026、派遣法31条の2第2項）。契約なしで要員だけでも作る。 */
    public static final String TYPE_HIRING_TREATMENT = "HIRING_TREATMENT_STATEMENT";
    /** 派遣時の待遇明示書（#1026、派遣法31条の2第3項。方式で項目が変わる）。 */
    public static final String TYPE_DISPATCH_TREATMENT = "DISPATCH_TREATMENT_STATEMENT";
    /** 労働条件通知書（#1258 MR-05。労働基準法15条。一般用・派遣用の2用紙）。 */
    public static final String TYPE_LABOR_CONDITION_NOTICE = "LABOR_CONDITION_NOTICE";

    public static final java.util.Set<String> DOCUMENT_TYPES = java.util.Set.of(
            TYPE_EMPLOYMENT_CONDITIONS, TYPE_DISPATCH_NOTICE, TYPE_DISPATCH_LEDGER, TYPE_INDIVIDUAL_CONTRACT,
            TYPE_HIRING_TREATMENT, TYPE_DISPATCH_TREATMENT, TYPE_LABOR_CONDITION_NOTICE);

    /** 明示書の種類か（生成・権限の細分に使う）。 */
    public static boolean isTreatmentStatement(String documentType) {
        return TYPE_HIRING_TREATMENT.equals(documentType) || TYPE_DISPATCH_TREATMENT.equals(documentType);
    }

    /**
     * 明示書へ印字する待遇の値（#1026）。雇用条件（#1021）と協定台帳から
     * 生成時点で組み立て、必須項目が空なら生成自体を止める（service側）。
     * 値が無い項目を推測で埋めない。
     */
    public record TreatmentStatementData(
            String workerName,
            String employerName,
            String treatmentScheme,
            Integer agreementTargetFlag,
            LocalDate agreementValidTo,
            Integer salaryRaiseFlag,
            Integer retirementAllowanceFlag,
            Integer bonusFlag,
            String wageDeterminationDetail,
            String leaveDetail,
            String complaintHandlingDetail,
            String explanationContactDetail) {
    }

    /** 説明を求めることができる旨（2026-10-01改正。どちらの方式でも必ず印字する）。 */
    public static final String EXPLANATION_RIGHT_TEXT =
            "待遇の違いの内容と理由などについて説明を求めることができる";

    private static final String MASK_VALUE = "—";
    /** 日付は日本語で曜日付き（画面の言語によらない、#1024）。 */
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy年M月d日（E）", Locale.JAPANESE);

    /**
     * 帳票の1行。labelKeyはi18nキー、valueは表示値。
     * sensitiveは営業（LIMITED）でmaskする行、managerVisibleは
     * マネージャー（MASK）でも見せる行（方式と協定の期限だけ、#1026）。
     */
    public record Row(String labelKey, String value, boolean sensitive, boolean managerVisible,
                      String labelOverride) {
        public Row(String labelKey, String value, boolean sensitive, boolean managerVisible) {
            this(labelKey, value, sensitive, managerVisible, null);
        }

        public Row(String labelKey, String value, boolean sensitive) {
            this(labelKey, value, sensitive, !sensitive, null);
        }
    }

    /**
     * 帳票の1section。titleKeyはi18nキー（台帳の月表など日本語固定の見出しは
     * そのまま渡し、文言が無ければ見出し自体を出す）。
     * columns/tableRowsは就業実績の月表のような複数列の表（#1023）。
     */
    public record Section(String titleKey, List<Row> rows, List<String> columns,
                          List<List<String>> tableRows) {
        public Section(String titleKey, List<Row> rows) {
            this(titleKey, rows, List.of(), List.of());
        }
    }

    /** 帳票内容モデル（テストでgolden照合する）。 */
    public record Content(String titleKey, List<Section> sections) {
    }

    private final com.ses.common.util.PdfFontUtils pdfFontUtils;

    public ComplianceDocumentGenerator(com.ses.common.util.PdfFontUtils pdfFontUtils) {
        this.pdfFontUtils = pdfFontUtils;
    }

    /**
     * snapshotから帳票内容を構築する。
     *
     * @param engineerName   派遣労働者氏名（ledger用。worker snapshot未作成時は契約要員名）
     * @param workerSnapshot worker snapshot（任意。存在すればworker固有項目を出力する）
     */
    public Content build(Contract contract, ContractComplianceSnapshot snapshot, String documentType,
                         String maskLevel, String engineerName,
                         com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot) {
        return build(contract, snapshot, documentType, maskLevel, engineerName, workerSnapshot, false);
    }

    /**
     * 透かし付きプレビュー用（#1021）。worker の項目に値が無い所は空欄にせず「未登録」と出す。
     * 本番帳票（preview=false）は不足項目がある時点で生成自体を止めるため、ここでは空のままにする。
     */
    public Content build(Contract contract, ContractComplianceSnapshot snapshot, String documentType,
                         String maskLevel, String engineerName,
                         com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot,
                         boolean preview) {
        return build(contract, snapshot, documentType, maskLevel, engineerName, workerSnapshot,
                preview, null);
    }

    /** 明示書の待遇の値を渡す版（#1026）。明示書以外では treatment は使わない。 */
    public Content build(Contract contract, ContractComplianceSnapshot snapshot, String documentType,
                         String maskLevel, String engineerName,
                         com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot,
                         boolean preview, TreatmentStatementData treatment) {
        return build(contract, snapshot, documentType, maskLevel, engineerName, workerSnapshot,
                preview, treatment, null);
    }

    /**
     * 台帳の記録・就業実績・保存期限を渡す版（#1023）。
     * 台帳以外では ledger は使わない。ledger が無い台帳は記録なしとして出す。
     */
    public Content build(Contract contract, ContractComplianceSnapshot snapshot, String documentType,
                         String maskLevel, String engineerName,
                         com.ses.entity.ContractComplianceWorkerSnapshot workerSnapshot,
                         boolean preview, TreatmentStatementData treatment,
                         DispatchLedgerData ledger) {
        if (documentType == null || !DOCUMENT_TYPES.contains(documentType)) {
            throw new IllegalArgumentException("unknown document type: " + documentType);
        }
        List<Section> sections = switch (documentType) {
            case TYPE_EMPLOYMENT_CONDITIONS -> employmentConditions(snapshot, maskLevel, engineerName, workerSnapshot);
            case TYPE_DISPATCH_NOTICE -> dispatchNotice(snapshot, maskLevel, engineerName, workerSnapshot, preview);
            case TYPE_DISPATCH_LEDGER -> dispatchLedger(contract, snapshot, maskLevel, engineerName, workerSnapshot, preview, ledger);
            case TYPE_INDIVIDUAL_CONTRACT -> individualContract(snapshot, maskLevel, workerSnapshot);
            case TYPE_HIRING_TREATMENT -> hiringTreatmentStatement(treatment, maskLevel);
            case TYPE_DISPATCH_TREATMENT -> dispatchTreatmentStatement(snapshot, treatment, maskLevel);
            case TYPE_LABOR_CONDITION_NOTICE -> List.of();
            default -> List.of();
        };
        if (preview && (TYPE_EMPLOYMENT_CONDITIONS.equals(documentType)
                || TYPE_DISPATCH_NOTICE.equals(documentType)
                || TYPE_DISPATCH_LEDGER.equals(documentType)
                || TYPE_INDIVIDUAL_CONTRACT.equals(documentType))) {
            // プレビューは必須項目が空でも作れる。空欄のままにせず「未登録」と出す（#1024）。
            sections = sections.stream()
                    .map(section -> new Section(section.titleKey(), section.rows().stream()
                            .map(row -> row.value() == null || row.value().isBlank()
                                    ? new Row(row.labelKey(), "未登録", row.sensitive(),
                                            row.managerVisible(), row.labelOverride())
                                    : row)
                            .toList(), section.columns(), section.tableRows()))
                    .toList();
        }
        return new Content("doc.title." + documentType, sections);
    }

    /** 内容モデルをPDF（A4・日本語フォント埋め込み）へ変換する。 */
    public byte[] toPdf(Content content, MessageSource messageSource) {
        return toPdf(content, messageSource, null);
    }

    /** 内容モデルをPDF（透かし対応）へ変換する（Preview専用§9.2）。 */
    public byte[] toPdf(Content content, MessageSource messageSource, String watermarkText) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             com.lowagie.text.Document document = new com.lowagie.text.Document(
                     com.lowagie.text.PageSize.A4, 36, 36, 36, 36)) {
            com.lowagie.text.pdf.PdfWriter writer = com.lowagie.text.pdf.PdfWriter.getInstance(document, baos);
            // ページ番号を全ページへ付ける（#1023。長文・複数記録・実績表が
            // ページをまたいでも欠けや重なりを確かめられるようにする）。
            writer.setPageEvent(new com.lowagie.text.pdf.PdfPageEventHelper() {
                @Override
                public void onEndPage(com.lowagie.text.pdf.PdfWriter writer, com.lowagie.text.Document document) {
                    try {
                        com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
                        if (org.springframework.util.StringUtils.hasText(watermarkText)) {
                            com.lowagie.text.pdf.PdfContentByte under = writer.getDirectContentUnder();
                            under.saveState();
                            under.setColorFill(new java.awt.Color(200, 200, 200, 120));
                            under.beginText();
                            under.setFontAndSize(baseFont, 24);
                            under.showTextAligned(com.lowagie.text.Element.ALIGN_CENTER, watermarkText, 297, 420, 45);
                            under.endText();
                            under.restoreState();
                        }
                        com.lowagie.text.pdf.PdfContentByte cb = writer.getDirectContent();
                        cb.saveState();
                        cb.beginText();
                        cb.setFontAndSize(baseFont, 8);
                        cb.showTextAligned(com.lowagie.text.Element.ALIGN_CENTER,
                                writer.getPageNumber() + " ページ", 297, 20, 0);
                        cb.endText();
                        cb.restoreState();
                    } catch (Exception ignored) {
                    }
                }
            });
            document.open();
            com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
            com.lowagie.text.Font titleFont = new com.lowagie.text.Font(baseFont, 14, com.lowagie.text.Font.BOLD);
            com.lowagie.text.Font headerFont = new com.lowagie.text.Font(baseFont, 11, com.lowagie.text.Font.BOLD);
            com.lowagie.text.Font normalFont = new com.lowagie.text.Font(baseFont, 9, com.lowagie.text.Font.NORMAL);

            Locale locale = pdfLocale(content);
            com.lowagie.text.Paragraph title = com.ses.common.util.PdfFontUtils.paragraph(
                    safePdfText(msg(messageSource, content.titleKey(), content.titleKey(), locale), baseFont), titleFont);
            title.setAlignment(com.lowagie.text.Element.ALIGN_CENTER);
            title.setSpacingAfter(16);
            document.add(title);

            for (Section section : content.sections()) {
                // #1098: OpenPDFのParagraphにkeepWithNextが無いため、残り高さが
                // 見出し＋表の先頭行分に満たなければ見出しごと次ページへ送る
                // （SkillSheetGenerator.addSectionTitleと同じ対処）。
                if (!section.rows().isEmpty() || !section.columns().isEmpty()) {
                    float remaining = writer.getVerticalPosition(true) - document.bottomMargin();
                    if (remaining < 64f) {
                        document.newPage();
                    }
                }
                com.lowagie.text.Paragraph header = com.ses.common.util.PdfFontUtils.paragraph(
                        safePdfText(msg(messageSource, section.titleKey(), section.titleKey(), locale), baseFont), headerFont);
                header.setSpacingBefore(10);
                header.setSpacingAfter(4);
                document.add(header);
                if (!section.rows().isEmpty()) {
                    // 様式例の並びの表（項目名と値の2列、#1024）。長い文はセル内で折り返し、
                    // 行がページをまたいでも欠けないよう分割を許す（#1023）。
                    com.lowagie.text.pdf.PdfPTable table = new com.lowagie.text.pdf.PdfPTable(2);
                    table.setWidthPercentage(100);
                    table.setWidths(new float[]{35f, 65f});
                    table.setSplitLate(false);
                    for (Row row : section.rows()) {
                        String label = row.labelOverride() != null ? row.labelOverride()
                                : msg(messageSource, row.labelKey(), row.labelKey(), locale);
                        String value = row.value() == null ? "" : row.value();
                        com.lowagie.text.pdf.PdfPCell labelCell = new com.lowagie.text.pdf.PdfPCell(
                                com.ses.common.util.PdfFontUtils.paragraph(safePdfText(label, baseFont), normalFont));
                        labelCell.setBackgroundColor(new java.awt.Color(240, 240, 240));
                        labelCell.setPadding(4);
                        table.addCell(labelCell);
                        com.lowagie.text.pdf.PdfPCell valueCell = new com.lowagie.text.pdf.PdfPCell(
                                com.ses.common.util.PdfFontUtils.paragraph(safePdfText(value, baseFont), normalFont));
                        valueCell.setPadding(4);
                        table.addCell(valueCell);
                    }
                    document.add(table);
                }
                if (!section.columns().isEmpty()) {
                    // 就業実績の月表（#1023）。見出し行はページをまたいでも繰り返す。
                    int columnCount = section.columns().size();
                    com.lowagie.text.pdf.PdfPTable table =
                            new com.lowagie.text.pdf.PdfPTable(columnCount);
                    table.setWidthPercentage(100);
                    table.setSplitLate(false);
                    table.setHeaderRows(1);
                    for (String column : section.columns()) {
                        com.lowagie.text.pdf.PdfPCell headerCell = new com.lowagie.text.pdf.PdfPCell(
                                com.ses.common.util.PdfFontUtils.paragraph(
                                        safePdfText(msg(messageSource, column, column, locale), baseFont), normalFont));
                        headerCell.setBackgroundColor(new java.awt.Color(240, 240, 240));
                        headerCell.setPadding(4);
                        table.addCell(headerCell);
                    }
                    for (List<String> tableRow : section.tableRows()) {
                        for (int i = 0; i < columnCount; i++) {
                            String value = i < tableRow.size() && tableRow.get(i) != null
                                    ? tableRow.get(i) : "";
                            com.lowagie.text.pdf.PdfPCell cell = new com.lowagie.text.pdf.PdfPCell(
                                    com.ses.common.util.PdfFontUtils.paragraph(safePdfText(value, baseFont), normalFont));
                            cell.setPadding(4);
                            table.addCell(cell);
                        }
                    }
                    document.add(table);
                }
            }
            document.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("帳票PDFの生成に失敗しました", e);
        }
    }

    private static final String MISSING_GLYPH_REPLACEMENT = "〓";
    private static final int MAX_REPORTED_UNSUPPORTED_CHARS = 20;

    /**
     * 埋め込みフォントに字形が無い文字（𠮷・絵文字等）を重複なく返す（#1499）。
     * 労働条件通知書では生成前に呼び、黙って文字が消える前に知らせて止める。
     */
    public List<String> findUnsupportedCharacters(Content content, MessageSource messageSource) {
        if (content == null) {
            return List.of();
        }
        com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
        Locale locale = pdfLocale(content);
        java.util.LinkedHashSet<String> unsupported = new java.util.LinkedHashSet<>();
        collectUnsupported(msg(messageSource, content.titleKey(), content.titleKey(), locale),
                baseFont, unsupported);
        for (Section section : content.sections()) {
            collectUnsupported(msg(messageSource, section.titleKey(), section.titleKey(), locale),
                    baseFont, unsupported);
            for (Row row : section.rows()) {
                String label = row.labelOverride() != null ? row.labelOverride()
                        : msg(messageSource, row.labelKey(), row.labelKey(), locale);
                collectUnsupported(label, baseFont, unsupported);
                collectUnsupported(row.value(), baseFont, unsupported);
            }
            for (String column : section.columns()) {
                collectUnsupported(msg(messageSource, column, column, locale), baseFont, unsupported);
            }
            for (List<String> tableRow : section.tableRows()) {
                for (String value : tableRow) {
                    collectUnsupported(value, baseFont, unsupported);
                }
            }
            if (unsupported.size() >= MAX_REPORTED_UNSUPPORTED_CHARS) {
                break;
            }
        }
        return new ArrayList<>(unsupported);
    }

    private static void collectUnsupported(String text, com.lowagie.text.pdf.BaseFont baseFont,
                                           java.util.Set<String> unsupported) {
        if (text == null || text.isEmpty() || unsupported.size() >= MAX_REPORTED_UNSUPPORTED_CHARS) {
            return;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (shouldIgnoreForGlyphCheck(cp)) {
                continue;
            }
            if (Character.isSurrogate((char) (cp <= 0xFFFF ? cp : 0)) && cp <= 0xFFFF
                    || !com.ses.common.util.PdfFontUtils.isGlyphSupported(baseFont, cp)) {
                unsupported.add(new String(Character.toChars(cp)));
                if (unsupported.size() >= MAX_REPORTED_UNSUPPORTED_CHARS) {
                    return;
                }
            }
        }
    }

    /** フォントに無い文字がそのまま消えないよう、代替の印（〓）へ置き換える（#1499）。 */
    static String safePdfText(String text, com.lowagie.text.pdf.BaseFont baseFont) {
        if (text == null || text.isEmpty() || baseFont == null) {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean changed = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (isIgnorableVariationSelector(cp)) {
                changed = true;
            } else if (shouldIgnoreForGlyphCheck(cp)) {
                out.appendCodePoint(cp);
            } else if (cp <= 0xFFFF && Character.isSurrogate((char) cp)
                    || !com.ses.common.util.PdfFontUtils.isGlyphSupported(baseFont, cp)) {
                out.append(MISSING_GLYPH_REPLACEMENT);
                changed = true;
            } else {
                out.appendCodePoint(cp);
            }
            i += charCount;
        }
        return changed ? out.toString() : text;
    }

    private static boolean shouldIgnoreForGlyphCheck(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                || Character.isISOControl(cp) || isIgnorableVariationSelector(cp);
    }

    private static boolean isIgnorableVariationSelector(int cp) {
        return (cp >= 0xFE00 && cp <= 0xFE0F)
                || (cp >= 0xE0100 && cp <= 0xE01EF)
                || cp == 0x200B || cp == 0x200C || cp == 0x200D
                || cp == 0x2060 || cp == 0xFEFF;
    }

    private String msg(MessageSource messageSource, String key, String fallback) {
        return msg(messageSource, key, fallback, LocaleContextHolder.getLocale());
    }

    private String msg(MessageSource messageSource, String key, String fallback, Locale locale) {
        if (messageSource == null) {
            return key;
        }
        return messageSource.getMessage(key, null, fallback, locale);
    }

    /**
     * 法定帳票のPDFは4種とも日本語に固定する（#1024。待遇明示書も同じ、#1026）。
     * 画面を中国語・英語・韓国語にしても項目名を変えない。
     * businessKeyに言語が入っていないため、先に作った人の言語のPDFが後の人へ返る問題も防ぐ。
     */
    private Locale pdfLocale(Content content) {
        return Locale.JAPANESE;
    }

    // ===== 帳票種別別の構成 =====

    /**
     * 就業条件明示書（派遣法34条・34条の2、#1024）。
     * 氏名・派遣先の会社名・派遣する旨・責任の程度・組織単位の長の職名・
     * 両責任者の役職と電話・苦情の処理・解除時の措置・紛争を防ぐ措置・
     * 保険の未提出理由・対象外の旨と理由・みなし申込みの旨を出す。
     */
    private List<Section> employmentConditions(ContractComplianceSnapshot s, String maskLevel,
                                              String engineerName,
                                              com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Section> sections = new ArrayList<>();
        String workerName = worker != null && worker.getWorkerName() != null
                ? worker.getWorkerName() : engineerName;
        sections.add(section("doc.section.worker", List.of(
                row("doc.workerName", workerName, true),
                row("doc.dispatchStatement", "派遣労働者として派遣する", false))));
        sections.add(section("doc.section.dispatchFrom", partyRows(s)));
        sections.add(section("doc.section.dispatchTo", dispatchToRows(s)));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("cpp.responsibilityLevel", s.getResponsibilityLevel(), false),
                row("cpp.responsibilityDetail", s.getResponsibilityDetail(), false),
                row("cpp.statutoryJobFlag", statutoryJobValue(s), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false))));
        sections.add(section("doc.section.limitation", limitationRowsWithDeemedOffer(s, worker)));
        sections.add(section("doc.section.worktime", worktimeRows(s, true)));
        sections.add(section("doc.section.responsible", responsibleRows(s)));
        sections.add(section("doc.section.safety", List.of(
                row("cpp.safetyResponsibilityDetail", s.getSafetyResponsibilityDetail(), false),
                row("cpp.safetyRuleReference", s.getSafetyRuleReference(), false))));
        sections.add(section("doc.section.complaint", complaintRows(s)));
        sections.add(section("doc.section.stability", List.of(
                row("cpp.contractTerminationStabilityDetail",
                        s.getContractTerminationStabilityDetail(), true),
                row("cpp.disputePreventionDetail", s.getDisputePreventionDetail(), true),
                row("cpp.employmentStabilityPreference", s.getEmploymentStabilityPreference(), true))));
        sections.add(section("doc.section.insurance", insuranceDetailRows(s, worker)));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true),
                row("cpp.dispatchFeeCurrency", s.getDispatchFeeCurrency(), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true),
                row("cpp.benefitsProvidedFlag", flag(s.getBenefitsProvidedFlag()), true),
                row("cpp.agreementTargetFlag", agreementTargetLabel(s.getAgreementTargetFlag()), false),
                managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(s.getTreatmentScheme())))));
        return mask(sections, maskLevel);
    }

    /**
     * 派遣先通知書（派遣法35条、#1024）。
     * あて先は派遣先の会社名。誰が、いつから、無期か有期か、保険がどうかが分かるようにし、
     * 法定項目ではない派遣料金・福利厚生・待遇方式は出さない。
     * 個別契約書と違う就業条件は snapshot に固定した差異を出す。
     */
    private List<Section> dispatchNotice(ContractComplianceSnapshot s, String maskLevel,
                                         String engineerName,
                                         com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                         boolean preview) {
        List<Section> sections = new ArrayList<>();
        sections.add(section("doc.section.dispatchTo", List.of(
                row("doc.customerName", s.getCustomerName(), false))));
        sections.add(section("doc.section.dispatchFrom", partyRows(s)));
        sections.add(section("doc.section.worker", noticeWorkerRows(s, engineerName, worker, preview)));
        sections.add(section("doc.section.workplace", workplaceRows(s)));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false))));
        sections.add(section("doc.section.worktime", worktimeRows(s, false)));
        sections.add(section("doc.section.responsible", responsibleRows(s)));
        sections.add(section("doc.section.insurance", insuranceDetailRows(s, worker)));
        sections.add(section("doc.section.difference", List.of(
                row("doc.notificationDifference", s.getNotificationDifferenceDetail(), false))));
        return mask(sections, maskLevel);
    }

    /**
     * 派遣元管理台帳（派遣法37条・施行規則31条の21項目、#1023）。
     *
     * <p>様式例の並びの表で、上に派遣元事業所と許可番号、無期雇用／有期雇用の別を出す
     * （2つは分けて管理する）。紹介予定派遣は行わないため項目13は「該当なし」と出す。
     * 派遣料金は法定項目ではないため出さない。空の扱いは、該当が無いものは「該当なし」、
     * まだ行っていない記録は「未実施」、必須項目の未入力はプレビューで「未登録」と分け、
     * 本番用は不足項目がある時点で生成自体を止める（service側）。
     * 苦情・訓練・相談・雇用安定措置の本文と保険・待遇は sensitive として
     * マネージャー（MASK）には出さない。営業には台帳自体を渡さない（service側）。</p>
     */
    private List<Section> dispatchLedger(Contract contract, ContractComplianceSnapshot s, String maskLevel,
                                         String engineerName,
                                         com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                         boolean preview, DispatchLedgerData ledger) {
        DispatchLedgerData data = ledger == null
                ? DispatchLedgerData.empty(java.time.LocalDate.now()) : ledger;
        List<Section> sections = new ArrayList<>();
        String termLabel = worker == null ? null : employmentTermLabel(worker.getEmploymentTermType());
        // 冒頭: 派遣元事業所と許可番号、無期／有期の別（分けて管理する）。
        sections.add(section("doc.section.workplace", List.of(
                row("doc.party.name", s.getPartyName(), false),
                row("doc.party.address", s.getPartyAddress(), false),
                row("doc.party.representative", s.getPartyRepresentative(), false),
                row("doc.dispatchOfficeName", s.getDispatchOfficeName(), false),
                row("doc.dispatchOfficeAddress", s.getDispatchOfficeAddress(), false),
                row("doc.dispatchLicenseNumber", s.getDispatchLicenseNumber(), false),
                itemRow("doc.ledger.employmentCategory", "雇用区分",
                        termLabel == null ? null : termLabel + "雇用", true),
                row("doc.contractNo", s.getContractNo(), false),
                itemRow("doc.ledger.asOf", "作成日",
                        (data.asOf() == null ? null : data.asOf().format(DATE))
                                + (data.stored() ? "（確定して保管）" : "（今の内容）"), false))));

        // 項目1〜4: 派遣労働者
        List<Row> workerSection = new ArrayList<>();
        String workerName = worker != null && worker.getWorkerName() != null
                ? worker.getWorkerName() : engineerName;
        workerSection.add(itemRow("doc.workerName", "1. 派遣労働者の氏名", workerName, true));
        workerSection.add(itemRow("cpp.agreementTargetFlag", "2. 協定対象派遣労働者か否か",
                agreementTargetLabel(s.getAgreementTargetFlag()), false));
        workerSection.add(itemRow("doc.workerEmploymentTerm", "3. 無期雇用・有期雇用の別",
                termLabel, true));
        workerSection.add(itemRow("doc.workerEmploymentPeriod", "3. 有期雇用の場合は雇用契約期間",
                worker == null ? null
                        : Integer.valueOf(1).equals(worker.getIndefiniteWorkerFlag())
                                ? "該当なし（無期雇用）" : employmentPeriod(worker), true));
        workerSection.add(itemRow("doc.workerOver60", "4. 60歳以上か否か",
                worker == null ? null : over60Label(worker.getAgeOver60Flag()), true));
        if (worker != null) {
            workerSection.add(row("doc.employerName", worker.getEmployerName(), true));
            workerSection.add(row("doc.workerGender", worker.getGender(), true));
            workerSection.add(row("doc.workerAgeBand", ageBandValue(worker.getAgeBand()), true));
            workerSection.add(row("doc.workerIndefinite", flag(worker.getIndefiniteWorkerFlag()), true));
        }
        sections.add(section("doc.section.worker", workerSection));

        // 項目5〜7: 派遣先と就業場所
        sections.add(section("doc.section.dispatchTo", List.of(
                itemRow("doc.customerName", "5. 派遣先の名称", s.getCustomerName(), false),
                itemRow("doc.workplaceName", "6. 派遣先の事業所の名称", s.getWorkplaceName(), false),
                itemRow("doc.workplaceAddress", "7. 事業所の所在地", s.getWorkplaceAddress(), false),
                itemRow("doc.workplacePhone", "7. 事業所の電話番号", s.getWorkplacePhone(), false),
                itemRow("doc.organizationUnit", "7. 就業の場所（組織単位）",
                        organizationValue(s), false))));

        // 項目8〜11: 期間・就業時間・業務・責任の程度
        sections.add(section("doc.section.work", List.of(
                itemRow("doc.period", "8. 派遣の期間", period(s.getDispatchFrom(), s.getDispatchTo()), false),
                itemRow("cpp.workDayCode", "8. 就業する日", s.getWorkDayCode(), false),
                itemRow("cpp.workStartMinute", "9. 始業の時刻", minutes(s.getWorkStartMinute()), false),
                itemRow("cpp.workEndMinute", "9. 終業の時刻", workEndValue(s), false),
                itemRow("doc.breakDetails", "9. 休憩時間", breakValue(s), false),
                itemRow("cpp.workDescription", "10. 業務の種類", s.getWorkDescription(), false),
                itemRow("cpp.statutoryJobFlag", "10. 施行令4条の業務か否か・号番号",
                        statutoryJobValue(s), false),
                itemRow("cpp.responsibilityLevel", "11. 業務に伴う責任の程度",
                        responsibilityValue(s), false))));

        // 項目12: 苦情の処理
        List<Row> complaintSection = new ArrayList<>();
        complaintSection.add(itemRow("cpp.sourceComplaintContactName", "12. 苦情の申出先（派遣元）",
                personValue(s.getSourceComplaintContactDepartment(),
                        s.getSourceComplaintContactTitle(), s.getSourceComplaintContactName(),
                        s.getSourceComplaintContactPhone()), true));
        complaintSection.add(itemRow("cpp.clientComplaintContactName", "12. 苦情の申出先（派遣先）",
                personValue(s.getClientComplaintContactDepartment(),
                        s.getClientComplaintContactTitle(), s.getClientComplaintContactName(),
                        s.getClientComplaintContactPhone()), true));
        if (data.complaints().isEmpty()) {
            complaintSection.add(itemRow("doc.ledger.complaints", "12. 苦情の処理",
                    "該当なし", true));
        } else {
            for (DispatchLedgerData.Complaint complaint : data.complaints()) {
                complaintSection.add(itemRow("doc.ledger.complaints", "12. 苦情の処理",
                        complaintValue(complaint), true));
            }
        }
        sections.add(section("doc.section.complaint", complaintSection));

        // 項目13: 紹介予定派遣（行わないため該当なし）
        sections.add(section("doc.section.plannedIntroduction", List.of(
                itemRow("doc.ledger.plannedIntroduction", "13. 紹介予定派遣に関する事項",
                        "該当なし", true))));

        // 項目14: 責任者（役職・部署・電話も出す）
        sections.add(section("doc.section.responsible", List.of(
                itemRow("cpp.dispatchResponsibleName", "14. 派遣元責任者",
                        personValue(s.getDispatchResponsibleDepartment(),
                                s.getDispatchResponsibleTitle(), s.getDispatchResponsibleName(),
                                s.getDispatchResponsiblePhone()), false),
                itemRow("cpp.clientResponsibleName", "14. 派遣先責任者",
                        personValue(s.getClientResponsibleDepartment(),
                                s.getClientResponsibleTitle(), s.getClientResponsibleName(),
                                s.getClientResponsiblePhone()), false),
                itemRow("cpp.commandPersonName", "14. 指揮命令者",
                        personValue(s.getCommandPersonDepartment(), s.getCommandPersonTitle(),
                                s.getCommandPersonName(), s.getCommandPersonPhone()), false))));

        // 項目15: 時間外・就業日以外の就業の定め
        sections.add(section("doc.section.worktime", List.of(
                itemRow("cpp.overtimeDailyLimit", "15. 時間外労働の定め（1日）",
                        hours(s.getOvertimeDailyLimit()), false),
                itemRow("cpp.overtimeMonthlyLimit", "15. 時間外労働の定め（1か月）",
                        hours(s.getOvertimeMonthlyLimit()), false),
                itemRow("cpp.overtimeYearlyLimit", "15. 時間外労働の定め（1年）",
                        hours(s.getOvertimeYearlyLimit()), false),
                itemRow("cpp.holidayWorkDetail", "15. 就業日以外の日の就業の定め",
                        s.getHolidayWorkDetail(), false),
                row("cpp.holidayCalendarCode", s.getHolidayCalendarCode(), false))));

        // 項目16: 期間制限の無い派遣ならその旨と根拠
        sections.add(section("doc.section.limitation", ledgerLimitationRows(s, worker)));

        // 項目17: 保険3種の資格取得届の有無、無ければ理由と提出予定日
        sections.add(section("doc.section.insurance", ledgerInsuranceRows(s, worker)));

        // 項目18: 教育訓練の日時と内容
        List<Row> trainingSection = new ArrayList<>();
        if (data.trainings().isEmpty()) {
            trainingSection.add(itemRow("doc.ledger.trainings", "18. 教育訓練の日時と内容",
                    "未実施", true));
        } else {
            for (DispatchLedgerData.Training training : data.trainings()) {
                trainingSection.add(itemRow("doc.ledger.trainings", "18. 教育訓練の日時と内容",
                        trainingValue(training), true));
            }
        }
        sections.add(section("doc.section.training", trainingSection));

        // 項目19: キャリアコンサルティングの日と内容
        List<Row> consultingSection = new ArrayList<>();
        if (data.consultings().isEmpty()) {
            consultingSection.add(itemRow("doc.ledger.consultings",
                    "19. キャリアコンサルティングの日と内容", "未実施", true));
        } else {
            for (DispatchLedgerData.Consulting consulting : data.consultings()) {
                consultingSection.add(itemRow("doc.ledger.consultings",
                        "19. キャリアコンサルティングの日と内容",
                        consultingValue(consulting), true));
            }
        }
        sections.add(section("doc.section.consulting", consultingSection));

        // 項目20・21: 雇用安定措置の希望の聴取と内容
        List<Row> stabilitySection = new ArrayList<>();
        if (data.hearings().isEmpty()) {
            stabilitySection.add(itemRow("doc.ledger.hearings",
                    "20. 雇用安定措置の希望の聴取", "未実施", true));
        } else {
            for (DispatchLedgerData.Hearing hearing : data.hearings()) {
                stabilitySection.add(itemRow("doc.ledger.hearings",
                        "20. 雇用安定措置の希望の聴取", hearingValue(hearing), true));
            }
        }
        if (data.measures().isEmpty()) {
            stabilitySection.add(itemRow("doc.ledger.measures", "21. 雇用安定措置の内容",
                    "未実施", true));
        } else {
            for (DispatchLedgerData.Measure measure : data.measures()) {
                stabilitySection.add(itemRow("doc.ledger.measures", "21. 雇用安定措置の内容",
                        measureValue(measure), true));
            }
        }
        sections.add(section("doc.section.stability", stabilitySection));

        // 保存期限（派遣終了から3年、継続・労働契約終了との遅い方）
        sections.add(section("doc.section.retention", List.of(
                itemRow("cpp.retentionDueDate", "保存期限", retentionValue(s, data), false))));

        // 就業実績の月表（確定した月の日ごとの記録）
        sections.addAll(workActualSections(data));
        return mask(sections, maskLevel);
    }

    /** 台帳の項目行。項目名は法令の言い方で日本語固定（画面の言語で変えない）。 */
    private Row itemRow(String labelKey, String label, String value, boolean sensitive) {
        return new Row(labelKey, value, sensitive, !sensitive, label);
    }

    private String organizationValue(ContractComplianceSnapshot s) {
        List<String> parts = new ArrayList<>();
        if (s.getWorkplaceDepartment() != null && !s.getWorkplaceDepartment().isBlank()) {
            parts.add(s.getWorkplaceDepartment().trim());
        }
        if (s.getOrganizationUnit() != null && !s.getOrganizationUnit().isBlank()
                && !parts.contains(s.getOrganizationUnit().trim())) {
            parts.add(s.getOrganizationUnit().trim());
        }
        if (s.getOrganizationHeadTitle() != null && !s.getOrganizationHeadTitle().isBlank()) {
            parts.add("組織単位の長の職名：" + s.getOrganizationHeadTitle().trim());
        }
        return parts.isEmpty() ? null : String.join("／", parts);
    }

    private String responsibilityValue(ContractComplianceSnapshot s) {
        if (s.getResponsibilityLevel() == null || s.getResponsibilityLevel().isBlank()) {
            return s.getResponsibilityDetail();
        }
        return s.getResponsibilityDetail() == null || s.getResponsibilityDetail().isBlank()
                ? s.getResponsibilityLevel()
                : s.getResponsibilityLevel() + "（" + s.getResponsibilityDetail().trim() + "）";
    }

    private String complaintValue(DispatchLedgerData.Complaint complaint) {
        StringBuilder value = new StringBuilder();
        value.append("受けた日：").append(complaint.receivedAt() == null ? "未登録"
                : complaint.receivedAt().format(DATE));
        if (complaint.complaintType() != null) {
            value.append("／申出先：").append(
                    "CLIENT".equals(complaint.complaintType()) ? "派遣先" : "派遣元");
        }
        appendPart(value, "内容", complaint.content());
        if (complaint.processedOn() != null) {
            value.append("／処理日：").append(complaint.processedOn().format(DATE));
        }
        appendPart(value, "処理の状況", complaint.action());
        appendPart(value, "結果", complaint.resolution());
        if (complaint.notifiedAt() != null) {
            value.append("／通知日：").append(complaint.notifiedAt().format(DATE));
        }
        if (!complaint.resolved()) {
            value.append("／処理中");
        }
        return value.toString();
    }

    private String trainingValue(DispatchLedgerData.Training training) {
        StringBuilder value = new StringBuilder();
        if (training.startedAt() != null) {
            value.append(training.startedAt().toLocalDate().format(DATE)).append(' ')
                    .append(String.format("%02d:%02d", training.startedAt().getHour(),
                            training.startedAt().getMinute()));
            if (training.endedAt() != null) {
                value.append("〜").append(String.format("%02d:%02d",
                        training.endedAt().getHour(), training.endedAt().getMinute()));
            }
        }
        if (training.minutes() != null) {
            value.append("（").append(training.minutes()).append("分）");
        }
        appendPart(value, "内容", training.content());
        if (training.method() != null) {
            value.append("／方法：").append("OJT".equals(training.method()) ? "OJT" : "OFF-JT");
        }
        if (training.category() != null) {
            value.append("／区分：").append(switch (training.category()) {
                case "CAREER_PLAN" -> "キャリアアップの計画に基づく訓練";
                case "SAFETY_HEALTH" -> "安全衛生教育";
                default -> "その他";
            });
        }
        if (Integer.valueOf(1).equals(training.paidFlag())) {
            value.append("／有給");
        }
        if (Integer.valueOf(1).equals(training.freeFlag())) {
            value.append("／無償");
        }
        if (Integer.valueOf(1).equals(training.atHiringFlag())) {
            value.append("／入職時");
        }
        return value.toString();
    }

    private String consultingValue(DispatchLedgerData.Consulting consulting) {
        StringBuilder value = new StringBuilder();
        value.append(consulting.consultingDate() == null ? "未登録"
                : consulting.consultingDate().format(DATE));
        if (consulting.requestedOn() != null) {
            value.append("／希望を受けた日：").append(consulting.requestedOn().format(DATE));
        }
        appendPart(value, "担当", consulting.consultantName());
        appendPart(value, "方法", consulting.method());
        appendPart(value, "内容", consulting.content());
        return value.toString();
    }

    private String hearingValue(DispatchLedgerData.Hearing hearing) {
        StringBuilder value = new StringBuilder();
        value.append(hearing.hearingOn() == null ? "未登録" : hearing.hearingOn().format(DATE));
        appendPart(value, "希望の内容", hearing.content());
        if (hearing.expectedPeriodBand() != null) {
            value.append("／見込みの期間の区分：").append(hearing.expectedPeriodBand());
        }
        return value.toString();
    }

    private String measureValue(DispatchLedgerData.Measure measure) {
        StringBuilder value = new StringBuilder();
        value.append(measure.implementedOn() == null ? "未登録"
                : measure.implementedOn().format(DATE));
        if (measure.measureType() != null) {
            value.append("／").append(switch (measure.measureType()) {
                case "DIRECT_HIRE_REQUEST" -> "1号 派遣先への直接雇用の依頼";
                case "NEW_DISPATCH_DESTINATION" -> "2号 新しい派遣先の提供";
                case "INDEFINITE_EMPLOYMENT_SOURCE" -> "3号 派遣元での無期雇用";
                case "CONTINUED_EMPLOYMENT_TRAINING" -> "4号 雇用を続けたままの教育訓練";
                case "PLANNED_INTRODUCTION_DISPATCH" -> "4号 紹介予定派遣";
                default -> "4号 その他";
            });
        }
        appendPart(value, "内容", measure.action());
        appendPart(value, "結果", measure.outcome());
        if (measure.clientAccepted() != null) {
            value.append("／派遣先の直接雇用の受入れ：")
                    .append(Integer.valueOf(1).equals(measure.clientAccepted()) ? "有" : "無");
        }
        if (measure.requestAt() != null) {
            value.append("／依頼日：").append(measure.requestAt().format(DATE));
        }
        appendPart(value, "依頼の方法", measure.requestMethod());
        if (measure.responseAt() != null) {
            value.append("／回答日：").append(measure.responseAt().format(DATE));
        }
        appendPart(value, "回答の内容", measure.responseContent());
        return value.toString();
    }

    private void appendPart(StringBuilder value, String label, String part) {
        if (part != null && !part.isBlank()) {
            if (!value.isEmpty()) {
                value.append("／");
            }
            value.append(label).append("：").append(part.trim());
        }
    }

    /** 項目16。対象外ならその旨と根拠、対象なら該当なしと抵触日を出す。 */
    private List<Row> ledgerLimitationRows(ContractComplianceSnapshot s,
                                           com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        LimitationExemptionType type = LimitationExemptionType.fromCode(s.getLimitationExemptionType());
        String reason = type != null ? type.labelJa() : null;
        String basis = s.getLimitationExemptionBasis();
        List<Row> rows = new ArrayList<>();
        if (reason != null) {
            rows.add(itemRow("cpp.limitationExemptionType",
                    "16. 期間制限の無い派遣である旨と根拠",
                    "期間制限の対象外（" + reason + "）"
                            + (basis == null || basis.isBlank() ? "" : "／根拠：" + basis.trim()),
                    true));
            rows.add(row("cpp.workplaceLimitationDate", "期間制限の対象外（" + reason + "）", false));
            rows.add(row("cpp.organizationLimitationDate", "期間制限の対象外（" + reason + "）", false));
            rows.add(row("cpp.limitationExemptionBasis", basis, true));
            return rows;
        }
        rows.add(itemRow("cpp.limitationExemptionType", "16. 期間制限の無い派遣である旨と根拠",
                "該当なし（期間制限を受ける派遣）", true));
        rows.add(row("cpp.workplaceLimitationDate", date(s.getWorkplaceLimitationDate()), false));
        rows.add(row("cpp.organizationLimitationDate", date(s.getOrganizationLimitationDate()), false));
        return rows;
    }

    /** 項目17。届け出た後は「有（提出済み）」、無ければ理由と提出予定日を出す。 */
    private List<Row> ledgerInsuranceRows(ContractComplianceSnapshot s,
                                          com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Row> rows = new ArrayList<>();
        rows.add(itemRow("cpp.healthInsuranceStatus", "17. 健康保険の資格取得届の有無",
                ledgerInsuranceValue(worker != null ? worker.getHealthInsuranceStatus()
                                : s.getHealthInsuranceStatus(),
                        worker != null ? worker.getHealthInsuranceMissingReason()
                                : s.getHealthInsuranceMissingReason(),
                        worker != null ? worker.getHealthInsuranceExpectedDate()
                                : s.getHealthInsuranceExpectedDate()), true));
        rows.add(itemRow("cpp.pensionInsuranceStatus", "17. 厚生年金保険の資格取得届の有無",
                ledgerInsuranceValue(worker != null ? worker.getPensionInsuranceStatus()
                                : s.getPensionInsuranceStatus(),
                        worker != null ? worker.getPensionInsuranceMissingReason()
                                : s.getPensionInsuranceMissingReason(),
                        worker != null ? worker.getPensionInsuranceExpectedDate()
                                : s.getPensionInsuranceExpectedDate()), true));
        rows.add(itemRow("cpp.employmentInsuranceStatus", "17. 雇用保険の資格取得届の有無",
                ledgerInsuranceValue(worker != null ? worker.getEmploymentInsuranceStatus()
                                : s.getEmploymentInsuranceStatus(),
                        worker != null ? worker.getEmploymentInsuranceMissingReason()
                                : s.getEmploymentInsuranceMissingReason(),
                        worker != null ? worker.getEmploymentInsuranceExpectedDate()
                                : s.getEmploymentInsuranceExpectedDate()), true));
        // 理由・提出予定日は単独の行でも出す（画面の項目名と対応させる）。
        if (worker != null) {
            rows.add(row("cpp.healthInsuranceMissingReason", worker.getHealthInsuranceMissingReason(), true));
            rows.add(row("cpp.healthInsuranceExpectedDate", date(worker.getHealthInsuranceExpectedDate()), true));
            rows.add(row("cpp.pensionInsuranceMissingReason", worker.getPensionInsuranceMissingReason(), true));
            rows.add(row("cpp.pensionInsuranceExpectedDate", date(worker.getPensionInsuranceExpectedDate()), true));
            rows.add(row("cpp.employmentInsuranceMissingReason", worker.getEmploymentInsuranceMissingReason(), true));
            rows.add(row("cpp.employmentInsuranceExpectedDate", date(worker.getEmploymentInsuranceExpectedDate()), true));
        }
        return rows;
    }

    private String ledgerInsuranceValue(String status, String missingReason,
                                        LocalDate expectedDate) {
        if (status == null || status.isBlank()) {
            return null;
        }
        if (InsuranceSubmissionStatus.SUBMITTED.equals(status)) {
            return "有（提出済み）";
        }
        if (InsuranceSubmissionStatus.NOT_SUBMITTED.equals(status)) {
            StringBuilder value = new StringBuilder("無（未提出");
            if (missingReason != null && !missingReason.isBlank()) {
                value.append("、理由：").append(missingReason.trim());
            }
            if (expectedDate != null) {
                value.append("、提出予定日：").append(date(expectedDate));
            }
            return value.append("）").toString();
        }
        return "未確認";
    }

    /** 保存期限の印字値。派遣中はその旨、継続と労働契約終了の遅い方を分かるように出す。 */
    private String retentionValue(ContractComplianceSnapshot s, DispatchLedgerData data) {
        DispatchLedgerRetention.Result retention = data.retention();
        if (retention == null) {
            return s.getRetentionDueDate() == null ? null : date(s.getRetentionDueDate());
        }
        if (retention.ongoingDispatch()) {
            return "派遣中（派遣の終了日から3年）";
        }
        StringBuilder value = new StringBuilder();
        if (retention.dueDate() != null) {
            value.append(retention.dueDate().format(DATE));
        }
        if (retention.chainEndDate() != null) {
            value.append("（派遣終了日：").append(retention.chainEndDate().format(DATE));
            if (retention.continued()) {
                value.append("、同じ事業所・組織単位で3か月以内の次の派遣があるため継続");
            }
            value.append("）");
        }
        if (retention.employmentDueDate() != null) {
            value.append("／教育訓練・相談の記録は労働契約の終了日から3年（")
                    .append(retention.employmentDueDate().format(DATE)).append("）と遅い方");
        } else if (retention.retentionUntil() == null && retention.dueDate() != null) {
            value.append("／教育訓練・相談の記録は労働契約の終了日から3年と遅い方"
                    + "（労働契約が続いているため未確定）");
        }
        return value.toString();
    }

    /**
     * 就業実績の月表。確定した月の日ごとの記録を月ごとに表で付け、
     * 予定と違う日には印を付ける。記録が無い月はその旨を出し、合計を作り出さない。
     */
    private List<Section> workActualSections(DispatchLedgerData data) {
        List<Section> sections = new ArrayList<>();
        if (data.workMonths().isEmpty()) {
            sections.add(section("doc.section.workActuals", List.of(
                    itemRow("doc.ledger.workActuals", "就業実績",
                            "就業実績の記録がありません", false))));
            return sections;
        }
        boolean first = true;
        for (DispatchLedgerData.WorkMonth month : data.workMonths()) {
            String monthLabel = month.month().getYear() + "年" + month.month().getMonthValue() + "月";
            String title = (first ? "就業実績 " : "") + monthLabel;
            first = false;
            if (!month.recorded()) {
                sections.add(section(title, List.of(
                        itemRow("doc.ledger.workActuals", monthLabel + "の就業実績",
                                "就業実績の記録がありません", false))));
                continue;
            }
            List<List<String>> tableRows = new ArrayList<>();
            for (DispatchLedgerData.WorkDay day : month.days()) {
                tableRows.add(List.of(
                        day.workDate() == null ? "" : day.workDate().format(DATE),
                        day.startTime() == null ? "" : timeLabel(day.startTime()),
                        day.endTime() == null ? ""
                                : (day.endNextDay() ? "翌" : "") + timeLabel(day.endTime()),
                        day.breakMinutes() + "分",
                        durationLabel(day.workedMinutes()),
                        day.differsFromPlan() ? "※予定と異なる" : ""));
            }
            String total = "合計 " + durationLabel(month.totalWorkedMinutes());
            if (month.reportTotalMinutes() != null
                    && month.reportTotalMinutes() != month.totalWorkedMinutes()) {
                total += "（作業報告書の合計 " + durationLabel(month.reportTotalMinutes()) + "）";
            }
            tableRows.add(List.of(total, "", "", "", durationLabel(month.totalWorkedMinutes()), ""));
            sections.add(new Section(title, List.of(),
                    List.of("doc.ledger.workDate", "cpp.workStartMinute", "cpp.workEndMinute",
                            "doc.ledger.breakMinutes", "doc.ledger.workedTime",
                            "doc.ledger.planDifference"),
                    tableRows));
        }
        return sections;
    }

    private String timeLabel(java.time.LocalTime time) {
        return String.format("%d:%02d", time.getHour(), time.getMinute());
    }

    private String durationLabel(int minutes) {
        return (minutes / 60) + "時間" + String.format("%02d", Math.abs(minutes % 60)) + "分";
    }

    /**
     * 個別契約書（派遣法26条、#1024）。
     * 派遣先の会社名・許可番号・契約番号と契約日・就業場所の電話・組織単位・
     * 安全衛生・責任者の部署と役職と電話・苦情の処理と連携・解除時の措置・
     * 紛争を防ぐ措置・協定対象と無期／60歳以上の限定・日と年の時間外・
     * 期間制限を受けない業務の根拠を出す。準委任の項目は出さない。
     */
    private List<Section> individualContract(ContractComplianceSnapshot s, String maskLevel,
                                             com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Section> sections = new ArrayList<>();
        sections.add(section("doc.section.contract", List.of(
                row("doc.contractNo", s.getContractNo(), false),
                row("doc.contractDate", date(s.getContractDate()), false),
                row("doc.customerName", s.getCustomerName(), false))));
        sections.add(section("doc.section.dispatchFrom", partyRows(s)));
        sections.add(section("doc.section.workplace", workplaceRows(s)));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("cpp.responsibilityLevel", s.getResponsibilityLevel(), false),
                row("cpp.responsibilityDetail", s.getResponsibilityDetail(), false),
                row("cpp.statutoryJobFlag", statutoryJobValue(s), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false),
                row("cpp.dispatchHeadcount",
                        s.getDispatchHeadcount() == null ? null
                                : String.valueOf(s.getDispatchHeadcount()), false))));
        sections.add(section("doc.section.worktime", worktimeRows(s, true)));
        sections.add(section("doc.section.responsible", responsibleRows(s)));
        sections.add(section("doc.section.safety", List.of(
                row("cpp.safetyResponsibilityDetail", s.getSafetyResponsibilityDetail(), false),
                row("cpp.safetyRuleReference", s.getSafetyRuleReference(), false))));
        sections.add(section("doc.section.complaint", complaintRows(s)));
        sections.add(section("doc.section.stability", List.of(
                row("cpp.contractTerminationStabilityDetail",
                        s.getContractTerminationStabilityDetail(), true),
                row("cpp.disputePreventionDetail", s.getDisputePreventionDetail(), true),
                row("cpp.employmentStabilityPreference", s.getEmploymentStabilityPreference(), true))));
        sections.add(section("doc.section.limitation", limitationRows(s, true)));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true),
                row("cpp.dispatchFeeCurrency", s.getDispatchFeeCurrency(), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true),
                row("cpp.benefitsProvidedFlag", flag(s.getBenefitsProvidedFlag()), true),
                row("cpp.agreementTargetFlag", agreementTargetLabel(s.getAgreementTargetFlag()), false),
                row("cpp.agreementTargetOnlyFlag", limitLabel(s.getAgreementTargetOnlyFlag()), false),
                row("cpp.indefiniteOrOver60OnlyFlag",
                        limitLabel(s.getIndefiniteOrOver60OnlyFlag()), false),
                managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(s.getTreatmentScheme())))));
        return mask(sections, maskLevel);
    }

    // ===== 3帳票共通の行（#1024） =====

    /** 派遣元の行（名称・住所・代表者・事業所・許可番号）。 */
    private List<Row> partyRows(ContractComplianceSnapshot s) {
        return List.of(
                row("doc.party.name", s.getPartyName(), false),
                row("doc.party.address", s.getPartyAddress(), false),
                row("doc.party.representative", s.getPartyRepresentative(), false),
                row("doc.dispatchOfficeName", s.getDispatchOfficeName(), false),
                row("doc.dispatchLicenseNumber", s.getDispatchLicenseNumber(), false));
    }

    /** 派遣先（顧客の会社名）と就業場所を分けて出す行。 */
    private List<Row> dispatchToRows(ContractComplianceSnapshot s) {
        List<Row> rows = new ArrayList<>();
        rows.add(row("doc.customerName", s.getCustomerName(), false));
        rows.addAll(workplaceRows(s));
        return rows;
    }

    /** 就業場所の行（事業所の名称・所在地・電話・組織単位・組織単位の長の職名）。 */
    private List<Row> workplaceRows(ContractComplianceSnapshot s) {
        return List.of(
                row("doc.workplaceName", s.getWorkplaceName(), false),
                row("doc.workplaceAddress", s.getWorkplaceAddress(), false),
                row("doc.workplacePhone", s.getWorkplacePhone(), false),
                row("doc.organizationUnit", s.getOrganizationUnit(), false),
                row("doc.organizationHeadTitle", s.getOrganizationHeadTitle(), false));
    }

    /**
     * 就業時間の行。終業が翌日なら「翌6:00」と出し、休憩は複数件と合計を出す。
     * 休憩の印字値は snapshot に固定したものを使い、旧snapshotでは1件の値から作る。
     */
    private List<Row> worktimeRows(ContractComplianceSnapshot s, boolean includeHoliday) {
        List<Row> rows = new ArrayList<>();
        rows.add(row("cpp.workStartMinute", minutes(s.getWorkStartMinute()), false));
        rows.add(row("cpp.workEndMinute", workEndValue(s), false));
        rows.add(row("doc.breakDetails", breakValue(s), false));
        rows.add(row("cpp.workDayCode", s.getWorkDayCode(), false));
        if (includeHoliday) {
            rows.add(row("cpp.holidayCalendarCode", s.getHolidayCalendarCode(), false));
        }
        rows.add(row("cpp.overtimeDailyLimit", hours(s.getOvertimeDailyLimit()), false));
        rows.add(row("cpp.overtimeMonthlyLimit", hours(s.getOvertimeMonthlyLimit()), false));
        rows.add(row("cpp.overtimeYearlyLimit", hours(s.getOvertimeYearlyLimit()), false));
        return rows;
    }

    /** 終業時刻（翌日なら「翌」を付ける）。 */
    private String workEndValue(ContractComplianceSnapshot s) {
        String end = minutes(s.getWorkEndMinute());
        if (end == null) {
            return null;
        }
        return Integer.valueOf(1).equals(s.getWorkSpanNextDayFlag())
                ? "翌" + end.replaceFirst("^0", "") : end;
    }

    /** 休憩の印字値。snapshotの固定値が無ければ旧1件の開始・終了から作る。 */
    private String breakValue(ContractComplianceSnapshot s) {
        if (s.getBreakDetailsSnapshot() != null && !s.getBreakDetailsSnapshot().isBlank()) {
            return s.getBreakDetailsSnapshot();
        }
        if (s.getBreakStartMinute() == null || s.getBreakEndMinute() == null) {
            return null;
        }
        return ComplianceBreaks.format(
                ComplianceBreaks.fromLegacy(s.getBreakStartMinute(), s.getBreakEndMinute()));
    }

    /** 指揮命令者・派遣先責任者・派遣元責任者（部署・役職・氏名・電話）。 */
    private List<Row> responsibleRows(ContractComplianceSnapshot s) {
        return List.of(
                row("cpp.commandPersonName", personValue(s.getCommandPersonDepartment(),
                        s.getCommandPersonTitle(), s.getCommandPersonName(),
                        s.getCommandPersonPhone()), false),
                row("cpp.clientResponsibleName", personValue(s.getClientResponsibleDepartment(),
                        s.getClientResponsibleTitle(), s.getClientResponsibleName(),
                        s.getClientResponsiblePhone()), false),
                row("cpp.dispatchResponsibleName", personValue(s.getDispatchResponsibleDepartment(),
                        s.getDispatchResponsibleTitle(), s.getDispatchResponsibleName(),
                        s.getDispatchResponsiblePhone()), false));
    }

    /** 苦情の申出先（両方）と、苦情の処理の方法と連携。 */
    private List<Row> complaintRows(ContractComplianceSnapshot s) {
        return List.of(
                row("cpp.sourceComplaintContactName", personValue(
                        s.getSourceComplaintContactDepartment(), s.getSourceComplaintContactTitle(),
                        s.getSourceComplaintContactName(), s.getSourceComplaintContactPhone()), true),
                row("cpp.clientComplaintContactName", personValue(
                        s.getClientComplaintContactDepartment(), s.getClientComplaintContactTitle(),
                        s.getClientComplaintContactName(), s.getClientComplaintContactPhone()), true),
                row("cpp.complaintHandlingDetail", s.getComplaintHandlingDetail(), true));
    }

    /** 人の印字値（部署 役職 氏名（電話：…））。値が無い部分は出さない。 */
    private String personValue(String department, String title, String name, String phone) {
        List<String> parts = new ArrayList<>();
        for (String part : new String[]{department, title, name}) {
            if (part != null && !part.isBlank()) {
                parts.add(part.trim());
            }
        }
        String joined = String.join(" ", parts);
        if (phone != null && !phone.isBlank()) {
            joined = joined.isEmpty() ? "電話：" + phone.trim()
                    : joined + "（電話：" + phone.trim() + "）";
        }
        return joined.isEmpty() ? null : joined;
    }

    /**
     * 派遣先通知書の派遣労働者の行（氏名・性別・年齢区分・協定対象・無期／有期・60歳以上）。
     * 45歳以上はその旨、18歳未満は年齢を出す（年齢区分の値そのもの）。
     */
    private List<Row> noticeWorkerRows(ContractComplianceSnapshot s, String engineerName,
                                       com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                       boolean preview) {
        String name = worker != null && worker.getWorkerName() != null
                ? worker.getWorkerName() : engineerName;
        List<Row> rows = new ArrayList<>();
        rows.add(row("doc.workerName", unregistered(name, preview), true));
        rows.add(row("doc.workerGender",
                unregistered(worker == null ? null : worker.getGender(), preview), true));
        rows.add(row("doc.workerAgeBand",
                unregistered(ageBandValue(worker == null ? null : worker.getAgeBand()), preview), true));
        rows.add(row("cpp.agreementTargetFlag", agreementTargetLabel(s.getAgreementTargetFlag()), false));
        rows.add(row("doc.workerEmploymentTerm", unregistered(
                employmentTermLabel(worker == null ? null : worker.getEmploymentTermType()), preview), true));
        rows.add(row("doc.workerEmploymentPeriod",
                unregistered(worker == null ? null : employmentPeriod(worker), preview), true));
        rows.add(row("doc.workerOver60", unregistered(
                over60Label(worker == null ? null : worker.getAgeOver60Flag()), preview), true));
        return rows;
    }

    /** 年齢区分の印字値（「その他」は45歳未満・18歳以上と分かるようにする）。 */
    private String ageBandValue(String ageBand) {
        if (ageBand == null) {
            return null;
        }
        return "その他".equals(ageBand) ? "45歳未満（18歳以上）" : ageBand;
    }

    private String over60Label(Integer flag) {
        if (flag == null) {
            return null;
        }
        return flag == 1 ? "60歳以上" : "60歳未満";
    }

    /** 限定の有無の印字値。 */
    private String limitLabel(Integer flag) {
        if (flag == null) {
            return null;
        }
        return flag == 1 ? "限る" : "限らない";
    }

    /** 政令業務の印字値。該当する場合は根拠、該当しない場合はその旨。 */
    private String statutoryJobValue(ContractComplianceSnapshot s) {
        if (s.getStatutoryJobFlag() == null) {
            return null;
        }
        if (Integer.valueOf(1).equals(s.getStatutoryJobFlag())) {
            return s.getStatutoryJobReference() == null || s.getStatutoryJobReference().isBlank()
                    ? "該当する" : "該当する（" + s.getStatutoryJobReference().trim() + "）";
        }
        return "該当しない";
    }

    /**
     * 保険3種の行（届出の有無と、無ければ理由と提出予定日）。
     * worker snapshot があればその現在値、無ければ profile snapshot の値を出す。
     * 自由入力の旧値は提出済みとも未提出とも決めず「未確認」と出す。
     */
    private List<Row> insuranceDetailRows(ContractComplianceSnapshot s,
                                          com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        if (worker == null) {
            return List.of(
                    row("cpp.healthInsuranceStatus", insuranceValue(s.getHealthInsuranceStatus(),
                            s.getHealthInsuranceMissingReason(), s.getHealthInsuranceExpectedDate()), true),
                    row("cpp.pensionInsuranceStatus", insuranceValue(s.getPensionInsuranceStatus(),
                            s.getPensionInsuranceMissingReason(), s.getPensionInsuranceExpectedDate()), true),
                    row("cpp.employmentInsuranceStatus", insuranceValue(s.getEmploymentInsuranceStatus(),
                            s.getEmploymentInsuranceMissingReason(),
                            s.getEmploymentInsuranceExpectedDate()), true),
                    row("doc.socialInsuranceReason", socialInsuranceReasonValue(s), true));
        }
        return List.of(
                row("cpp.healthInsuranceStatus", insuranceValue(worker.getHealthInsuranceStatus(),
                        worker.getHealthInsuranceMissingReason(),
                        worker.getHealthInsuranceExpectedDate()), true),
                row("cpp.pensionInsuranceStatus", insuranceValue(worker.getPensionInsuranceStatus(),
                        worker.getPensionInsuranceMissingReason(),
                        worker.getPensionInsuranceExpectedDate()), true),
                row("cpp.employmentInsuranceStatus", insuranceValue(worker.getEmploymentInsuranceStatus(),
                        worker.getEmploymentInsuranceMissingReason(),
                        worker.getEmploymentInsuranceExpectedDate()), true),
                row("doc.socialInsuranceReason", socialInsuranceReasonValue(s), true));
    }

    private String insuranceValue(String status, String missingReason, LocalDate expectedDate) {
        if (status == null || status.isBlank()) {
            return null;
        }
        if (InsuranceSubmissionStatus.SUBMITTED.equals(status)) {
            return "提出済み";
        }
        if (InsuranceSubmissionStatus.NOT_SUBMITTED.equals(status)) {
            StringBuilder value = new StringBuilder("未提出");
            if (missingReason != null && !missingReason.isBlank()) {
                value.append("（理由：").append(missingReason.trim());
                if (expectedDate != null) {
                    value.append("、提出予定日：").append(date(expectedDate));
                }
                value.append("）");
            } else if (expectedDate != null) {
                value.append("（提出予定日：").append(date(expectedDate)).append("）");
            }
            return value.toString();
        }
        return "未確認";
    }

    private String socialInsuranceReasonValue(ContractComplianceSnapshot s) {
        return s.getSocialInsuranceProcedureIncompleteReason() == null
                || s.getSocialInsuranceProcedureIncompleteReason().isBlank()
                ? "なし" : s.getSocialInsuranceProcedureIncompleteReason();
    }

    /**
     * 就業条件明示書の抵触日の行。対象外ならその旨と理由を出し、
     * 期間制限に反すると派遣先が労働契約を申し込んだとみなされる旨を必ず出す。
     */
    private List<Row> limitationRowsWithDeemedOffer(
            ContractComplianceSnapshot s,
            com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Row> rows = new ArrayList<>(limitationRows(s, true));
        rows.add(row("doc.deemedOffer",
                "派遣可能期間の制限に違反して労働者派遣が行われた場合、"
                        + "派遣先は派遣労働者に対して労働契約の申込みをしたものとみなされる", false));
        return rows;
    }

    private String hours(Integer value) {
        return value == null ? null : value + "時間";
    }

    /**
     * 抵触日の行（#1025）。対象外なら日付の代わりに「期間制限の対象外（理由）」と根拠を出す。
     * 対象外の判定は snapshot の理由コードだけを見る（生成時に LimitationDateService の判定を固定した値）。
     * 判定の基準日は worker snapshot の無期・60歳以上と同じ生成日（派遣期間の外なら端の日）なので、
     * 「無期雇用」と抵触日が同じ帳票に並ばない（#1518）。
     */
    private List<Row> limitationRows(ContractComplianceSnapshot s, boolean detailed) {
        LimitationExemptionType type = LimitationExemptionType.fromCode(s.getLimitationExemptionType());
        String reason = type != null ? type.labelJa() : null;
        String basis = s.getLimitationExemptionBasis();
        List<Row> rows = new ArrayList<>();
        if (reason != null) {
            String exempt = "期間制限の対象外（" + reason + "）";
            rows.add(row("cpp.workplaceLimitationDate", exempt, false));
            rows.add(row("cpp.organizationLimitationDate", exempt, false));
            rows.add(row("cpp.limitationExemptionType", reason, true));
            if (detailed) {
                rows.add(row("cpp.limitationExemptionDetail", s.getLimitationExemptionDetail(), true));
            }
            rows.add(row("cpp.limitationExemptionBasis", basis, true));
            if (detailed) {
                rows.add(row("cpp.limitationExemptionFrom", date(s.getLimitationExemptionFrom()), true));
                rows.add(row("cpp.limitationExemptionTo", date(s.getLimitationExemptionTo()), true));
            }
            return rows;
        }
        rows.add(row("cpp.workplaceLimitationDate", date(s.getWorkplaceLimitationDate()), false));
        rows.add(row("cpp.organizationLimitationDate", date(s.getOrganizationLimitationDate()), false));
        rows.add(row("cpp.limitationExemptionType",
                LimitationExemptionType.labelJaOf(s.getLimitationExemptionType()), true));
        if (detailed) {
            rows.add(row("cpp.limitationExemptionDetail", s.getLimitationExemptionDetail(), true));
        }
        rows.add(row("cpp.limitationExemptionBasis", s.getLimitationExemptionBasis(), true));
        if (detailed) {
            rows.add(row("cpp.limitationExemptionFrom", date(s.getLimitationExemptionFrom()), true));
            rows.add(row("cpp.limitationExemptionTo", date(s.getLimitationExemptionTo()), true));
        }
        return rows;
    }

    /** 無期／有期の印字値。旧行の日本語の値はそのまま出す。 */
    private String employmentTermLabel(String termType) {
        if (termType == null) {
            return null;
        }
        return switch (termType) {
            case com.ses.entity.EngineerDispatchEmployment.TERM_INDEFINITE -> "無期";
            case com.ses.entity.EngineerDispatchEmployment.TERM_FIXED_TERM -> "有期";
            default -> termType;
        };
    }

    /** 雇用契約期間の印字値。無期は開始日だけ、有期は開始〜終了。 */
    private String employmentPeriod(com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        if (worker.getEmploymentFrom() == null) {
            return null;
        }
        if (worker.getEmploymentTo() == null) {
            return worker.getEmploymentFrom().format(DATE) + " 〜";
        }
        return period(worker.getEmploymentFrom(), worker.getEmploymentTo());
    }

    /** プレビューで値が無い所は「未登録」と出す（本番帳票では空のまま。生成自体を止めるため）。 */
    private String unregistered(String value, boolean preview) {
        if (preview && (value == null || value.isBlank())) {
            return "未登録";
        }
        return value;
    }

    // ===== 明示書（#1026） =====

    /** 雇入れ時の明示（31条の2第2項）: 昇給・退職手当・賞与の有無、協定対象か否かと有効期間の末日、苦情の処理、説明を求められる旨。 */
    private List<Section> hiringTreatmentStatement(TreatmentStatementData t, String maskLevel) {
        List<Row> rows = new ArrayList<>();
        rows.add(row("doc.workerName", t == null ? null : t.workerName(), true));
        rows.add(row("doc.employerName", t == null ? null : t.employerName(), false));
        rows.add(row("doc.treatment.salaryRaise", presence(t == null ? null : t.salaryRaiseFlag()), true));
        rows.add(row("doc.treatment.retirementAllowance", presence(t == null ? null : t.retirementAllowanceFlag()), true));
        rows.add(row("doc.treatment.bonus", presence(t == null ? null : t.bonusFlag()), true));
        rows.add(row("doc.treatment.agreementTarget", agreementTargetLabel(t == null ? null : t.agreementTargetFlag()), false));
        if (t != null && Integer.valueOf(1).equals(t.agreementTargetFlag())) {
            rows.add(managerRow("doc.treatment.agreementValidTo", date(t.agreementValidTo())));
        }
        rows.add(row("doc.treatment.complaintHandling", t == null ? null : t.complaintHandlingDetail(), true));
        rows.add(explanationRightRow());
        rows.add(row("doc.treatment.explanationContact", t == null ? null : t.explanationContactDetail(), true));
        return mask(List.of(section("doc.section.treatment", rows)), maskLevel);
    }

    /**
     * 派遣時の明示（31条の2第3項）。
     * 均等・均衡方式: 賃金の決定、休暇、昇給・退職手当・賞与の有無、協定対象か否か、説明を求められる旨。
     * 協定方式: 協定対象か否か（と有効期間の末日）と説明を求められる旨。
     */
    private List<Section> dispatchTreatmentStatement(ContractComplianceSnapshot s,
                                                     TreatmentStatementData t, String maskLevel) {
        String scheme = t != null && t.treatmentScheme() != null
                ? t.treatmentScheme() : (s == null ? null : s.getTreatmentScheme());
        Integer agreementTarget = t != null && t.agreementTargetFlag() != null
                ? t.agreementTargetFlag() : (s == null ? null : s.getAgreementTargetFlag());
        LocalDate agreementValidTo = t != null && t.agreementValidTo() != null
                ? t.agreementValidTo() : (s == null ? null : s.getLaborAgreementValidTo());
        List<Row> rows = new ArrayList<>();
        rows.add(row("doc.workerName", t == null ? null : t.workerName(), true));
        rows.add(managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(scheme)));
        if (TreatmentScheme.CLIENT_EQUAL_BALANCED.equals(scheme)) {
            rows.add(row("doc.treatment.wageDetermination", t == null ? null : t.wageDeterminationDetail(), true));
            rows.add(row("doc.treatment.leave", t == null ? null : t.leaveDetail(), true));
            rows.add(row("doc.treatment.salaryRaise", presence(t == null ? null : t.salaryRaiseFlag()), true));
            rows.add(row("doc.treatment.retirementAllowance", presence(t == null ? null : t.retirementAllowanceFlag()), true));
            rows.add(row("doc.treatment.bonus", presence(t == null ? null : t.bonusFlag()), true));
        }
        rows.add(row("doc.treatment.agreementTarget", agreementTargetLabel(agreementTarget), false));
        if (Integer.valueOf(1).equals(agreementTarget)) {
            rows.add(managerRow("doc.treatment.agreementValidTo", date(agreementValidTo)));
        }
        rows.add(explanationRightRow());
        rows.add(row("doc.treatment.explanationContact", t == null ? null : t.explanationContactDetail(), true));
        return mask(List.of(section("doc.section.treatment", rows)), maskLevel);
    }


    // ===== 労働条件通知書（#1258 MR-05） =====

    /**
     * 労働条件通知書の内容（一般用・派遣用）。値は確定した台帳の版だけから作り、
     * 使わない選択肢も消さずに、選んだものへ○を付けて出す（国の様式と同じ形）。
     * 2024年4月の項目（就業場所・業務の変更の範囲、更新の上限、無期転換）と、
     * 2026年10月の項目（説明を求められる旨。派遣用は必ず、一般用は短時間・有期のとき）を出す。
     * PDFは日本語に固定する。
     */
    public Content buildLaborConditionNotice(com.ses.entity.LaborCondition c,
                                             java.util.List<com.ses.entity.LaborConditionAllowance> allowances,
                                             String workerName, String employerName,
                                             String employerAddress, String formType,
                                             boolean explanationRightRequired, boolean sample) {
        boolean dispatch = "DISPATCH".equals(formType);
        List<Section> sections = new ArrayList<>();

        List<Row> head = new ArrayList<>();
        if (sample) {
            head.add(noticeRow("見本", "社労士の確認前の見本です"));
        }
        head.add(noticeRow("労働者氏名", workerName));
        head.add(noticeRow("用紙", dispatch ? "派遣労働者用" : "一般労働者用"));
        head.add(noticeRow("労働契約を結ぶ日", date(c.getContractConclusionDate())));
        sections.add(new Section("労働条件通知書", head));

        List<Row> period = new ArrayList<>();
        period.add(noticeRow("契約期間の定め",
                choice("有期", com.ses.entity.LaborCondition.TERM_FIXED.equals(c.getTermType()))
                        + "／" + choice("無期", com.ses.entity.LaborCondition.TERM_INDEFINITE.equals(c.getTermType()))));
        period.add(noticeRow("契約期間", c.getContractEndDate() == null
                && c.getContractStartDate() != null
                ? c.getContractStartDate().format(DATE) + " 〜"
                : period(c.getContractStartDate(), c.getContractEndDate())));
        period.add(noticeRow("通算契約期間の開始日", date(c.getContinuousStartDate())));
        period.add(noticeRow("試用期間", presenceDetail(c.getProbationFlag(), c.getProbationDetail())));
        period.add(noticeRow("契約の更新の有無",
                choice("自動的に更新する", "AUTOMATIC".equals(c.getRenewalType())) + "／"
                        + choice("更新する場合があり得る", "POSSIBLE".equals(c.getRenewalType())) + "／"
                        + choice("契約の更新はしない", "NONE".equals(c.getRenewalType())) + "／"
                        + choice("その他", "OTHER".equals(c.getRenewalType()))));
        period.add(noticeRow("契約の更新は次の基準により判断する", c.getRenewalCriteria()));
        period.add(noticeRow("更新上限の有無",
                choice("無", "NONE".equals(c.getRenewalLimitType()))
                        + "／" + choice("有", c.getRenewalLimitType() != null
                        && !"NONE".equals(c.getRenewalLimitType()))));
        period.add(noticeRow("更新上限の内容", renewalLimitValue(c)));
        period.add(noticeRow("無期転換申込みの機会", c.getConversionOpportunityDetail()));
        period.add(noticeRow("無期転換後の労働条件の変更の有無",
                presenceDetail(c.getConversionConditionChangeFlag(), c.getConversionConditionDetail())));
        period.add(noticeRow("有期労働契約の特例",
                choice("高度専門職", "HIGHLY_SKILLED".equals(c.getSpecialExceptionType())) + "／"
                        + choice("定年後再雇用", "POST_RETIREMENT".equals(c.getSpecialExceptionType()))
                        + "／" + choice("該当なし", "NONE".equals(c.getSpecialExceptionType()))
                        + (c.getSpecialExceptionDetail() == null ? ""
                        : "（" + c.getSpecialExceptionDetail() + "）")));
        sections.add(new Section("契約期間等", period));

        List<Row> place = new ArrayList<>();
        place.add(noticeRow("就業の場所（雇入れ直後）", c.getWorkplaceInitial()));
        place.add(noticeRow("就業の場所（変更の範囲）", c.getWorkplaceScope()));
        place.add(noticeRow("従事すべき業務の内容（雇入れ直後）", c.getJobInitial()));
        place.add(noticeRow("従事すべき業務の内容（変更の範囲）", c.getJobScope()));
        sections.add(new Section("就業の場所・業務", place));

        List<Row> hours = new ArrayList<>();
        hours.add(noticeRow("始業・終業の時刻",
                join(c.getWorkStartTime(), "〜", c.getWorkEndTime())));
        hours.add(noticeRow("休憩時間", c.getBreakMinutes() == null ? c.getBreakDetail()
                : c.getBreakMinutes() + "分"
                + (c.getBreakDetail() == null ? "" : "（" + c.getBreakDetail() + "）")));
        hours.add(noticeRow("労働時間制",
                choice("固定時間制", "FIXED".equals(c.getWorkStyle())) + "／"
                        + choice("変形労働時間制", "VARIABLE".equals(c.getWorkStyle())) + "／"
                        + choice("フレックスタイム制", "FLEX".equals(c.getWorkStyle())) + "／"
                        + choice("みなし労働時間制", "DEEMED".equals(c.getWorkStyle())) + "／"
                        + choice("裁量労働制", "DISCRETIONARY".equals(c.getWorkStyle())) + "／"
                        + choice("交替制", "SHIFT".equals(c.getWorkStyle()))));
        hours.add(noticeRow("1週間の所定労働時間",
                c.getWeeklyScheduledHours() == null ? null
                        : c.getWeeklyScheduledHours().stripTrailingZeros().toPlainString() + "時間"));
        hours.add(noticeRow("所定労働時間を超える労働の有無",
                presenceDetail(c.getOvertimeFlag(), c.getOvertimeDetail())));
        hours.add(noticeRow("休日", c.getHolidaysDetail()));
        hours.add(noticeRow("休暇", c.getLeaveDetail()));
        sections.add(new Section("労働時間等", hours));

        List<Row> wage = new ArrayList<>();
        wage.add(noticeRow("基本賃金",
                choice("月給", "MONTHLY".equals(c.getWageType())) + "／"
                        + choice("日給", "DAILY".equals(c.getWageType())) + "／"
                        + choice("時間給", "HOURLY".equals(c.getWageType())) + "／"
                        + choice("年俸", "ANNUAL".equals(c.getWageType())) + "／"
                        + choice("出来高払制", "PIECE".equals(c.getWageType()))
                        + (c.getWageAmount() == null ? ""
                        : " " + String.format("%,.0f", c.getWageAmount()) + "円")));
        if (allowances != null) {
            for (com.ses.entity.LaborConditionAllowance a : allowances) {
                wage.add(noticeRow("手当（" + a.getName() + "）",
                        (a.getAmount() == null ? "" : String.format("%,.0f", a.getAmount()) + "円")
                                + (a.getCalculationMethod() == null ? ""
                                : " 計算方法：" + a.getCalculationMethod())
                                + (a.getFixedOvertimeHours() == null ? ""
                                : " 固定残業代の対象時間："
                                + a.getFixedOvertimeHours().stripTrailingZeros().toPlainString() + "時間")));
            }
        }
        wage.add(noticeRow("割増賃金率",
                "時間外 " + rate(c.getOvertimePremiumRate()) + "／休日 "
                        + rate(c.getHolidayPremiumRate()) + "／深夜 " + rate(c.getLateNightPremiumRate())));
        wage.add(noticeRow("賃金締切日", c.getWageClosingDay()));
        wage.add(noticeRow("賃金支払日", c.getWagePaymentDay()));
        wage.add(noticeRow("賃金の支払方法", c.getWagePaymentMethod()));
        wage.add(noticeRow("労使協定に基づく賃金支払時の控除",
                presenceDetail(c.getDeductionFlag(), c.getDeductionDetail())));
        wage.add(noticeRow("昇給", presenceDetail(c.getSalaryRaiseFlag(), c.getSalaryRaiseDetail())));
        wage.add(noticeRow("賞与", presenceDetail(c.getBonusFlag(), c.getBonusDetail())));
        wage.add(noticeRow("退職手当",
                presenceDetail(c.getRetirementAllowanceFlag(), c.getRetirementAllowanceDetail())));
        sections.add(new Section("賃金", wage));

        List<Row> retirement = new ArrayList<>();
        retirement.add(noticeRow("定年制",
                c.getRetirementAge() == null ? c.getRetirementDetail()
                        : c.getRetirementAge() + "歳"
                        + (c.getRetirementDetail() == null ? "" : "（" + c.getRetirementDetail() + "）")));
        retirement.add(noticeRow("継続雇用制度", c.getContinuedEmploymentDetail()));
        retirement.add(noticeRow("自己都合退職の手続",
                c.getResignationNoticeDays() == null ? null
                        : "退職する" + c.getResignationNoticeDays() + "日以上前に届け出ること"));
        retirement.add(noticeRow("解雇の事由", c.getDismissalGroundsDetail()));
        sections.add(new Section("退職に関する事項", retirement));

        List<Row> other = new ArrayList<>();
        other.add(noticeRow("社会保険の加入", c.getSocialInsuranceDetail()));
        other.add(noticeRow("雇用保険の適用", c.getEmploymentInsuranceDetail()));
        other.add(noticeRow("相談窓口", c.getConsultationContactDetail()));
        if (explanationRightRequired) {
            // 2026-10-01改正: 派遣用は必ず、一般用は短時間・有期のときに出す。
            other.add(noticeRow("待遇の違いの内容と理由などの説明を求めること",
                    EXPLANATION_RIGHT_TEXT));
            other.add(noticeRow("説明を求める申出先", c.getExplanationRequestContactDetail()));
        }
        other.add(noticeRow("就業規則を確認できる場所", c.getWorkRulesLocation()));
        // 自動作成の復帰版であることを示す内部向けの注記は、本人へ渡す通知書に出さない
        // （確定時に取り除くが、確定済みの版に残っている場合の保険）。
        String remarks = RevertDraftNote.strip(c.getRemarks());
        if (remarks != null && !remarks.isBlank()) {
            other.add(noticeRow("その他", remarks));
        }
        sections.add(new Section("その他", other));

        List<Row> employer = new ArrayList<>();
        employer.add(noticeRow("事業主の名称", employerName));
        employer.add(noticeRow("事業主の所在地", employerAddress));
        sections.add(new Section("事業主", employer));
        return new Content("doc.title." + TYPE_LABOR_CONDITION_NOTICE, sections);
    }

    private Row noticeRow(String label, String value) {
        return new Row("laborConditionNotice." + label, value, true, false, label);
    }

    private static String choice(String label, boolean selected) {
        return (selected ? "○" : "・") + label;
    }

    private String presenceDetail(Integer flag, String detail) {
        String presence = presence(flag);
        if (presence == null) {
            return detail;
        }
        return detail == null || detail.isBlank() ? presence : presence + "（" + detail + "）";
    }

    private String renewalLimitValue(com.ses.entity.LaborCondition c) {
        if (c.getRenewalLimitType() == null || "NONE".equals(c.getRenewalLimitType())
                || c.getRenewalLimitValue() == null) {
            return null;
        }
        String value = c.getRenewalLimitValue().stripTrailingZeros().toPlainString();
        return "COUNT".equals(c.getRenewalLimitType())
                ? "更新回数の上限 " + value + "回"
                : "通算契約期間の上限 " + value + "年";
    }

    private static String rate(BigDecimal value) {
        return value == null ? "—" : value.stripTrailingZeros().toPlainString() + "%";
    }

    private static String join(String a, String separator, String b) {
        if (a == null && b == null) {
            return null;
        }
        return (a == null ? "" : a) + separator + (b == null ? "" : b);
    }

    /** 「説明を求めることができる」旨はどちらの方式でも必ず出す（maskしない）。 */
    private Row explanationRightRow() {
        return new Row("doc.treatment.explanationRight", EXPLANATION_RIGHT_TEXT, false, true);
    }

    private String presence(Integer flag) {
        if (flag == null) {
            return null;
        }
        return flag == 1 ? "有" : "無";
    }

    private String agreementTargetLabel(Integer flag) {
        if (flag == null) {
            return null;
        }
        return flag == 1 ? "協定対象派遣労働者である" : "協定対象派遣労働者でない";
    }

    /**
     * mask適用。FULLはそのまま、MASK（マネージャー）は方式と協定の期限だけ残し、
     * LIMITED（営業）は協定対象か否か等の非sensitive行だけ残す。
     */
    private List<Section> mask(List<Section> sections, String maskLevel) {
        if ("FULL".equals(maskLevel)) {
            return sections;
        }
        boolean manager = "MASK".equals(maskLevel);
        List<Section> result = new ArrayList<>();
        for (Section section : sections) {
            List<Row> rows = section.rows().stream()
                    .map(row -> row.sensitive()
                                    && !(manager && row.managerVisible() && row.value() != null)
                            ? new Row(row.labelKey(), MASK_VALUE, true, row.managerVisible(),
                                    row.labelOverride()) : row)
                    .toList();
            result.add(new Section(section.titleKey(), rows, section.columns(),
                    section.tableRows()));
        }
        return result;
    }

    private Section section(String titleKey, List<Row> rows) {
        return new Section(titleKey, rows);
    }

    private Row row(String labelKey, String value, boolean sensitive) {
        return new Row(labelKey, value, sensitive);
    }

    /** マネージャーにも見せる行（方式と協定の期限。営業には出さない）。 */
    private Row managerRow(String labelKey, String value) {
        return new Row(labelKey, value, true, true);
    }

    private String minutes(Integer minute) {
        if (minute == null) {
            return null;
        }
        return String.format("%02d:%02d", minute / 60, minute % 60);
    }

    private String fee(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    private String date(LocalDate value) {
        return value == null ? null : value.format(DATE);
    }

    private String period(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return null;
        }
        return (from == null ? "?" : from.format(DATE)) + " 〜 " + (to == null ? "?" : to.format(DATE));
    }

    private String flag(Integer value) {
        if (value == null) {
            return null;
        }
        return value == 1 ? "○" : "×";
    }
}
