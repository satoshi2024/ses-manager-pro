package com.ses.service.compliance;

import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceSnapshot;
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
 * 名称・所在地・電話・組織単位を分けて出す。台帳は #1023 で作り直すため並びは変えない。</p>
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

    public static final java.util.Set<String> DOCUMENT_TYPES = java.util.Set.of(
            TYPE_EMPLOYMENT_CONDITIONS, TYPE_DISPATCH_NOTICE, TYPE_DISPATCH_LEDGER, TYPE_INDIVIDUAL_CONTRACT,
            TYPE_HIRING_TREATMENT, TYPE_DISPATCH_TREATMENT);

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
    public record Row(String labelKey, String value, boolean sensitive, boolean managerVisible) {
        public Row(String labelKey, String value, boolean sensitive) {
            this(labelKey, value, sensitive, !sensitive);
        }
    }

    /** 帳票の1section。titleKeyはi18nキー。 */
    public record Section(String titleKey, List<Row> rows) {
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
        if (!DOCUMENT_TYPES.contains(documentType)) {
            throw new IllegalArgumentException("unknown document type: " + documentType);
        }
        List<Section> sections = switch (documentType) {
            case TYPE_EMPLOYMENT_CONDITIONS -> employmentConditions(snapshot, maskLevel, engineerName, workerSnapshot);
            case TYPE_DISPATCH_NOTICE -> dispatchNotice(snapshot, maskLevel, engineerName, workerSnapshot, preview);
            case TYPE_DISPATCH_LEDGER -> dispatchLedger(contract, snapshot, maskLevel, engineerName, workerSnapshot, preview);
            case TYPE_INDIVIDUAL_CONTRACT -> individualContract(snapshot, maskLevel, workerSnapshot);
            case TYPE_HIRING_TREATMENT -> hiringTreatmentStatement(treatment, maskLevel);
            case TYPE_DISPATCH_TREATMENT -> dispatchTreatmentStatement(snapshot, treatment, maskLevel);
            default -> List.of();
        };
        if (preview && (TYPE_EMPLOYMENT_CONDITIONS.equals(documentType)
                || TYPE_DISPATCH_NOTICE.equals(documentType)
                || TYPE_INDIVIDUAL_CONTRACT.equals(documentType))) {
            // プレビューは必須項目が空でも作れる。空欄のままにせず「未登録」と出す（#1024）。
            sections = sections.stream()
                    .map(section -> new Section(section.titleKey(), section.rows().stream()
                            .map(row -> row.value() == null || row.value().isBlank()
                                    ? new Row(row.labelKey(), "未登録", row.sensitive(),
                                            row.managerVisible())
                                    : row)
                            .toList()))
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
            if (org.springframework.util.StringUtils.hasText(watermarkText)) {
                writer.setPageEvent(new com.lowagie.text.pdf.PdfPageEventHelper() {
                    @Override
                    public void onEndPage(com.lowagie.text.pdf.PdfWriter writer, com.lowagie.text.Document document) {
                        try {
                            com.lowagie.text.pdf.PdfContentByte cb = writer.getDirectContentUnder();
                            com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
                            cb.saveState();
                            cb.setColorFill(new java.awt.Color(200, 200, 200, 120));
                            cb.beginText();
                            cb.setFontAndSize(baseFont, 24);
                            cb.showTextAligned(com.lowagie.text.Element.ALIGN_CENTER, watermarkText, 297, 420, 45);
                            cb.endText();
                            cb.restoreState();
                        } catch (Exception ignored) {
                        }
                    }
                });
            }
            document.open();
            com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
            com.lowagie.text.Font titleFont = new com.lowagie.text.Font(baseFont, 14, com.lowagie.text.Font.BOLD);
            com.lowagie.text.Font headerFont = new com.lowagie.text.Font(baseFont, 11, com.lowagie.text.Font.BOLD);
            com.lowagie.text.Font normalFont = new com.lowagie.text.Font(baseFont, 9, com.lowagie.text.Font.NORMAL);

            Locale locale = pdfLocale(content);
            com.lowagie.text.Paragraph title = new com.lowagie.text.Paragraph(
                    msg(messageSource, content.titleKey(), content.titleKey(), locale), titleFont);
            title.setAlignment(com.lowagie.text.Element.ALIGN_CENTER);
            title.setSpacingAfter(16);
            document.add(title);

            for (Section section : content.sections()) {
                com.lowagie.text.Paragraph header = new com.lowagie.text.Paragraph(
                        msg(messageSource, section.titleKey(), section.titleKey(), locale), headerFont);
                header.setSpacingBefore(10);
                header.setSpacingAfter(4);
                document.add(header);
                // 様式例の並びの表（項目名と値の2列、#1024）。長い文はセル内で折り返す。
                com.lowagie.text.pdf.PdfPTable table = new com.lowagie.text.pdf.PdfPTable(2);
                table.setWidthPercentage(100);
                table.setWidths(new float[]{35f, 65f});
                for (Row row : section.rows()) {
                    String label = msg(messageSource, row.labelKey(), row.labelKey(), locale);
                    String value = row.value() == null ? "" : row.value();
                    com.lowagie.text.pdf.PdfPCell labelCell = new com.lowagie.text.pdf.PdfPCell(
                            new com.lowagie.text.Paragraph(label, normalFont));
                    labelCell.setBackgroundColor(new java.awt.Color(240, 240, 240));
                    labelCell.setPadding(4);
                    table.addCell(labelCell);
                    com.lowagie.text.pdf.PdfPCell valueCell = new com.lowagie.text.pdf.PdfPCell(
                            new com.lowagie.text.Paragraph(value, normalFont));
                    valueCell.setPadding(4);
                    table.addCell(valueCell);
                }
                document.add(table);
            }
            document.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("帳票PDFの生成に失敗しました", e);
        }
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

    private List<Section> dispatchLedger(Contract contract, ContractComplianceSnapshot s, String maskLevel,
                                         String engineerName,
                                         com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                         boolean preview) {
        List<Section> sections = new ArrayList<>();
        List<Row> workerRows = new ArrayList<>(workerRows(engineerName, worker, preview));
        workerRows.add(row("doc.contractNo", s.getContractNo(), false));
        workerRows.add(row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false));
        // 台帳は派遣元の事業所ごとに作るため、派遣元・派遣先の行を先頭に置く（#1020）。
        sections.add(section("doc.section.workplace", List.of(
                row("doc.party.name", s.getPartyName(), false),
                row("doc.party.address", s.getPartyAddress(), false),
                row("doc.party.representative", s.getPartyRepresentative(), false),
                row("doc.dispatchOfficeName", s.getDispatchOfficeName(), false),
                row("doc.dispatchLicenseNumber", s.getDispatchLicenseNumber(), false),
                row("doc.customerName", s.getCustomerName(), false),
                row("doc.party.dispatchTo", s.getWorkplaceName(), false),
                row("doc.address", s.getWorkplaceAddress(), false),
                row("doc.department", s.getWorkplaceDepartment(), false))));
        sections.add(section("doc.section.worker", workerRows));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("cpp.workDayCode", s.getWorkDayCode(), false),
                row("cpp.workStartMinute", minutes(s.getWorkStartMinute()), false),
                row("cpp.workEndMinute", workEndValue(s), false),
                row("doc.breakDetails", breakValue(s), false),
                row("cpp.overtimeMonthlyLimit", hours(s.getOvertimeMonthlyLimit()), false))));
        sections.add(section("doc.section.responsible", List.of(
                row("cpp.clientResponsibleName", s.getClientResponsibleName(), false),
                row("cpp.dispatchResponsibleName", s.getDispatchResponsibleName(), false))));
        sections.add(section("doc.section.insurance", insuranceRows(s, worker, preview)));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true))));
        sections.add(section("doc.section.complaint", List.of(
                row("cpp.sourceComplaintContactName", s.getSourceComplaintContactName(), true),
                row("cpp.clientComplaintContactName", s.getClientComplaintContactName(), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.employmentStabilityPreference", s.getEmploymentStabilityPreference(), true),
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true))));
        sections.add(section("doc.section.limitation", limitationRows(s, worker, false)));
        sections.add(section("doc.section.retention", List.of(
                row("cpp.retentionDueDate", date(s.getRetentionDueDate()), false))));
        return mask(sections, maskLevel);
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
        sections.add(section("doc.section.limitation", limitationRows(s, worker, true)));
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
        List<Row> rows = new ArrayList<>(limitationRows(s, worker, true));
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
     * 対象外の判定は snapshot の理由コード、または worker snapshot の無期・60歳以上フラグ。
     */
    private List<Row> limitationRows(ContractComplianceSnapshot s,
                                     com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                     boolean detailed) {
        LimitationExemptionType type = LimitationExemptionType.fromCode(s.getLimitationExemptionType());
        String reason = type != null ? type.labelJa() : null;
        String basis = s.getLimitationExemptionBasis();
        if (reason == null && worker != null && Integer.valueOf(1).equals(worker.getIndefiniteWorkerFlag())) {
            reason = LimitationExemptionType.INDEFINITE_EMPLOYMENT.labelJa();
            basis = basis != null ? basis : "雇用条件の登録（無期）";
        }
        if (reason == null && worker != null && Integer.valueOf(1).equals(worker.getAgeOver60Flag())) {
            reason = LimitationExemptionType.AGE_60_OR_OVER.labelJa();
            basis = basis != null ? basis : "生年月日と派遣開始日（60歳以上）";
        }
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

    /**
     * 派遣労働者の行（台帳・通知書で共通、#1021）。
     * worker snapshot があれば氏名・雇用主名称・性別・年齢区分・無期／有期・
     * 雇用契約期間・60歳以上を出す。プレビューで値が無い所は「未登録」と出す。
     */
    private List<Row> workerRows(String engineerName,
                                 com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                 boolean preview) {
        List<Row> rows = new ArrayList<>();
        String name = worker != null && worker.getWorkerName() != null
                ? worker.getWorkerName() : engineerName;
        rows.add(row("doc.workerName", unregistered(name, preview), true));
        if (worker == null) {
            return rows;
        }
        rows.add(row("doc.employerName", unregistered(worker.getEmployerName(), preview), true));
        rows.add(row("doc.workerGender", unregistered(worker.getGender(), preview), true));
        rows.add(row("doc.workerAgeBand", unregistered(worker.getAgeBand(), preview), true));
        rows.add(row("doc.workerEmploymentTerm",
                unregistered(employmentTermLabel(worker.getEmploymentTermType()), preview), true));
        rows.add(row("doc.workerEmploymentPeriod",
                unregistered(employmentPeriod(worker), preview), true));
        rows.add(row("doc.workerIndefinite",
                unregistered(flag(worker.getIndefiniteWorkerFlag()), preview), true));
        rows.add(row("doc.workerOver60",
                unregistered(flag(worker.getAgeOver60Flag()), preview), true));
        return rows;
    }

    /**
     * 保険3種の行。worker snapshot があればその現在値（未提出の理由・提出予定日を含む）を、
     * 無ければ profile snapshot の値を出す。プレビューで値が無い所は「未登録」と出す。
     */
    private List<Row> insuranceRows(ContractComplianceSnapshot s,
                                    com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                    boolean preview) {
        if (worker == null) {
            return List.of(
                    row("cpp.healthInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(s.getHealthInsuranceStatus()), preview), true),
                    row("cpp.pensionInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(s.getPensionInsuranceStatus()), preview), true),
                    row("cpp.employmentInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(s.getEmploymentInsuranceStatus()), preview), true));
        }
        return List.of(
                row("cpp.healthInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(worker.getHealthInsuranceStatus()), preview), true),
                row("cpp.healthInsuranceMissingReason", worker.getHealthInsuranceMissingReason(), true),
                row("cpp.healthInsuranceExpectedDate", date(worker.getHealthInsuranceExpectedDate()), true),
                row("cpp.pensionInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(worker.getPensionInsuranceStatus()), preview), true),
                row("cpp.pensionInsuranceMissingReason", worker.getPensionInsuranceMissingReason(), true),
                row("cpp.pensionInsuranceExpectedDate", date(worker.getPensionInsuranceExpectedDate()), true),
                row("cpp.employmentInsuranceStatus", unregistered(InsuranceSubmissionStatus.printLabel(worker.getEmploymentInsuranceStatus()), preview), true),
                row("cpp.employmentInsuranceMissingReason", worker.getEmploymentInsuranceMissingReason(), true),
                row("cpp.employmentInsuranceExpectedDate", date(worker.getEmploymentInsuranceExpectedDate()), true));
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
                            ? new Row(row.labelKey(), MASK_VALUE, true, row.managerVisible()) : row)
                    .toList();
            result.add(new Section(section.titleKey(), rows));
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
