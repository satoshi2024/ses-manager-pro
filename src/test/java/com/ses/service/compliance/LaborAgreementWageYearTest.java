package com.ses.service.compliance;

import com.ses.entity.LaborAgreement;
import com.ses.entity.LaborAgreementWageCheck;
import com.ses.service.compliance.LaborAgreementWageYear.Status;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 労使協定の一般賃金の年度ごとの確認の判定（#1519）。 */
class LaborAgreementWageYearTest {

    private static LaborAgreement agreement(Integer concluded, Integer edited, String from, String to) {
        LaborAgreement agreement = new LaborAgreement();
        agreement.setId(1L);
        agreement.setConcludedWageFiscalYear(concluded);
        agreement.setGeneralWageFiscalYear(edited);
        agreement.setValidFrom(LocalDate.parse(from));
        agreement.setValidTo(LocalDate.parse(to));
        return agreement;
    }

    private static LaborAgreementWageCheck check(long id, int year, String result, Long documentId) {
        LaborAgreementWageCheck check = new LaborAgreementWageCheck();
        check.setId(id);
        check.setLaborAgreementId(1L);
        check.setFiscalYear(year);
        check.setResult(result);
        check.setDocumentId(documentId);
        return check;
    }

    @Test
    void 締結したときの年度は確認済みで次の年度は記録と確認書がそろうまで未確認() {
        LaborAgreement agreement = agreement(2026, 2026, "2026-04-01", "2028-03-31");
        assertThat(LaborAgreementWageYear.statusOf(agreement, List.of(), 2026)).isEqualTo(Status.CONFIRMED);
        assertThat(LaborAgreementWageYear.statusOf(agreement, List.of(), 2027)).isEqualTo(Status.UNCONFIRMED);
        assertThat(LaborAgreementWageYear.statusOf(agreement,
                List.of(check(1, 2027, "EQUAL_OR_ABOVE", null)), 2027)).isEqualTo(Status.DOCUMENT_MISSING);
        assertThat(LaborAgreementWageYear.statusOf(agreement,
                List.of(check(1, 2027, "EQUAL_OR_ABOVE", 9L)), 2027)).isEqualTo(Status.CONFIRMED);
    }

    @Test
    void 年度の欄だけを進めても確認済みにならず下げれば下げた年度までになる() {
        assertThat(LaborAgreementWageYear.statusOf(
                agreement(2026, 2027, "2026-04-01", "2028-03-31"), List.of(), 2027))
                .isEqualTo(Status.UNCONFIRMED);
        assertThat(LaborAgreementWageYear.statusOf(
                agreement(2026, 2025, "2026-04-01", "2028-03-31"), List.of(), 2026))
                .isEqualTo(Status.UNCONFIRMED);
        // 年度が未登録の協定は、有効期間が始まる年度までを締結したときの年度とみなす。
        LaborAgreement unknown = agreement(null, null, "2026-04-01", "2028-03-31");
        assertThat(LaborAgreementWageYear.statusOf(unknown, List.of(), 2026)).isEqualTo(Status.CONFIRMED);
        assertThat(LaborAgreementWageYear.statusOf(unknown, List.of(), 2027)).isEqualTo(Status.UNCONFIRMED);
        unknown.setGeneralWageFiscalYear(2027);
        assertThat(LaborAgreementWageYear.statusOf(unknown, List.of(), 2027)).isEqualTo(Status.UNCONFIRMED);
    }

    @Test
    void 下回る記録は確認書があっても確認済みにならず同じ年度は新しい記録を使う() {
        LaborAgreement agreement = agreement(2026, 2026, "2026-04-01", "2028-03-31");
        LaborAgreementWageCheck below = check(1, 2027, "BELOW", 9L);
        assertThat(LaborAgreementWageYear.statusOf(agreement, List.of(below), 2027)).isEqualTo(Status.BELOW);
        assertThat(LaborAgreementWageYear.statusOf(agreement,
                List.of(check(2, 2027, "EQUAL_OR_ABOVE", 10L), below), 2027)).isEqualTo(Status.CONFIRMED);
        assertThat(LaborAgreementWageYear.statusOf(agreement,
                List.of(check(3, 2026, "BELOW", null)), 2026)).isEqualTo(Status.BELOW);
    }

    @Test
    void 三月三十一日に終わる協定は次の年度をまたがない() {
        LocalDate base = LocalDate.parse("2027-01-10");
        assertThat(LaborAgreementWageYear.nextApril1(base)).isEqualTo("2027-04-01");
        assertThat(LaborAgreementWageYear.nextApril1(LocalDate.parse("2027-04-01"))).isEqualTo("2028-04-01");
        assertThat(LaborAgreementWageYear.spansNextApril1(
                agreement(2026, 2026, "2026-04-01", "2027-03-31"), base)).isFalse();
        assertThat(LaborAgreementWageYear.spansNextApril1(
                agreement(2026, 2026, "2026-04-01", "2027-04-01"), base)).isTrue();
        assertThat(LaborAgreementWageYear.spansNextApril1(
                agreement(2027, 2027, "2027-04-01", "2028-03-31"), base)).isFalse();
    }
}
