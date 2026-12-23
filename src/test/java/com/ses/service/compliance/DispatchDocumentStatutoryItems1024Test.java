package com.ses.service.compliance;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1024（HK-05）の受入れ試験。派遣先通知書・就業条件明示書・個別契約書の
 * 法定項目、必須空欄の停止、契約と違う就業条件、夜勤と複数休憩、
 * 画面言語によらない日本語PDFを確認する。値はすべて架空。
 */
class DispatchDocumentStatutoryItems1024Test {

    private final ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(
            new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private Contract contract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setContractNo("C-1024");
        contract.setContractType("派遣");
        return contract;
    }

    /** 必須項目がすべて入ったsnapshot（派遣先はA社、就業場所はB事業所）。 */
    private ContractComplianceSnapshot completeSnapshot() {
        ContractComplianceSnapshot s = new ContractComplianceSnapshot();
        s.setContractId(1L);
        s.setContractNo("C-1024");
        s.setContractDate(LocalDate.of(2026, 3, 15));
        s.setCustomerName("A社");
        s.setPartyName("派遣元株式会社");
        s.setPartyAddress("東京都千代田区1-1-1");
        s.setPartyRepresentative("代表取締役 山田");
        s.setDispatchOfficeName("東京事業所");
        s.setDispatchOfficeAddress("東京都千代田区1-1-1");
        s.setDispatchOfficePhone("03-0000-0000");
        s.setDispatchLicenseNumber("派13-000000");
        s.setWorkplaceName("B事業所");
        s.setWorkplaceAddress("神奈川県横浜市2-2-2");
        s.setWorkplacePhone("045-000-0000");
        s.setOrganizationUnit("開発部第一課");
        s.setOrganizationHeadTitle("課長");
        s.setWorkDescription("システム開発");
        s.setResponsibilityLevel("権限あり");
        s.setResponsibilityDetail("設計判断の責任を負う");
        s.setStatutoryJobFlag(0);
        s.setDispatchFrom(LocalDate.of(2026, 4, 1));
        s.setDispatchTo(LocalDate.of(2027, 3, 31));
        s.setDispatchHeadcount(1);
        s.setWorkStartMinute(540);
        s.setWorkEndMinute(1080);
        s.setWorkSpanNextDayFlag(0);
        s.setBreakDetailsSnapshot(ComplianceBreaks.format(List.of(
                new ComplianceBreaks.BreakTime(720, 780))));
        s.setWorkDayCode("月〜金");
        s.setHolidayCalendarCode("派遣先カレンダー");
        s.setOvertimeDailyLimit(2);
        s.setOvertimeMonthlyLimit(30);
        s.setOvertimeYearlyLimit(360);
        s.setCommandPersonDepartment("開発部");
        s.setCommandPersonTitle("部長");
        s.setCommandPersonName("田中指揮");
        s.setCommandPersonPhone("045-000-0001");
        s.setClientResponsibleDepartment("人事部");
        s.setClientResponsibleTitle("課長");
        s.setClientResponsibleName("鈴木責任");
        s.setClientResponsiblePhone("045-000-0002");
        s.setDispatchResponsibleDepartment("営業部");
        s.setDispatchResponsibleTitle("部長");
        s.setDispatchResponsibleName("佐藤自社");
        s.setDispatchResponsiblePhone("03-0000-0003");
        s.setSafetyResponsibilityDetail("安全衛生は派遣先の規程に従う");
        s.setSafetyRuleReference("安全衛生規程第1条");
        s.setSourceComplaintContactDepartment("営業部");
        s.setSourceComplaintContactTitle("課長");
        s.setSourceComplaintContactName("苦情窓口A");
        s.setSourceComplaintContactPhone("03-0000-0004");
        s.setClientComplaintContactDepartment("人事部");
        s.setClientComplaintContactTitle("課長");
        s.setClientComplaintContactName("苦情窓口B");
        s.setClientComplaintContactPhone("045-000-0005");
        s.setComplaintHandlingDetail("苦情は両責任者が連携して処理する");
        s.setContractTerminationStabilityDetail("解除時は新たな就業機会を確保する");
        s.setDisputePreventionDetail("直接雇用の申出方法を明示する");
        s.setDispatchFeeAmount(new BigDecimal("120000"));
        s.setDispatchFeeBasis("月額");
        s.setDispatchFeeCurrency("JPY");
        s.setBenefitsDetail("食堂利用可");
        s.setBenefitsProvidedFlag(1);
        s.setAgreementTargetFlag(1);
        s.setTreatmentScheme(TreatmentScheme.LABOR_AGREEMENT);
        s.setEmploymentStabilityPreference("継続就業支援を希望");
        s.setWorkplaceLimitationDate(LocalDate.of(2029, 4, 1));
        s.setOrganizationLimitationDate(LocalDate.of(2029, 4, 1));
        s.setAgreementTargetOnlyFlag(1);
        s.setIndefiniteOrOver60OnlyFlag(0);
        s.setNotificationDifferenceDetail("なし");
        s.setInstructionRoute("PM経由で指示");
        s.setSubcontractAllowed(0);
        s.setAcceptanceMethod("月次検収");
        return s;
    }

    private ContractComplianceWorkerSnapshot worker() {
        ContractComplianceWorkerSnapshot w = new ContractComplianceWorkerSnapshot();
        w.setWorkerName("山田太郎");
        w.setEmployerName("派遣元株式会社");
        w.setGender("男性");
        w.setAgeBand("45歳以上");
        w.setEmploymentTermType("FIXED_TERM");
        w.setEmploymentFrom(LocalDate.of(2026, 4, 1));
        w.setEmploymentTo(LocalDate.of(2027, 3, 31));
        w.setIndefiniteWorkerFlag(0);
        w.setAgeOver60Flag(0);
        w.setHealthInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        w.setPensionInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        w.setEmploymentInsuranceStatus(InsuranceSubmissionStatus.NOT_SUBMITTED);
        w.setEmploymentInsuranceMissingReason("加入手続中");
        return w;
    }

    private List<ComplianceDocumentGenerator.Row> allRows(String type,
                                                          ContractComplianceSnapshot s,
                                                          ContractComplianceWorkerSnapshot w) {
        return generator.build(contract(), s, type, "FULL", "山田太郎", w)
                .sections().stream().flatMap(section -> section.rows().stream()).toList();
    }

    private List<String> values(String type, ContractComplianceSnapshot s,
                                ContractComplianceWorkerSnapshot w) {
        return allRows(type, s, w).stream().map(ComplianceDocumentGenerator.Row::value).toList();
    }

    @Test
    void 必須項目が揃えば3帳票とも不足なし() {
        for (String type : List.of(ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE,
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
                ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT)) {
            assertThat(ComplianceDocumentRequiredItems.missing(
                    type, completeSnapshot(), worker(), "山田太郎")).as(type).isEmpty();
        }
    }

    @Test
    void 必須項目を1つずつ空にするとその項目名で止まる() {
        record Case(String type, String key, Consumer<ContractComplianceSnapshot> blank) {
        }
        String notice = ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE;
        String employment = ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS;
        String individual = ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT;
        List<Case> cases = List.of(
                new Case(notice, "doc.customerName", s -> s.setCustomerName(null)),
                new Case(notice, "doc.workplacePhone", s -> s.setWorkplacePhone(" ")),
                new Case(notice, "doc.notificationDifference",
                        s -> s.setNotificationDifferenceDetail(null)),
                new Case(employment, "cpp.responsibilityLevel",
                        s -> s.setResponsibilityLevel(null)),
                new Case(employment, "doc.organizationHeadTitle",
                        s -> s.setOrganizationHeadTitle(null)),
                new Case(employment, "cpp.complaintHandlingDetail",
                        s -> s.setComplaintHandlingDetail(null)),
                new Case(employment, "cpp.contractTerminationStabilityDetail",
                        s -> s.setContractTerminationStabilityDetail(null)),
                new Case(employment, "cpp.disputePreventionDetail",
                        s -> s.setDisputePreventionDetail(null)),
                new Case(employment, "cpp.clientResponsiblePhone",
                        s -> s.setClientResponsiblePhone(null)),
                new Case(employment, "cpp.dispatchResponsibleTitle",
                        s -> s.setDispatchResponsibleTitle(null)),
                new Case(individual, "doc.contractNo", s -> s.setContractNo(null)),
                new Case(individual, "doc.contractDate", s -> s.setContractDate(null)),
                new Case(individual, "doc.dispatchLicenseNumber",
                        s -> s.setDispatchLicenseNumber(null)),
                new Case(individual, "cpp.agreementTargetOnlyFlag",
                        s -> s.setAgreementTargetOnlyFlag(null)),
                new Case(individual, "cpp.indefiniteOrOver60OnlyFlag",
                        s -> s.setIndefiniteOrOver60OnlyFlag(null)),
                new Case(individual, "cpp.overtimeDailyLimit",
                        s -> s.setOvertimeDailyLimit(null)),
                new Case(individual, "cpp.overtimeYearlyLimit",
                        s -> s.setOvertimeYearlyLimit(null)),
                new Case(individual, "cpp.safetyResponsibilityDetail",
                        s -> s.setSafetyResponsibilityDetail(null)),
                new Case(individual, "doc.breakDetails",
                        s -> s.setBreakDetailsSnapshot(null)));
        for (Case c : cases) {
            ContractComplianceSnapshot s = completeSnapshot();
            c.blank().accept(s);
            assertThat(ComplianceDocumentRequiredItems.missing(c.type(), s, worker(), "山田太郎"))
                    .as(c.type() + " / " + c.key()).contains(c.key());
        }
        // 保険の未提出理由が空でも止まる
        ContractComplianceWorkerSnapshot w = worker();
        w.setEmploymentInsuranceMissingReason(null);
        assertThat(ComplianceDocumentRequiredItems.missing(
                notice, completeSnapshot(), w, "山田太郎"))
                .contains("cpp.employmentInsuranceStatus");
        // 旧自由入力の保険状態は提出済みと決めず選び直しを求める
        w.setEmploymentInsuranceStatus("加入済み");
        w.setEmploymentInsuranceMissingReason("理由");
        assertThat(ComplianceDocumentRequiredItems.missing(
                notice, completeSnapshot(), w, "山田太郎"))
                .contains("cpp.employmentInsuranceStatus");
    }

    @Test
    void workerの無期や60歳以上だけでは抵触日の不足を見逃さない_1025() {
        ContractComplianceSnapshot s = completeSnapshot();
        s.setLimitationExemptionType(null);
        s.setWorkplaceLimitationDate(null);
        ContractComplianceWorkerSnapshot w = worker();
        w.setIndefiniteWorkerFlag(1);
        w.setAgeOver60Flag(1);
        assertThat(ComplianceDocumentRequiredItems.missing(
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS, s, w, "山田太郎"))
                .contains("cpp.workplaceLimitationDate");
    }

    @Test
    void 派遣先通知書は誰がいつから無期有期と保険が分かり料金等は出ない() {
        List<String> values = values(ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE,
                completeSnapshot(), worker());
        assertThat(values).contains("A社", "B事業所", "山田太郎", "男性", "45歳以上",
                "有期", "60歳未満", "提出済み", "なし");
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("未提出") && v.contains("加入手続中")))
                .isTrue();
        // 法定項目でない料金・福利厚生・待遇方式は出さない
        assertThat(values).doesNotContain("120000", "月額", "食堂利用可", "労使協定方式");
        // 派遣先（A社）と就業場所（B事業所）は別の行
        List<ComplianceDocumentGenerator.Row> rows = allRows(
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE, completeSnapshot(), worker());
        assertThat(rows).filteredOn(r -> "doc.customerName".equals(r.labelKey()))
                .extracting(ComplianceDocumentGenerator.Row::value).containsExactly("A社");
        assertThat(rows).filteredOn(r -> "doc.workplaceName".equals(r.labelKey()))
                .extracting(ComplianceDocumentGenerator.Row::value).containsExactly("B事業所");
    }

    @Test
    void 就業条件明示書に法定項目とみなし申込みの旨が出る() {
        List<String> values = values(ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
                completeSnapshot(), worker());
        assertThat(values).contains("山田太郎", "A社", "派遣労働者として派遣する",
                "権限あり", "設計判断の責任を負う", "課長",
                "苦情は両責任者が連携して処理する",
                "解除時は新たな就業機会を確保する",
                "直接雇用の申出方法を明示する");
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("鈴木責任")
                && v.contains("045-000-0002"))).isTrue();
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("佐藤自社")
                && v.contains("03-0000-0003"))).isTrue();
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("労働契約の申込みをしたものとみなされる")))
                .isTrue();
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("未提出") && v.contains("加入手続中")))
                .isTrue();
    }

    @Test
    void 個別契約書に法定項目が出て準委任項目は出ない() {
        List<String> values = values(ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT,
                completeSnapshot(), worker());
        assertThat(values).contains("A社", "派13-000000", "C-1024", "045-000-0000",
                "開発部第一課", "安全衛生は派遣先の規程に従う",
                "苦情は両責任者が連携して処理する",
                "解除時は新たな就業機会を確保する",
                "直接雇用の申出方法を明示する");
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("2026年3月15日"))).isTrue();
        assertThat(values).doesNotContain("PM経由で指示", "月次検収");
    }

    @Test
    void 終業時刻だけ変えると差異にその時刻だけ出る() {
        ContractComplianceSnapshot baseline = completeSnapshot();
        assertThat(NotificationDifference.compare(baseline, completeSnapshot()))
                .isEqualTo("なし");
        ContractComplianceSnapshot changed = completeSnapshot();
        changed.setWorkEndMinute(360);
        changed.setWorkSpanNextDayFlag(1);
        String difference = NotificationDifference.compare(baseline, changed);
        assertThat(difference).contains("18:00").contains("翌6:00");
        assertThat(difference.lines().count()).isEqualTo(1);
        assertThat(NotificationDifference.compare(null, changed))
                .isEqualTo(NotificationDifference.NO_BASELINE);
    }

    @Test
    void 夜勤は翌表示で休憩2回は時刻ごとと合計が出る() {
        ContractComplianceSnapshot s = completeSnapshot();
        s.setWorkStartMinute(1320);
        s.setWorkEndMinute(360);
        s.setWorkSpanNextDayFlag(1);
        s.setBreakDetailsSnapshot(ComplianceBreaks.format(List.of(
                new ComplianceBreaks.BreakTime(0, 45),
                new ComplianceBreaks.BreakTime(240, 255))));
        List<String> values = values(ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
                s, worker());
        assertThat(values).contains("22:00", "翌6:00");
        assertThat(values.stream().anyMatch(v -> v != null && v.contains("00:00〜00:45（45分）")
                && v.contains("04:00〜04:15（15分）") && v.contains("合計 60分"))).isTrue();
        // 既存の1件の休憩値も読める
        assertThat(ComplianceBreaks.format(ComplianceBreaks.fromLegacy(720, 780)))
                .contains("12:00〜13:00（60分）").contains("合計 60分");
        assertThat(ComplianceBreaks.format(List.of())).isEqualTo("なし");
    }

    @Test
    void 画面言語がzh_en_koでもPDFは日本語で同じ内容() throws Exception {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        String japanese = null;
        for (Locale locale : List.of(Locale.JAPANESE, Locale.SIMPLIFIED_CHINESE,
                Locale.ENGLISH, Locale.KOREAN)) {
            LocaleContextHolder.setLocale(locale);
            ComplianceDocumentGenerator.Content content = generator.build(contract(),
                    completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE,
                    "FULL", "山田太郎", worker());
            String text = extractText(generator.toPdf(content, messageSource));
            assertThat(text).as(locale.toString()).contains("派遣先通知書").contains("山田太郎")
                    .contains("A社").contains("B事業所");
            if (japanese == null) {
                japanese = text;
            } else {
                assertThat(text).as(locale.toString()).isEqualTo(japanese);
            }
        }
    }

    @Test
    void 新しい入力の見出しが4言語にある() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        for (Locale locale : List.of(Locale.JAPANESE, Locale.ENGLISH,
                Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            for (String key : List.of("cpp.responsibilityLevel", "cpp.complaintHandlingDetail",
                    "cpp.contractTerminationStabilityDetail", "cpp.disputePreventionDetail",
                    "cpp.agreementTargetOnlyFlag", "cpp.indefiniteOrOver60OnlyFlag",
                    "cpp.breakDetails", "cpp.document.contentChanged")) {
                String label = messageSource.getMessage(key, null, null, locale);
                assertThat(label).as(locale + " " + key).isNotBlank().isNotEqualTo(key);
            }
        }
        assertThat(messageSource.getMessage("cpp.responsibilityLevel", null, Locale.JAPANESE))
                .isEqualTo("業務に伴う責任の程度");
        assertThat(messageSource.getMessage("cpp.responsibilityBoundary", null, Locale.JAPANESE))
                .isEqualTo("責任分界");
        assertThat(messageSource.getMessage("cpp.document.contentChanged", null, Locale.JAPANESE))
                .isEqualTo("交付後に内容が変わっています");
    }

    private String extractText(byte[] pdf) throws Exception {
        StringBuilder text = new StringBuilder();
        try (PdfReader reader = new PdfReader(new ByteArrayInputStream(pdf))) {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                text.append(extractor.getTextFromPage(page)).append('\n');
            }
        }
        return text.toString();
    }
}
