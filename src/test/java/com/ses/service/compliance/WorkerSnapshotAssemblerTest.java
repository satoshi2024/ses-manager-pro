package com.ses.service.compliance;

import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerDispatchEmployment;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1021 HK-02: worker snapshot 組み立ての単体試験。
 * 年齢区分は派遣開始日で判定する（44/45/59/60/17歳、誕生日の前日・当日）。
 * 不足項目は推測で埋めず列挙する。
 */
class WorkerSnapshotAssemblerTest {

    private static final LocalDate DISPATCH_START = LocalDate.of(2026, 4, 1);

    private Engineer engineer(LocalDate birthDate) {
        Engineer engineer = new Engineer();
        engineer.setId(10L);
        engineer.setFullName("試験 太郎");
        engineer.setGender("男性");
        engineer.setBirthDate(birthDate);
        engineer.setEmploymentType("正社員");
        return engineer;
    }

    private EngineerDispatchEmployment fixedTerm() {
        EngineerDispatchEmployment employment = new EngineerDispatchEmployment();
        employment.setId(1L);
        employment.setEngineerId(10L);
        employment.setEmploymentTermType(EngineerDispatchEmployment.TERM_FIXED_TERM);
        employment.setEmploymentStartDate(LocalDate.of(2025, 4, 1));
        employment.setEmploymentEndDate(LocalDate.of(2027, 3, 31));
        employment.setContinuousEmploymentStartDate(LocalDate.of(2025, 4, 1));
        employment.setValidFrom(LocalDate.of(2025, 4, 1));
        return employment;
    }

    private WorkerSnapshotAssembler.Assessment assess(LocalDate birthDate) {
        return WorkerSnapshotAssembler.assess(engineer(birthDate), fixedTerm(),
                new ContractComplianceProfile(), DISPATCH_START, DISPATCH_START, "試験株式会社");
    }

    @Test
    void 派遣開始日に44歳はその他で45歳は45歳以上() {
        // 派遣開始日が45歳の誕生日の前日 → 44歳
        var dayBefore = assess(LocalDate.of(1981, 4, 2));
        assertThat(dayBefore.candidate().getAgeBand()).isEqualTo("その他");
        assertThat(dayBefore.candidate().getAgeOver60Flag()).isEqualTo(0);
        // 派遣開始日が45歳の誕生日当日 → 45歳
        var birthday = assess(LocalDate.of(1981, 4, 1));
        assertThat(birthday.candidate().getAgeBand()).isEqualTo("45歳以上");
        assertThat(birthday.candidate().getAgeAtReferenceDate()).isEqualTo(DISPATCH_START);
    }

    @Test
    void 派遣開始日に59歳は60歳以上でなく60歳は60歳以上() {
        var fiftyNine = assess(LocalDate.of(1966, 4, 2));
        assertThat(fiftyNine.candidate().getAgeBand()).isEqualTo("45歳以上");
        assertThat(fiftyNine.candidate().getAgeOver60Flag()).isEqualTo(0);
        var sixty = assess(LocalDate.of(1966, 4, 1));
        assertThat(sixty.candidate().getAgeBand()).isEqualTo("45歳以上");
        assertThat(sixty.candidate().getAgeOver60Flag()).isEqualTo(1);
    }

    @Test
    void 派遣開始日に17歳は年齢を出し18歳はその他() {
        var seventeen = assess(LocalDate.of(2008, 4, 2));
        assertThat(seventeen.candidate().getAgeBand()).isEqualTo("17歳");
        var eighteen = assess(LocalDate.of(2008, 4, 1));
        assertThat(eighteen.candidate().getAgeBand()).isEqualTo("その他");
    }

    @Test
    void 有期の雇用条件と氏名と雇用主と保険が候補に入る() {
        ContractComplianceProfile profile = new ContractComplianceProfile();
        profile.setHealthInsuranceStatus("NOT_SUBMITTED");
        profile.setHealthInsuranceMissingReason("加入手続中");
        profile.setHealthInsuranceExpectedDate(LocalDate.of(2026, 5, 1));
        var assessment = WorkerSnapshotAssembler.assess(engineer(LocalDate.of(1990, 4, 1)),
                fixedTerm(), profile, DISPATCH_START, DISPATCH_START, "試験株式会社");
        assertThat(assessment.complete()).isTrue();
        var candidate = assessment.candidate();
        assertThat(candidate.getWorkerName()).isEqualTo("試験 太郎");
        assertThat(candidate.getEmployerName()).isEqualTo("試験株式会社");
        assertThat(candidate.getEmploymentTermType()).isEqualTo("FIXED_TERM");
        assertThat(candidate.getEmploymentFrom()).isEqualTo(LocalDate.of(2025, 4, 1));
        assertThat(candidate.getEmploymentTo()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(candidate.getIndefiniteWorkerFlag()).isEqualTo(0);
        assertThat(candidate.getHealthInsuranceStatus()).isEqualTo("NOT_SUBMITTED");
        assertThat(candidate.getHealthInsuranceMissingReason()).isEqualTo("加入手続中");
        assertThat(candidate.getHealthInsuranceExpectedDate()).isEqualTo(LocalDate.of(2026, 5, 1));
    }

    @Test
    void 無期は終了日を印字せず無期フラグが立つ() {
        EngineerDispatchEmployment employment = fixedTerm();
        employment.setEmploymentTermType(EngineerDispatchEmployment.TERM_INDEFINITE);
        employment.setEmploymentEndDate(LocalDate.of(2027, 3, 31));
        var assessment = WorkerSnapshotAssembler.assess(engineer(LocalDate.of(1990, 4, 1)),
                employment, new ContractComplianceProfile(), DISPATCH_START, DISPATCH_START, "試験株式会社");
        assertThat(assessment.complete()).isTrue();
        assertThat(assessment.candidate().getIndefiniteWorkerFlag()).isEqualTo(1);
        assertThat(assessment.candidate().getEmploymentTo()).isNull();
    }

    @Test
    void 雇用条件未登録と生年月日と性別の空は不足項目になる() {
        Engineer engineer = engineer(null);
        engineer.setGender(null);
        var assessment = WorkerSnapshotAssembler.assess(engineer, null,
                new ContractComplianceProfile(), DISPATCH_START, DISPATCH_START, "試験株式会社");
        assertThat(assessment.complete()).isFalse();
        assertThat(assessment.missingLabelsJa())
                .contains("雇用条件（無期・有期の別、雇用契約期間）", "生年月日", "性別");
        // 正社員であることから無期と推測しない
        assertThat(assessment.candidate().getEmploymentTermType()).isNull();
    }

    @Test
    void 有期で終了日が無ければ不足項目になる() {
        EngineerDispatchEmployment employment = fixedTerm();
        employment.setEmploymentEndDate(null);
        var assessment = WorkerSnapshotAssembler.assess(engineer(LocalDate.of(1990, 4, 1)),
                employment, new ContractComplianceProfile(), DISPATCH_START, DISPATCH_START, "試験株式会社");
        assertThat(assessment.missingLabelsJa()).contains("雇用契約期間（終了日）");
    }

    @Test
    void 派遣開始日に有効な雇用条件の行を選ぶ() {
        EngineerDispatchEmployment old = fixedTerm();
        old.setId(1L);
        old.setValidFrom(LocalDate.of(2024, 4, 1));
        old.setValidTo(LocalDate.of(2025, 3, 31));
        EngineerDispatchEmployment current = fixedTerm();
        current.setId(2L);
        current.setValidFrom(LocalDate.of(2025, 4, 1));
        current.setValidTo(null);
        EngineerDispatchEmployment future = fixedTerm();
        future.setId(3L);
        future.setValidFrom(LocalDate.of(2027, 4, 1));
        assertThat(WorkerSnapshotAssembler.selectValidAt(List.of(old, current, future), DISPATCH_START))
                .isSameAs(current);
        // valid_to 当日はまだ有効
        assertThat(WorkerSnapshotAssembler.selectValidAt(List.of(old), LocalDate.of(2025, 3, 31)))
                .isSameAs(old);
        assertThat(WorkerSnapshotAssembler.selectValidAt(List.of(old), DISPATCH_START)).isNull();
    }

    @Test
    void 内容が変わればhashが変わる() {
        var first = assess(LocalDate.of(1990, 4, 1)).candidate();
        var second = assess(LocalDate.of(1990, 4, 1)).candidate();
        assertThat(WorkerSnapshotAssembler.contentHash(first))
                .isEqualTo(WorkerSnapshotAssembler.contentHash(second));
        second.setEmploymentTo(LocalDate.of(2028, 3, 31));
        assertThat(WorkerSnapshotAssembler.contentHash(first))
                .isNotEqualTo(WorkerSnapshotAssembler.contentHash(second));
    }

    @Test
    void 派遣の途中で60歳になると60歳以上の別だけが変わり年齢区分は開始日のまま() {
        // 60歳の誕生日は派遣開始後の2026-07-01
        Engineer engineer = engineer(LocalDate.of(1966, 7, 1));
        var before = WorkerSnapshotAssembler.assess(engineer, fixedTerm(), new ContractComplianceProfile(),
                DISPATCH_START, LocalDate.of(2026, 6, 30), "試験株式会社").candidate();
        var after = WorkerSnapshotAssembler.assess(engineer, fixedTerm(), new ContractComplianceProfile(),
                DISPATCH_START, LocalDate.of(2026, 7, 1), "試験株式会社").candidate();
        assertThat(before.getAgeOver60Flag()).isEqualTo(0);
        assertThat(after.getAgeOver60Flag()).isEqualTo(1);
        assertThat(after.getAgeBand()).isEqualTo(before.getAgeBand());
        assertThat(after.getAgeAtReferenceDate()).isEqualTo(DISPATCH_START);
        assertThat(WorkerSnapshotAssembler.clientNoticeChanges(before, after))
                .containsExactly(WorkerSnapshotAssembler.CHANGE_AGE_OVER_60);
    }

    @Test
    void 内容が同じなら日が変わっても候補は同じで変更通知も要らない() {
        Engineer engineer = engineer(LocalDate.of(1990, 4, 1));
        var first = WorkerSnapshotAssembler.assess(engineer, fixedTerm(), new ContractComplianceProfile(),
                DISPATCH_START, LocalDate.of(2026, 6, 1), "試験株式会社").candidate();
        var later = WorkerSnapshotAssembler.assess(engineer, fixedTerm(), new ContractComplianceProfile(),
                DISPATCH_START, LocalDate.of(2026, 9, 1), "試験株式会社").candidate();
        assertThat(later).usingRecursiveComparison().isEqualTo(first);
        assertThat(WorkerSnapshotAssembler.clientNoticeChanges(first, later)).isEmpty();
    }
}
