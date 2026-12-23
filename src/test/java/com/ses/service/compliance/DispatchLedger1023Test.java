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
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1023（HK-04）の受入れ試験。派遣元管理台帳21項目、記録・就業実績の反映、
 * 空の扱い、保存期限、画面言語によらない日本語PDF、マネージャーのmaskを確認する。
 * 値はすべて架空。
 */
class DispatchLedger1023Test {

    private final ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(
            new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private Contract contract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setContractNo("C-1023");
        contract.setContractType("派遣");
        contract.setEngineerId(100L);
        contract.setCustomerId(10L);
        return contract;
    }

    /** 必須項目がすべて入ったsnapshot。 */
    private ContractComplianceSnapshot completeSnapshot() {
        ContractComplianceSnapshot s = new ContractComplianceSnapshot();
        s.setContractId(1L);
        s.setContractNo("C-1023");
        s.setCustomerName("派遣先株式会社");
        s.setPartyName("派遣元株式会社");
        s.setPartyAddress("東京都千代田区1-1-1");
        s.setPartyRepresentative("代表取締役 山田");
        s.setDispatchOfficeName("東京事業所");
        s.setDispatchOfficeAddress("東京都千代田区1-1-1");
        s.setDispatchLicenseNumber("派13-000000");
        s.setWorkplaceName("横浜事業所");
        s.setWorkplaceAddress("神奈川県横浜市2-2-2");
        s.setWorkplacePhone("045-000-0000");
        s.setWorkplaceDepartment("開発部");
        s.setOrganizationUnit("開発部第一課");
        s.setOrganizationHeadTitle("課長");
        s.setWorkDescription("システム開発");
        s.setResponsibilityLevel("権限あり");
        s.setResponsibilityDetail("設計判断の責任を負う");
        s.setStatutoryJobFlag(1);
        s.setStatutoryJobReference("施行令4条1号");
        s.setDispatchFrom(LocalDate.of(2026, 4, 1));
        s.setDispatchTo(LocalDate.of(2027, 3, 31));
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
        s.setHolidayWorkDetail("就業日以外の日の就業は月1回まで");
        s.setDispatchResponsibleDepartment("人事部");
        s.setDispatchResponsibleTitle("部長");
        s.setDispatchResponsibleName("佐藤派遣元");
        s.setDispatchResponsiblePhone("03-1111-1111");
        s.setClientResponsibleDepartment("開発部");
        s.setClientResponsibleTitle("課長");
        s.setClientResponsibleName("鈴木派遣先");
        s.setClientResponsiblePhone("045-1111-1111");
        s.setCommandPersonDepartment("開発部");
        s.setCommandPersonTitle("係長");
        s.setCommandPersonName("田中指揮");
        s.setCommandPersonPhone("045-2222-2222");
        s.setSourceComplaintContactDepartment("人事部");
        s.setSourceComplaintContactTitle("課長");
        s.setSourceComplaintContactName("苦情窓口派遣元");
        s.setSourceComplaintContactPhone("03-3333-3333");
        s.setClientComplaintContactDepartment("総務部");
        s.setClientComplaintContactTitle("課長");
        s.setClientComplaintContactName("苦情窓口派遣先");
        s.setClientComplaintContactPhone("045-3333-3333");
        s.setAgreementTargetFlag(1);
        s.setTreatmentScheme("LABOR_AGREEMENT");
        s.setDispatchFeeAmount(new BigDecimal("120000"));
        s.setDispatchFeeBasis("月額");
        s.setBenefitsDetail("借上社宅あり");
        s.setWorkplaceLimitationDate(LocalDate.of(2029, 4, 1));
        s.setOrganizationLimitationDate(LocalDate.of(2029, 4, 1));
        s.setHealthInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        s.setPensionInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        s.setEmploymentInsuranceStatus(InsuranceSubmissionStatus.NOT_SUBMITTED);
        s.setEmploymentInsuranceMissingReason("加入手続中");
        s.setEmploymentInsuranceExpectedDate(LocalDate.of(2026, 5, 1));
        return s;
    }

    private ContractComplianceWorkerSnapshot worker() {
        ContractComplianceWorkerSnapshot worker = new ContractComplianceWorkerSnapshot();
        worker.setWorkerName("山田太郎");
        worker.setEmployerName("派遣元株式会社");
        worker.setGender("男性");
        worker.setAgeBand("45歳以上");
        worker.setEmploymentTermType("FIXED_TERM");
        worker.setEmploymentFrom(LocalDate.of(2026, 4, 1));
        worker.setEmploymentTo(LocalDate.of(2027, 3, 31));
        worker.setIndefiniteWorkerFlag(0);
        worker.setAgeOver60Flag(0);
        worker.setHealthInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        worker.setPensionInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        worker.setEmploymentInsuranceStatus(InsuranceSubmissionStatus.NOT_SUBMITTED);
        worker.setEmploymentInsuranceMissingReason("加入手続中");
        worker.setEmploymentInsuranceExpectedDate(LocalDate.of(2026, 5, 1));
        return worker;
    }

    private DispatchLedgerData ledgerData() {
        DispatchLedgerRetention.Result retention = DispatchLedgerRetention.compute(
                new DispatchLedgerRetention.Period(1L, 2L,
                        LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)),
                List.of(), LocalDate.of(2027, 3, 31), true, LocalDate.of(2027, 4, 1));
        return new DispatchLedgerData(
                List.of(new DispatchLedgerData.Complaint(LocalDate.of(2026, 6, 1), "SOURCE",
                        "就業時間の苦情本文", "派遣先と協議した", "解決した",
                        LocalDate.of(2026, 6, 10), true)),
                List.of(new DispatchLedgerData.Training(
                        LocalDateTime.of(2026, 5, 10, 9, 0),
                        LocalDateTime.of(2026, 5, 10, 12, 0), 180,
                        "安全衛生の訓練本文", "OFF_JT", "SAFETY_HEALTH", 1, 1, 0)),
                List.of(new DispatchLedgerData.Consulting(LocalDate.of(2026, 7, 1),
                        LocalDate.of(2026, 6, 25), "相談担当者", "対面", "相談の本文")),
                List.of(new DispatchLedgerData.Hearing(LocalDate.of(2026, 10, 1),
                        "直接雇用を希望する本文", "B")),
                List.of(new DispatchLedgerData.Measure(LocalDate.of(2026, 11, 1),
                        "DIRECT_HIRE_REQUEST", "派遣先へ依頼した", "受入れの回答があった", 1,
                        LocalDate.of(2026, 11, 1), "書面", LocalDate.of(2026, 11, 20), "受け入れる")),
                List.of(
                        new DispatchLedgerData.WorkMonth(YearMonth.of(2026, 4), true,
                                List.of(
                                        new DispatchLedgerData.WorkDay(LocalDate.of(2026, 4, 1),
                                                LocalTime.of(9, 0), LocalTime.of(18, 0), false,
                                                60, 480, false, null),
                                        new DispatchLedgerData.WorkDay(LocalDate.of(2026, 4, 2),
                                                LocalTime.of(22, 0), LocalTime.of(6, 0), true,
                                                60, 420, true, null)),
                                900, 900),
                        new DispatchLedgerData.WorkMonth(YearMonth.of(2026, 5), false,
                                List.of(), 0, null)),
                retention, LocalDate.of(2027, 4, 1), true, "hash-1");
    }

    private List<ComplianceDocumentGenerator.Row> allRows(
            ComplianceDocumentGenerator.Content content) {
        return content.sections().stream().flatMap(s -> s.rows().stream()).toList();
    }

    @Test
    void 台帳21項目が全部出て派遣料金は出ない() {
        ComplianceDocumentGenerator.Content content = generator.build(contract(),
                completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                "FULL", "山田太郎", worker(), false, null, ledgerData());
        List<String> labels = allRows(content).stream()
                .map(ComplianceDocumentGenerator.Row::labelOverride).toList();
        for (int item = 1; item <= 21; item++) {
            int number = item;
            assertThat(labels).as("項目" + number)
                    .anyMatch(label -> label != null && label.startsWith(number + ". "));
        }
        List<String> values = allRows(content).stream()
                .map(ComplianceDocumentGenerator.Row::value).toList();
        assertThat(values).contains(
                "山田太郎", "協定対象派遣労働者である", "有期", "60歳未満",
                "派遣先株式会社", "横浜事業所", "該当なし",
                "有（提出済み）");
        assertThat(values).anyMatch(v -> v != null && v.contains("無（未提出")
                && v.contains("加入手続中"));
        assertThat(values).anyMatch(v -> v != null && v.contains("就業時間の苦情本文"));
        assertThat(values).anyMatch(v -> v != null && v.contains("安全衛生の訓練本文"));
        assertThat(values).anyMatch(v -> v != null && v.contains("相談の本文"));
        assertThat(values).anyMatch(v -> v != null && v.contains("直接雇用を希望する本文"));
        assertThat(values).anyMatch(v -> v != null && v.contains("1号 派遣先への直接雇用の依頼"));
        // 派遣料金と福利厚生は台帳に出さない
        assertThat(values).doesNotContain("120000", "借上社宅あり");
        // 冒頭に派遣元事業所・許可番号・有期雇用の別
        assertThat(values).contains("東京事業所", "派13-000000", "有期雇用");
    }

    @Test
    void 記録が無い項目は該当なしと未実施を分けて出す() {
        ComplianceDocumentGenerator.Content content = generator.build(contract(),
                completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                "FULL", "山田太郎", worker(), true, null,
                DispatchLedgerData.empty(LocalDate.of(2026, 4, 1)));
        List<String> values = allRows(content).stream()
                .map(ComplianceDocumentGenerator.Row::value).toList();
        // 苦情・紹介予定は該当なし、訓練・相談・希望聴取・措置は未実施
        assertThat(values.stream().filter("該当なし"::equals).count()).isGreaterThanOrEqualTo(2);
        assertThat(values.stream().filter("未実施"::equals).count()).isEqualTo(4);
        assertThat(values).contains("就業実績の記録がありません");
    }

    @Test
    void 就業実績の月表と予定違いと記録なし月が出る() {
        ComplianceDocumentGenerator.Content content = generator.build(contract(),
                completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                "FULL", "山田太郎", worker(), false, null, ledgerData());
        ComplianceDocumentGenerator.Section april = content.sections().stream()
                .filter(s -> s.titleKey().contains("2026年4月")).findFirst().orElseThrow();
        assertThat(april.tableRows()).hasSize(3);
        assertThat(april.tableRows().get(0)).contains("9:00", "18:00", "60分", "8時間00分");
        // 日跨ぎは翌日と出し、予定と違う日に印を付ける
        assertThat(april.tableRows().get(1)).contains("22:00", "翌6:00", "7時間00分", "※予定と異なる");
        // 合計は日ごとの合計（作業報告書と一致）
        assertThat(april.tableRows().get(2)).contains("15時間00分");
        ComplianceDocumentGenerator.Section may = content.sections().stream()
                .filter(s -> s.titleKey().contains("2026年5月")).findFirst().orElseThrow();
        assertThat(may.rows()).extracting(ComplianceDocumentGenerator.Row::value)
                .containsExactly("就業実績の記録がありません");
    }

    @Test
    void 必須項目が空なら不足項目名が出て記録の有無は不足にしない() {
        ContractComplianceSnapshot s = completeSnapshot();
        s.setHolidayWorkDetail(null);
        s.setResponsibilityLevel(null);
        s.setAgreementTargetFlag(null);
        List<String> missing = ComplianceDocumentRequiredItems.missing(
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, s, worker(), "山田太郎");
        assertThat(missing).contains("cpp.holidayWorkDetail", "cpp.responsibilityLevel",
                "cpp.agreementTargetFlag");
        // すべて入っていれば不足なし（記録が無くても不足にしない）
        assertThat(ComplianceDocumentRequiredItems.missing(
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                completeSnapshot(), worker(), "山田太郎")).isEmpty();
    }

    @Test
    void 保存期限は終了から3年で3か月以内の次派遣は継続する() {
        DispatchLedgerRetention.Period current = new DispatchLedgerRetention.Period(
                1L, 2L, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        // 終了2027-03-31 → 2030-03-31
        DispatchLedgerRetention.Result plain = DispatchLedgerRetention.compute(
                current, List.of(current), null, false, LocalDate.of(2027, 4, 1));
        assertThat(plain.dueDate()).isEqualTo(LocalDate.of(2030, 3, 31));
        assertThat(plain.retentionUntil()).isEqualTo(LocalDate.of(2030, 3, 31));
        assertThat(plain.continued()).isFalse();

        // 次開始2027-07-01は継続し、最後の終了日から数える
        DispatchLedgerRetention.Period nextJuly1 = new DispatchLedgerRetention.Period(
                1L, 2L, LocalDate.of(2027, 7, 1), LocalDate.of(2028, 3, 31));
        DispatchLedgerRetention.Result continued = DispatchLedgerRetention.compute(
                current, List.of(current, nextJuly1), null, false, LocalDate.of(2027, 4, 1));
        assertThat(continued.continued()).isTrue();
        assertThat(continued.chainEndDate()).isEqualTo(LocalDate.of(2028, 3, 31));
        assertThat(continued.dueDate()).isEqualTo(LocalDate.of(2031, 3, 31));

        // 次開始2027-07-02は継続しない
        DispatchLedgerRetention.Period nextJuly2 = new DispatchLedgerRetention.Period(
                1L, 2L, LocalDate.of(2027, 7, 2), LocalDate.of(2028, 3, 31));
        DispatchLedgerRetention.Result notContinued = DispatchLedgerRetention.compute(
                current, List.of(current, nextJuly2), null, false, LocalDate.of(2027, 4, 1));
        assertThat(notContinued.continued()).isFalse();
        assertThat(notContinued.dueDate()).isEqualTo(LocalDate.of(2030, 3, 31));

        // 月末で日が切り詰められない: 2027-02-28終了なら2027-06-01開始まで、04-30終了なら08-01開始まで継続
        for (LocalDate[] c : new LocalDate[][]{
                {LocalDate.of(2027, 2, 28), LocalDate.of(2027, 6, 1)},
                {LocalDate.of(2027, 4, 30), LocalDate.of(2027, 8, 1)}}) {
            DispatchLedgerRetention.Period ended = new DispatchLedgerRetention.Period(
                    1L, 2L, LocalDate.of(2026, 4, 1), c[0]);
            assertThat(DispatchLedgerRetention.compute(ended, List.of(ended,
                    new DispatchLedgerRetention.Period(1L, 2L, c[1], LocalDate.of(2028, 3, 31))),
                    null, false, c[0]).continued()).isTrue();
            assertThat(DispatchLedgerRetention.compute(ended, List.of(ended,
                    new DispatchLedgerRetention.Period(1L, 2L, c[1].plusDays(1), LocalDate.of(2028, 3, 31))),
                    null, false, c[0]).continued()).isFalse();
        }

        // 違う組織単位は継続と見ない
        DispatchLedgerRetention.Period otherUnit = new DispatchLedgerRetention.Period(
                1L, 3L, LocalDate.of(2027, 5, 1), LocalDate.of(2028, 3, 31));
        assertThat(DispatchLedgerRetention.compute(current, List.of(current, otherUnit),
                null, false, LocalDate.of(2027, 4, 1)).continued()).isFalse();

        // 派遣中は見込みの期限を出すが、文書台帳の保存期限は固定しない
        DispatchLedgerRetention.Result ongoing = DispatchLedgerRetention.compute(
                current, List.of(current), null, false, LocalDate.of(2026, 6, 1));
        assertThat(ongoing.ongoingDispatch()).isTrue();
        assertThat(ongoing.dueDate()).isEqualTo(LocalDate.of(2030, 3, 31));
        assertThat(ongoing.retentionUntil()).isNull();
    }

    @Test
    void 訓練相談記録は労働契約終了から3年と遅い方を使う() {
        DispatchLedgerRetention.Period current = new DispatchLedgerRetention.Period(
                1L, 2L, LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31));
        // 労働契約終了が遅ければそちら
        DispatchLedgerRetention.Result later = DispatchLedgerRetention.compute(
                current, List.of(current), LocalDate.of(2028, 3, 31), true,
                LocalDate.of(2027, 4, 1));
        assertThat(later.dueDate()).isEqualTo(LocalDate.of(2031, 3, 31));
        assertThat(later.retentionUntil()).isEqualTo(LocalDate.of(2031, 3, 31));
        // 労働契約が続いている間は文書台帳の期限を未確定にする（廃棄候補にしない）
        DispatchLedgerRetention.Result pending = DispatchLedgerRetention.compute(
                current, List.of(current), null, true, LocalDate.of(2027, 4, 1));
        assertThat(pending.dueDate()).isEqualTo(LocalDate.of(2030, 3, 31));
        assertThat(pending.retentionUntil()).isNull();
    }

    @Test
    void マネージャーの台帳は待遇保険苦情などの本文が隠れる() {
        ComplianceDocumentGenerator.Content masked = generator.build(contract(),
                completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                "MASK", "山田太郎", worker(), false, null, ledgerData());
        List<String> values = allRows(masked).stream()
                .map(ComplianceDocumentGenerator.Row::value).toList();
        assertThat(values).doesNotContain("山田太郎", "就業時間の苦情本文",
                "安全衛生の訓練本文", "相談の本文", "直接雇用を希望する本文",
                "有（提出済み）", "借上社宅あり");
        assertThat(values).anyMatch(v -> v == null || !v.contains("加入手続中"));
        // 派遣先・期間などの非sensitiveは見える
        assertThat(values).contains("派遣先株式会社", "横浜事業所");
    }

    @Test
    void 画面言語によらず台帳PDFの項目名は日本語で頁番号が付く() throws Exception {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        String japanese = null;
        for (Locale locale : List.of(Locale.JAPANESE, Locale.ENGLISH,
                Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            LocaleContextHolder.setLocale(locale);
            ComplianceDocumentGenerator.Content content = generator.build(contract(),
                    completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                    "FULL", "山田太郎", worker(), false, null, ledgerData());
            String text = extractText(generator.toPdf(content, messageSource));
            assertThat(text).as(locale.toString())
                    .contains("派遣元管理台帳", "派遣労働者の氏名", "協定対象派遣労働者か否か",
                            "教育訓練の日時と内容", "雇用安定措置の内容", "1 ページ");
            if (japanese == null) {
                japanese = text;
            } else {
                assertThat(text).as(locale.toString()).isEqualTo(japanese);
            }
        }
    }

    @Test
    void 訓練30件苦情10件6か月実績でも行が欠けない() throws Exception {
        List<DispatchLedgerData.Training> trainings = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            trainings.add(new DispatchLedgerData.Training(
                    LocalDateTime.of(2026, 4, 1, 9, 0).plusDays(i),
                    LocalDateTime.of(2026, 4, 1, 12, 0).plusDays(i), 180,
                    "訓練本文" + i + "。".repeat(20), "OFF_JT", "OTHER", 1, 1, 0));
        }
        List<DispatchLedgerData.Complaint> complaints = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            complaints.add(new DispatchLedgerData.Complaint(
                    LocalDate.of(2026, 4, 1).plusDays(i), "SOURCE",
                    "苦情本文" + i + "。".repeat(20), "処理" + i, "結果" + i,
                    LocalDate.of(2026, 5, 1), true));
        }
        List<DispatchLedgerData.WorkMonth> months = new ArrayList<>();
        for (int m = 0; m < 6; m++) {
            YearMonth month = YearMonth.of(2026, 4).plusMonths(m);
            List<DispatchLedgerData.WorkDay> days = new ArrayList<>();
            for (int d = 1; d <= 20; d++) {
                days.add(new DispatchLedgerData.WorkDay(month.atDay(d),
                        LocalTime.of(9, 0), LocalTime.of(18, 0), false, 60, 480, false, null));
            }
            months.add(new DispatchLedgerData.WorkMonth(month, true, days, 480 * 20, 480 * 20));
        }
        DispatchLedgerData data = new DispatchLedgerData(complaints, trainings, List.of(),
                List.of(), List.of(), months, null, LocalDate.of(2026, 10, 1), true, "hash");
        ComplianceDocumentGenerator.Content content = generator.build(contract(),
                completeSnapshot(), ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                "FULL", "山田太郎", worker(), false, null, data);
        assertThat(allRows(content).stream()
                .filter(r -> "doc.ledger.trainings".equals(r.labelKey())).count()).isEqualTo(30);
        assertThat(allRows(content).stream()
                .filter(r -> "doc.ledger.complaints".equals(r.labelKey())).count()).isEqualTo(10);
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        byte[] pdf = generator.toPdf(content, messageSource);
        String text = extractText(pdf);
        for (int i = 1; i <= 30; i++) {
            assertThat(text).contains("訓練本文" + i);
        }
        for (int i = 1; i <= 10; i++) {
            assertThat(text).contains("苦情本文" + i);
        }
        try (PdfReader reader = new PdfReader(new ByteArrayInputStream(pdf))) {
            assertThat(reader.getNumberOfPages()).isGreaterThan(1);
            assertThat(text).contains(reader.getNumberOfPages() + " ページ");
        }
    }

    @Test
    void 記録と実績のhashは内容が変わると変わる() {
        DispatchLedgerData base = ledgerData();
        String hash = DispatchLedgerAssembler.contentHash(base.complaints(), base.trainings(),
                base.consultings(), base.hearings(), base.measures(), base.workMonths(),
                base.retention());
        String same = DispatchLedgerAssembler.contentHash(base.complaints(), base.trainings(),
                base.consultings(), base.hearings(), base.measures(), base.workMonths(),
                base.retention());
        assertThat(same).isEqualTo(hash);
        // 苦情を足すと変わる
        List<DispatchLedgerData.Complaint> more = new ArrayList<>(base.complaints());
        more.add(new DispatchLedgerData.Complaint(LocalDate.of(2026, 8, 1), "CLIENT",
                "追加の苦情", null, null, null, false));
        assertThat(DispatchLedgerAssembler.contentHash(more, base.trainings(),
                base.consultings(), base.hearings(), base.measures(), base.workMonths(),
                base.retention())).isNotEqualTo(hash);
        // 取消しで消えると変わる
        assertThat(DispatchLedgerAssembler.contentHash(List.of(), base.trainings(),
                base.consultings(), base.hearings(), base.measures(), base.workMonths(),
                base.retention())).isNotEqualTo(hash);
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
