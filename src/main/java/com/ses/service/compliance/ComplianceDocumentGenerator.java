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
 * T064 B1: 法定帳票の内容モデル構築とPDF生成（MAPPING-2026-07 baseline）。
 * 帳票はcontract compliance snapshotのtyped列から生成し、current masterを再読しない（design §5.1）。
 * sensitive行（待遇・保険・苦情詳細・雇用安定措置・抵触日例外・worker PII）は
 * maskLevel != FULL の場合に「—」へ置換する（R4.2: export/PDFも同じfield permission）。
 * 法的適否は自動確定せず、項目の対応だけを出力する（T060前提節）。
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
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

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
            case TYPE_EMPLOYMENT_CONDITIONS -> employmentConditions(snapshot, maskLevel, workerSnapshot);
            case TYPE_DISPATCH_NOTICE -> dispatchNotice(snapshot, maskLevel, engineerName, workerSnapshot, preview);
            case TYPE_DISPATCH_LEDGER -> dispatchLedger(contract, snapshot, maskLevel, engineerName, workerSnapshot, preview);
            case TYPE_INDIVIDUAL_CONTRACT -> individualContract(snapshot, maskLevel, workerSnapshot);
            case TYPE_HIRING_TREATMENT -> hiringTreatmentStatement(treatment, maskLevel);
            case TYPE_DISPATCH_TREATMENT -> dispatchTreatmentStatement(snapshot, treatment, maskLevel);
            default -> List.of();
        };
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
                for (Row row : section.rows()) {
                    String label = msg(messageSource, row.labelKey(), row.labelKey(), locale);
                    String value = row.value() == null ? "" : row.value();
                    com.lowagie.text.Paragraph line = new com.lowagie.text.Paragraph(
                            label + ": " + value, normalFont);
                    line.setSpacingAfter(2);
                    document.add(line);
                }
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

    /** 明示書のPDFは日本語に固定する（画面の言語で項目名を変えない、#1026）。 */
    private Locale pdfLocale(Content content) {
        if (content.titleKey() != null
                && (content.titleKey().endsWith(TYPE_HIRING_TREATMENT)
                || content.titleKey().endsWith(TYPE_DISPATCH_TREATMENT))) {
            return Locale.JAPANESE;
        }
        return LocaleContextHolder.getLocale();
    }

    // ===== 帳票種別別の構成 =====

    private List<Section> employmentConditions(ContractComplianceSnapshot s, String maskLevel,
                                              com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Section> sections = new ArrayList<>();
        sections.add(section("doc.section.workplace", List.of(
                row("doc.party.name", s.getPartyName(), false),
                row("doc.party.address", s.getPartyAddress(), false),
                row("doc.party.representative", s.getPartyRepresentative(), false),
                row("doc.dispatchOfficeName", s.getDispatchOfficeName(), false),
                row("doc.dispatchLicenseNumber", s.getDispatchLicenseNumber(), false),
                row("doc.customerName", s.getCustomerName(), false),
                row("doc.party.dispatchTo", s.getWorkplaceName(), false),
                row("doc.address", s.getWorkplaceAddress(), false),
                row("doc.department", s.getWorkplaceDepartment(), false),
                row("doc.workplacePhone", s.getWorkplacePhone(), false))));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false),
                row("cpp.statutoryJobFlag", flag(s.getStatutoryJobFlag()), false),
                row("cpp.statutoryJobReference", s.getStatutoryJobReference(), false))));
        sections.add(section("doc.section.worktime", List.of(
                row("cpp.workStartMinute", minutes(s.getWorkStartMinute()), false),
                row("cpp.workEndMinute", minutes(s.getWorkEndMinute()), false),
                row("cpp.breakStartMinute", minutes(s.getBreakStartMinute()), false),
                row("cpp.breakEndMinute", minutes(s.getBreakEndMinute()), false),
                row("cpp.workDayCode", s.getWorkDayCode(), false),
                row("cpp.holidayCalendarCode", s.getHolidayCalendarCode(), false),
                row("cpp.overtimeDailyLimit", s.getOvertimeDailyLimit() == null ? null : s.getOvertimeDailyLimit() + "h", false),
                row("cpp.overtimeMonthlyLimit", s.getOvertimeMonthlyLimit() == null ? null : s.getOvertimeMonthlyLimit() + "h", false),
                row("cpp.overtimeYearlyLimit", s.getOvertimeYearlyLimit() == null ? null : s.getOvertimeYearlyLimit() + "h", false))));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true),
                row("cpp.dispatchFeeCurrency", s.getDispatchFeeCurrency(), true))));
        sections.add(section("doc.section.insurance", List.of(
                row("doc.socialInsuranceReason", s.getSocialInsuranceProcedureIncompleteReason(), true),
                row("cpp.healthInsuranceStatus", InsuranceSubmissionStatus.printLabel(s.getHealthInsuranceStatus()), true),
                row("cpp.pensionInsuranceStatus", InsuranceSubmissionStatus.printLabel(s.getPensionInsuranceStatus()), true),
                row("cpp.employmentInsuranceStatus", InsuranceSubmissionStatus.printLabel(s.getEmploymentInsuranceStatus()), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true),
                row("cpp.benefitsProvidedFlag", flag(s.getBenefitsProvidedFlag()), true),
                row("cpp.agreementTargetFlag", flag(s.getAgreementTargetFlag()), false),
                managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(s.getTreatmentScheme())),
                row("cpp.employmentStabilityPreference", s.getEmploymentStabilityPreference(), true))));
        sections.add(section("doc.section.limitation", limitationRows(s, worker, true)));
        sections.add(section("doc.section.safety", List.of(
                row("cpp.safetyResponsibilityDetail", s.getSafetyResponsibilityDetail(), false),
                row("cpp.safetyRuleReference", s.getSafetyRuleReference(), false))));
        sections.add(section("doc.section.complaint", List.of(
                row("cpp.sourceComplaintContactName", s.getSourceComplaintContactName(), true),
                row("cpp.sourceComplaintContactPhone", s.getSourceComplaintContactPhone(), true),
                row("cpp.clientComplaintContactName", s.getClientComplaintContactName(), true),
                row("cpp.clientComplaintContactPhone", s.getClientComplaintContactPhone(), true))));
        sections.add(section("doc.section.responsible", List.of(
                row("cpp.commandPersonName", s.getCommandPersonName(), false),
                row("cpp.commandPersonDepartment", s.getCommandPersonDepartment(), false),
                row("cpp.commandPersonPhone", s.getCommandPersonPhone(), false))));
        return mask(sections, maskLevel);
    }

    private List<Section> dispatchNotice(ContractComplianceSnapshot s, String maskLevel,
                                         String engineerName,
                                         com.ses.entity.ContractComplianceWorkerSnapshot worker,
                                         boolean preview) {
        List<Section> sections = new ArrayList<>();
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
        // 派遣する人の氏名・性別・年齢区分・無期／有期・60歳以上・雇用主（#1021）。
        // worker snapshot が無い旧経路では氏名だけ出し、無い値を推測で埋めない。
        sections.add(section("doc.section.worker", workerRows(engineerName, worker, preview)));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false))));
        sections.add(section("doc.section.worktime", List.of(
                row("cpp.workStartMinute", minutes(s.getWorkStartMinute()), false),
                row("cpp.workEndMinute", minutes(s.getWorkEndMinute()), false),
                row("cpp.breakStartMinute", minutes(s.getBreakStartMinute()), false),
                row("cpp.breakEndMinute", minutes(s.getBreakEndMinute()), false),
                row("cpp.workDayCode", s.getWorkDayCode(), false),
                row("cpp.overtimeDailyLimit", s.getOvertimeDailyLimit() == null ? null : s.getOvertimeDailyLimit() + "h", false),
                row("cpp.overtimeMonthlyLimit", s.getOvertimeMonthlyLimit() == null ? null : s.getOvertimeMonthlyLimit() + "h", false),
                row("cpp.overtimeYearlyLimit", s.getOvertimeYearlyLimit() == null ? null : s.getOvertimeYearlyLimit() + "h", false))));
        sections.add(section("doc.section.responsible", List.of(
                row("cpp.commandPersonName", s.getCommandPersonName(), false),
                row("cpp.commandPersonDepartment", s.getCommandPersonDepartment(), false),
                row("cpp.clientResponsibleName", s.getClientResponsibleName(), false),
                row("cpp.clientResponsibleDepartment", s.getClientResponsibleDepartment(), false),
                row("cpp.dispatchResponsibleName", s.getDispatchResponsibleName(), false),
                row("cpp.dispatchResponsibleDepartment", s.getDispatchResponsibleDepartment(), false))));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true),
                row("cpp.agreementTargetFlag", flag(s.getAgreementTargetFlag()), false),
                managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(s.getTreatmentScheme())))));
        sections.add(section("doc.section.insurance", insuranceRows(s, worker, preview)));
        sections.add(section("doc.section.safety", List.of(
                row("cpp.safetyResponsibilityDetail", s.getSafetyResponsibilityDetail(), false),
                row("cpp.safetyRuleReference", s.getSafetyRuleReference(), false))));
        sections.add(section("doc.section.complaint", List.of(
                row("cpp.sourceComplaintContactName", s.getSourceComplaintContactName(), true),
                row("cpp.sourceComplaintContactPhone", s.getSourceComplaintContactPhone(), true),
                row("cpp.clientComplaintContactName", s.getClientComplaintContactName(), true),
                row("cpp.clientComplaintContactPhone", s.getClientComplaintContactPhone(), true))));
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
                row("cpp.workEndMinute", minutes(s.getWorkEndMinute()), false),
                row("cpp.overtimeMonthlyLimit", s.getOvertimeMonthlyLimit() == null ? null : s.getOvertimeMonthlyLimit() + "h", false))));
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

    private List<Section> individualContract(ContractComplianceSnapshot s, String maskLevel,
                                             com.ses.entity.ContractComplianceWorkerSnapshot worker) {
        List<Section> sections = new ArrayList<>();
        sections.add(section("doc.section.workplace", List.of(
                row("doc.party.name", s.getPartyName(), false),
                row("doc.party.address", s.getPartyAddress(), false),
                row("doc.party.representative", s.getPartyRepresentative(), false),
                row("doc.dispatchOfficeName", s.getDispatchOfficeName(), false),
                row("doc.dispatchLicenseNumber", s.getDispatchLicenseNumber(), false),
                row("doc.customerName", s.getCustomerName(), false),
                row("doc.party.dispatchTo", s.getWorkplaceName(), false),
                row("doc.address", s.getWorkplaceAddress(), false))));
        sections.add(section("doc.section.work", List.of(
                row("cpp.workDescription", s.getWorkDescription(), false),
                row("doc.period", period(s.getDispatchFrom(), s.getDispatchTo()), false),
                row("cpp.responsibilityLevel", s.getResponsibilityLevel(), false),
                row("cpp.responsibilityDetail", s.getResponsibilityDetail(), false))));
        sections.add(section("doc.section.worktime", List.of(
                row("cpp.workStartMinute", minutes(s.getWorkStartMinute()), false),
                row("cpp.workEndMinute", minutes(s.getWorkEndMinute()), false),
                row("cpp.breakStartMinute", minutes(s.getBreakStartMinute()), false),
                row("cpp.breakEndMinute", minutes(s.getBreakEndMinute()), false),
                row("cpp.workDayCode", s.getWorkDayCode(), false),
                row("cpp.overtimeMonthlyLimit", s.getOvertimeMonthlyLimit() == null ? null : s.getOvertimeMonthlyLimit() + "h", false))));
        sections.add(section("doc.section.responsible", List.of(
                row("cpp.commandPersonName", s.getCommandPersonName(), false),
                row("cpp.clientResponsibleName", s.getClientResponsibleName(), false),
                row("cpp.dispatchResponsibleName", s.getDispatchResponsibleName(), false))));
        sections.add(section("doc.section.wage", List.of(
                row("cpp.dispatchFeeAmount", fee(s.getDispatchFeeAmount()), true),
                row("cpp.dispatchFeeBasis", s.getDispatchFeeBasis(), true),
                row("cpp.dispatchFeeCurrency", s.getDispatchFeeCurrency(), true))));
        sections.add(section("doc.section.benefits", List.of(
                row("cpp.benefitsDetail", s.getBenefitsDetail(), true),
                row("cpp.dispatchHeadcount", s.getDispatchHeadcount() == null ? null : String.valueOf(s.getDispatchHeadcount()), false),
                row("cpp.agreementTargetFlag", flag(s.getAgreementTargetFlag()), false),
                managerRow("cpp.treatmentScheme", TreatmentScheme.japaneseLabel(s.getTreatmentScheme())),
                row("cpp.employmentStabilityPreference", s.getEmploymentStabilityPreference(), true))));
        sections.add(section("doc.section.complaint", List.of(
                row("cpp.sourceComplaintContactName", s.getSourceComplaintContactName(), true),
                row("cpp.clientComplaintContactName", s.getClientComplaintContactName(), true))));
        sections.add(section("doc.section.limitation", limitationRows(s, worker, true)));
        sections.add(section("doc.section.quasi", List.of(
                row("cpp.instructionRoute", s.getInstructionRoute(), false),
                row("cpp.subcontractAllowed", flag(s.getSubcontractAllowed()), false),
                row("cpp.acceptanceMethod", s.getAcceptanceMethod(), false))));
        return mask(sections, maskLevel);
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
