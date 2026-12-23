package com.ses.service.compliance;

import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceSnapshot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T064 B1: 帳票内容モデルのgolden照合（L2）。
 *  - 4帳票種別の構成（section/row）がfield-mapping（MAPPING-2026-07 baseline）どおりであること
 *  - maskLevel != FULL でsensitive row（待遇・保険・苦情・雇用安定・worker PII）が「—」になること
 *  - PDF生成が正常にバイト列を返すこと
 */
class ComplianceDocumentGeneratorTest {

    private final ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(
            new com.ses.common.util.PdfFontUtils(new com.ses.config.PdfProperties()));

    private Contract contract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setContractNo("C-100");
        contract.setCustomerId(10L);
        contract.setEngineerId(100L);
        contract.setContractType("派遣");
        return contract;
    }

    private ContractComplianceSnapshot snapshot() {
        ContractComplianceSnapshot s = new ContractComplianceSnapshot();
        s.setContractId(1L);
        s.setSnapshotVersion(1);
        s.setSnapshotHash("h1");
        s.setContractNo("C-100");
        s.setPartyName("SES株式会社");
        s.setPartyAddress("東京都千代田区1-1-1");
        s.setPartyRepresentative("代表取締役 山田");
        s.setDispatchOfficeName("東京事業所");
        s.setDispatchLicenseNumber("派13-000000");
        s.setCustomerName("派遣先株式会社");
        s.setWorkplaceName("顧客株式会社");
        s.setWorkplaceAddress("東京都千代田区1-1-1");
        s.setWorkplaceDepartment("開発部");
        s.setWorkDescription("システム開発");
        s.setDispatchFrom(LocalDate.of(2026, 1, 1));
        s.setDispatchTo(LocalDate.of(2026, 12, 31));
        s.setWorkStartMinute(540);
        s.setWorkEndMinute(1080);
        s.setBreakStartMinute(720);
        s.setBreakEndMinute(780);
        s.setWorkDayCode("月〜金");
        s.setOvertimeDailyLimit(2);
        s.setOvertimeMonthlyLimit(30);
        s.setCommandPersonName("田中指揮");
        s.setClientResponsibleName("鈴木責任");
        s.setDispatchResponsibleName("佐藤自社");
        s.setDispatchFeeAmount(new BigDecimal("120000"));
        s.setDispatchFeeBasis("月額");
        s.setHealthInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        s.setPensionInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        s.setEmploymentInsuranceStatus(InsuranceSubmissionStatus.SUBMITTED);
        s.setSocialInsuranceProcedureIncompleteReason("手続中");
        s.setSourceComplaintContactName("苦情窓口A");
        s.setClientComplaintContactName("苦情窓口B");
        s.setEmploymentStabilityPreference("継続就業支援を希望");
        s.setBenefitsDetail("借上社宅あり");
        s.setAgreementTargetFlag(0);
        s.setWorkplaceLimitationDate(LocalDate.of(2029, 1, 1));
        s.setOrganizationLimitationDate(LocalDate.of(2027, 1, 1));
        s.setSafetyResponsibilityDetail("安全衛生責任は派遣元");
        s.setInstructionRoute("PM経由で指示");
        s.setSubcontractAllowed(0);
        s.setAcceptanceMethod("月次検収");
        return s;
    }

    @Test
    void 就業条件明示書はFULLで全行sensitive値を含みMASKでは待遇保険苦情がマスクされる() {
        ComplianceDocumentGenerator.Content full = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS, "FULL", "山田太郎", null);
        assertThat(full.titleKey()).isEqualTo("doc.title.EMPLOYMENT_CONDITIONS_STATEMENT");
        assertThat(rows(full, "doc.section.wage"))
                .extracting(row -> row.value())
                .contains("120000", "月額");
        assertThat(rows(full, "doc.section.insurance"))
                .extracting(row -> row.value())
                .contains("提出済み", "手続中");
        assertThat(rows(full, "doc.section.worktime"))
                .extracting(row -> row.value())
                .contains("09:00", "18:00", "12:00〜13:00（60分）\n合計 60分");
        // 当事者（派遣元）はsnapshotのparty_*から出力される（R15-P1-02）
        assertThat(rows(full, "doc.section.dispatchFrom"))
                .extracting(row -> row.value())
                .contains("SES株式会社", "東京都千代田区1-1-1", "代表取締役 山田");
        // 派遣先の会社名と就業場所は分けて出す（#1024）
        assertThat(rows(full, "doc.section.dispatchTo"))
                .extracting(row -> row.value())
                .contains("派遣先株式会社", "顧客株式会社");
        // mapping項目（福利厚生・雇用安定・抵触日・例外）が出力される（R15-P1-03）
        assertThat(rows(full, "doc.section.benefits"))
                .extracting(row -> row.value())
                .contains("借上社宅あり");
        assertThat(rows(full, "doc.section.stability"))
                .extracting(row -> row.value())
                .contains("継続就業支援を希望");
        assertThat(rows(full, "doc.section.limitation"))
                .extracting(row -> row.value())
                .contains("2029年1月1日（月）", "2027年1月1日（金）");

        ComplianceDocumentGenerator.Content masked = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS, "MASK", "山田太郎", null);
        assertThat(rows(masked, "doc.section.wage"))
                .extracting(row -> row.value())
                .containsOnly("—");
        assertThat(rows(masked, "doc.section.insurance"))
                .extracting(row -> row.value())
                .containsOnly("—");
        assertThat(rows(masked, "doc.section.complaint"))
                .extracting(row -> row.value())
                .containsOnly("—");
        // benefits: sensitive行（福利厚生・雇用安定・待遇方式）はmask、非sensitive（協定対象flag）は見える
        assertThat(rows(masked, "doc.section.benefits"))
                .filteredOn(row -> row.sensitive())
                .extracting(row -> row.value())
                .containsOnly("—");
        assertThat(rows(masked, "doc.section.benefits"))
                .filteredOn(row -> row.labelKey().equals("cpp.agreementTargetFlag"))
                .extracting(row -> row.value())
                .containsExactly("協定対象派遣労働者でない");
        // 非sensitive（業務内容・就業時間・責任者・当事者）はMASKでも見える
        assertThat(rows(masked, "doc.section.work"))
                .extracting(row -> row.value())
                .contains("システム開発");
        assertThat(rows(masked, "doc.section.responsible"))
                .extracting(row -> row.value())
                .contains("田中指揮");
        assertThat(rows(masked, "doc.section.dispatchFrom"))
                .extracting(row -> row.value())
                .contains("SES株式会社");
        assertThat(rows(masked, "doc.section.dispatchTo"))
                .extracting(row -> row.value())
                .contains("顧客株式会社");
    }

    @Test
    void 派遣元管理台帳はworker氏名がsensitiveとしてマスクされる() {
        ComplianceDocumentGenerator.Content full = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", null);
        assertThat(rows(full, "doc.section.worker"))
                .extracting(row -> row.value())
                .contains("山田太郎");

        ComplianceDocumentGenerator.Content masked = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "MASK", "山田太郎", null);
        assertThat(rows(masked, "doc.section.worker"))
                .filteredOn(row -> row.labelKey().equals("doc.workerName"))
                .extracting(row -> row.value())
                .containsExactly("—");
        // 非sensitive（契約Noは冒頭の事業所欄、#1023）はMASKでも見える
        assertThat(rows(masked, "doc.section.workplace"))
                .filteredOn(row -> row.labelKey().equals("doc.contractNo"))
                .extracting(row -> row.value())
                .containsExactly("C-100");
    }

    @Test
    void 派遣元管理台帳はworkerSnapshot由来項目を出力する() {
        com.ses.entity.ContractComplianceWorkerSnapshot worker = new com.ses.entity.ContractComplianceWorkerSnapshot();
        worker.setGender("男性");
        worker.setAgeBand("60歳以上");
        worker.setEmploymentTermType("有期");
        worker.setEmploymentFrom(LocalDate.of(2025, 4, 1));
        worker.setEmploymentTo(LocalDate.of(2026, 3, 31));
        worker.setIndefiniteWorkerFlag(0);
        worker.setAgeOver60Flag(1);

        ComplianceDocumentGenerator.Content content = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker);
        // #1023: 項目3は無期／有期と雇用契約期間、項目4は60歳以上か否かを出す
        assertThat(rows(content, "doc.section.worker"))
                .extracting(row -> row.value())
                .contains("男性", "60歳以上", "有期",
                        "2025年4月1日（火） 〜 2026年3月31日（火）", "×");

        // worker snapshot由来項目はsensitive（MASKでマスク）
        ComplianceDocumentGenerator.Content masked = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "MASK", "山田太郎", worker);
        assertThat(rows(masked, "doc.section.worker"))
                .filteredOn(row -> row.labelKey().equals("doc.workerGender"))
                .extracting(row -> row.value())
                .containsExactly("—");
    }

    @Test
    void 派遣先通知書と個別契約書も構成される() {
        ComplianceDocumentGenerator.Content notice = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE, "FULL", "山田太郎", null);
        assertThat(notice.titleKey()).isEqualTo("doc.title.DISPATCH_NOTICE");
        assertThat(rows(notice, "doc.section.responsible"))
                .extracting(row -> row.value())
                .contains("田中指揮", "鈴木責任", "佐藤自社");

        ComplianceDocumentGenerator.Content individual = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT, "FULL", "山田太郎", null);
        assertThat(individual.titleKey()).isEqualTo("doc.title.INDIVIDUAL_CONTRACT");
        // 個別契約書に準委任・請負の項目（指揮命令経路・検収方法）は出さない（#1024）
        assertThat(individual.sections().stream()
                .flatMap(section -> section.rows().stream())
                .map(row -> row.value()).toList())
                .doesNotContain("PM経由で指示", "月次検収");
    }

    @Test
    void 未知の帳票種別はIllegalArgumentException() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> generator.build(contract(), snapshot(), "UNKNOWN_TYPE", "FULL", "山田太郎", null));
    }

    @Test
    void toPdfは日本語PDFバイト列を返す() {
        ComplianceDocumentGenerator.Content content = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS, "FULL", "山田太郎", null);
        byte[] pdf = generator.toPdf(content, null);
        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1))
                .startsWith("%PDF");
    }

    private java.util.List<ComplianceDocumentGenerator.Row> rows(ComplianceDocumentGenerator.Content content, String sectionTitleKey) {
        return content.sections().stream()
                .filter(section -> section.titleKey().equals(sectionTitleKey))
                .findFirst()
                .orElseThrow(() -> new AssertionError("section not found: " + sectionTitleKey))
                .rows();
    }

    @Test
    void 許可番号と派遣元事業所と派遣先の名称が4帳票すべてに出る() {
        // 明示書2種（#1026）は待遇の明示が目的で、許可番号等の行は持たない。
        for (String type : java.util.List.of(
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS,
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE,
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER,
                ComplianceDocumentGenerator.TYPE_INDIVIDUAL_CONTRACT)) {
            ComplianceDocumentGenerator.Content content = generator.build(contract(), snapshot(),
                    type, "FULL", "山田太郎", null);
            java.util.List<ComplianceDocumentGenerator.Row> all = content.sections().stream()
                    .flatMap(section -> section.rows().stream()).toList();
            assertThat(all).as(type)
                    .filteredOn(row -> "doc.dispatchOfficeName".equals(row.labelKey()))
                    .extracting(row -> row.value()).containsExactly("東京事業所");
            assertThat(all).as(type)
                    .filteredOn(row -> "doc.dispatchLicenseNumber".equals(row.labelKey()))
                    .extracting(row -> row.value()).containsExactly("派13-000000");
            assertThat(all).as(type)
                    .filteredOn(row -> "doc.customerName".equals(row.labelKey()))
                    .extracting(row -> row.value()).containsExactly("派遣先株式会社");
        }
    }

    @Test
    void 派遣先通知書に氏名と無期有期と雇用契約期間と60歳以上と保険理由が出る() {
        com.ses.entity.ContractComplianceWorkerSnapshot worker = new com.ses.entity.ContractComplianceWorkerSnapshot();
        worker.setWorkerName("山田太郎");
        worker.setEmployerName("SES株式会社");
        worker.setGender("男性");
        worker.setAgeBand("45歳以上");
        worker.setEmploymentTermType("FIXED_TERM");
        worker.setEmploymentFrom(LocalDate.of(2025, 4, 1));
        worker.setEmploymentTo(LocalDate.of(2027, 3, 31));
        worker.setIndefiniteWorkerFlag(0);
        worker.setAgeOver60Flag(1);
        worker.setHealthInsuranceStatus(InsuranceSubmissionStatus.NOT_SUBMITTED);
        worker.setHealthInsuranceMissingReason("加入手続中");
        worker.setHealthInsuranceExpectedDate(LocalDate.of(2026, 5, 1));

        ComplianceDocumentGenerator.Content notice = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE, "FULL", "山田太郎", worker);
        assertThat(rows(notice, "doc.section.worker"))
                .extracting(row -> row.value())
                .contains("山田太郎", "男性", "45歳以上", "有期",
                        "2025年4月1日（火） 〜 2027年3月31日（水）", "60歳以上");
        assertThat(rows(notice, "doc.section.insurance"))
                .extracting(row -> row.value())
                .anyMatch(value -> value != null && value.contains("未提出")
                        && value.contains("加入手続中") && value.contains("2026年5月1日"));

        ComplianceDocumentGenerator.Content ledger = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker);
        assertThat(rows(ledger, "doc.section.worker"))
                .extracting(row -> row.value())
                .contains("有期", "2025年4月1日（火） 〜 2027年3月31日（水）");
        assertThat(rows(ledger, "doc.section.insurance"))
                .extracting(row -> row.value())
                .contains("加入手続中");
    }

    @Test
    void 保険の状態は日本語で印字し選択肢に無い旧値は未確認と出す() {
        com.ses.entity.ContractComplianceWorkerSnapshot worker = new com.ses.entity.ContractComplianceWorkerSnapshot();
        worker.setHealthInsuranceStatus("SUBMITTED");
        worker.setPensionInsuranceStatus("NOT_SUBMITTED");
        worker.setEmploymentInsuranceStatus("加入済み");
        // 通知書は提出済み／未提出、台帳は資格取得届の有無として有／無で出す（#1023）
        assertThat(rows(generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_NOTICE, "FULL", "山田太郎", worker),
                "doc.section.insurance"))
                .extracting(row -> row.value())
                .contains("提出済み", "未提出", "未確認")
                .doesNotContain("SUBMITTED", "NOT_SUBMITTED", "加入済み");
        assertThat(rows(generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker),
                "doc.section.insurance"))
                .extracting(row -> row.value())
                .contains("有（提出済み）", "無（未提出）", "未確認")
                .doesNotContain("SUBMITTED", "NOT_SUBMITTED", "加入済み");
    }

    @Test
    void プレビューでは値が無いworker項目が未登録と出る() {
        com.ses.entity.ContractComplianceWorkerSnapshot worker = new com.ses.entity.ContractComplianceWorkerSnapshot();
        worker.setWorkerName("山田太郎");
        ComplianceDocumentGenerator.Content preview = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker, true);
        assertThat(rows(preview, "doc.section.worker"))
                .filteredOn(row -> row.labelKey().equals("doc.workerEmploymentTerm"))
                .extracting(row -> row.value()).containsExactly("未登録");
        assertThat(rows(preview, "doc.section.worker"))
                .filteredOn(row -> row.labelKey().equals("doc.workerGender"))
                .extracting(row -> row.value()).containsExactly("未登録");
        // 本番帳票（preview=false）では未登録と出さない（不足時は生成自体を止める）
        ComplianceDocumentGenerator.Content formal = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker);
        assertThat(rows(formal, "doc.section.worker"))
                .extracting(row -> row.value()).doesNotContain("未登録");
    }

    @Test
    void 対象外の人は帳票に日付ではなく対象外と理由が出る() {
        // #1025: 判定は生成時に snapshot へ固定した理由だけを見る
        ContractComplianceSnapshot indefinite = snapshot();
        indefinite.setLimitationExemptionType("INDEFINITE_EMPLOYMENT");
        indefinite.setLimitationExemptionBasis("雇用条件の登録（無期）");
        ComplianceDocumentGenerator.Content ledger = generator.build(contract(), indefinite,
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", null);
        assertThat(rows(ledger, "doc.section.limitation"))
                .extracting(row -> row.value())
                .contains("期間制限の対象外（無期雇用）／根拠：雇用条件の登録（無期）",
                        "期間制限の対象外（無期雇用）", "雇用条件の登録（無期）")
                .doesNotContain("2029年1月1日（月）", "2027年1月1日（金）");

        // worker snapshot の無期・60歳以上は生成日の値なので、これだけでは対象外と印字しない
        com.ses.entity.ContractComplianceWorkerSnapshot worker =
                new com.ses.entity.ContractComplianceWorkerSnapshot();
        worker.setWorkerName("山田太郎");
        worker.setIndefiniteWorkerFlag(1);
        worker.setAgeOver60Flag(1);
        ComplianceDocumentGenerator.Content limited = generator.build(contract(), snapshot(),
                ComplianceDocumentGenerator.TYPE_DISPATCH_LEDGER, "FULL", "山田太郎", worker);
        assertThat(rows(limited, "doc.section.limitation"))
                .extracting(row -> String.valueOf(row.value()))
                .contains("2029年1月1日（月）", "2027年1月1日（金）")
                .noneMatch(value -> value.contains("対象外"));

        ContractComplianceSnapshot s = snapshot();
        s.setLimitationExemptionType("AGE_60_OR_OVER");
        s.setLimitationExemptionBasis("生年月日と派遣開始日（60歳以上）");
        ComplianceDocumentGenerator.Content employment = generator.build(contract(), s,
                ComplianceDocumentGenerator.TYPE_EMPLOYMENT_CONDITIONS, "FULL", "山田太郎", null);
        assertThat(rows(employment, "doc.section.limitation"))
                .extracting(row -> row.value())
                .contains("期間制限の対象外（60歳以上）", "60歳以上")
                .doesNotContain("2029-01-01", "2027-01-01");
    }
}
