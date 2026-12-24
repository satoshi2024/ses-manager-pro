package com.ses.service.labor;

import com.ses.entity.LaborCondition;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 有期契約の期限計算（#1259）の境界値。 */
class LaborDeadlineCalculatorTest {

    private static long seq = 0;

    private LaborCondition fixed(String start, String end, String renewalType) {
        LaborCondition c = new LaborCondition();
        c.setId(++seq);
        c.setStatus(LaborCondition.STATUS_CONFIRMED);
        c.setRevisionReason(LaborCondition.REASON_RENEWAL);
        c.setTermType(LaborCondition.TERM_FIXED);
        c.setContractStartDate(LocalDate.parse(start));
        c.setContractEndDate(LocalDate.parse(end));
        c.setEffectiveFrom(LocalDate.parse(start));
        c.setEffectiveTo(LocalDate.parse(end));
        c.setRenewalType(renewalType);
        return c;
    }

    private List<LaborCondition> yearlyContracts(int count, String firstStart) {
        List<LaborCondition> list = new ArrayList<>();
        LocalDate start = LocalDate.parse(firstStart);
        for (int i = 0; i < count; i++) {
            LocalDate s = start.plusYears(i);
            list.add(fixed(s.toString(), s.plusYears(1).minusDays(1).toString(), "POSSIBLE"));
        }
        return list;
    }

    @Test
    void 更新2回では予告不要で3回では予告期限が出る() {
        // 1年ちょうどの契約を3本（更新2回）。通算1年超のため予告は要る点に注意し、
        // ここでは短い契約で回数の境だけを見る。
        List<LaborCondition> twoRenewals = List.of(
                fixed("2026-01-01", "2026-03-31", "POSSIBLE"),
                fixed("2026-04-01", "2026-06-30", "POSSIBLE"),
                fixed("2026-07-01", "2026-09-30", "POSSIBLE"));
        LaborDeadlineCalculator.Result r2 = LaborDeadlineCalculator.calculate(twoRenewals, null);
        assertEquals(2, r2.renewalCount());
        assertFalse(r2.nonRenewalNoticeRequired());

        List<LaborCondition> threeRenewals = new ArrayList<>(twoRenewals);
        threeRenewals.add(fixed("2026-10-01", "2026-12-31", "POSSIBLE"));
        LaborDeadlineCalculator.Result r3 = LaborDeadlineCalculator.calculate(threeRenewals, null);
        assertEquals(3, r3.renewalCount());
        assertTrue(r3.nonRenewalNoticeRequired());
        assertEquals(LocalDate.of(2026, 12, 1), r3.nonRenewalNoticeDeadline());
    }

    @Test
    void ちょうど1年では予告不要で1年を超えると要る() {
        LaborDeadlineCalculator.Result exact = LaborDeadlineCalculator.calculate(
                List.of(fixed("2026-04-01", "2027-03-31", "POSSIBLE")), null);
        assertFalse(exact.nonRenewalNoticeRequired());

        LaborDeadlineCalculator.Result over = LaborDeadlineCalculator.calculate(
                List.of(fixed("2026-04-01", "2027-04-01", "POSSIBLE")), null);
        assertTrue(over.nonRenewalNoticeRequired());
        assertEquals(LocalDate.of(2027, 3, 2), over.nonRenewalNoticeDeadline());
    }

    @Test
    void 更新しないと明示した契約には予告が要らない() {
        LaborDeadlineCalculator.Result r = LaborDeadlineCalculator.calculate(
                yearlyContracts(5, "2022-04-01").stream()
                        .peek(c -> c.setRenewalType("NONE")).toList(), null);
        assertFalse(r.nonRenewalNoticeRequired());
        assertNull(r.nonRenewalNoticeDeadline());
    }

    @Test
    void 通算5年を超える契約で無期転換が申し込める() {
        // 2021-04-01開始、5年ちょうど（2026-03-31終了）ではまだ申し込めない。
        LaborDeadlineCalculator.Result exact = LaborDeadlineCalculator.calculate(
                yearlyContracts(5, "2021-04-01"), null);
        assertFalse(exact.conversionApplicable());

        // 6本目（2026-04-01〜2027-03-31）は通算5年を超える。
        LaborDeadlineCalculator.Result over = LaborDeadlineCalculator.calculate(
                yearlyContracts(6, "2021-04-01"), null);
        assertTrue(over.conversionApplicable());
        assertEquals(LocalDate.of(2026, 4, 1), over.conversionEligibleFrom());
    }

    @Test
    void 二千十三年四月一日より前の契約は通算に入れない() {
        List<LaborCondition> contracts = List.of(
                fixed("2012-04-01", "2013-03-31", "POSSIBLE"),
                fixed("2013-04-01", "2014-03-31", "POSSIBLE"));
        LaborDeadlineCalculator.Result r = LaborDeadlineCalculator.calculate(contracts, null);
        assertEquals(LocalDate.of(2013, 4, 1), r.continuousStartDate());
    }

    @Test
    void 契約の間が空いた人は確認が必要で自動では決めない() {
        List<LaborCondition> contracts = List.of(
                fixed("2020-04-01", "2021-03-31", "POSSIBLE"),
                fixed("2022-04-01", "2027-04-30", "POSSIBLE"));
        LaborDeadlineCalculator.Result unjudged =
                LaborDeadlineCalculator.calculate(contracts, null);
        assertTrue(unjudged.coolingNeedsConfirmation());
        assertFalse(unjudged.conversionApplicable());

        LaborDeadlineCalculator.Result reset =
                LaborDeadlineCalculator.calculate(contracts, "RESET");
        assertFalse(reset.coolingNeedsConfirmation());
        assertEquals(LocalDate.of(2022, 4, 1), reset.continuousStartDate());
        assertTrue(reset.conversionApplicable());

        LaborDeadlineCalculator.Result continuous =
                LaborDeadlineCalculator.calculate(contracts, "CONTINUOUS");
        assertEquals(LocalDate.of(2020, 4, 1), continuous.continuousStartDate());
    }

    @Test
    void 特例は認定記録がある人だけに使う() {
        List<LaborCondition> contracts = yearlyContracts(6, "2021-04-01");
        LaborCondition latest = contracts.get(contracts.size() - 1);
        latest.setSpecialExceptionType("HIGHLY_SKILLED");
        // 認定の記録が無ければ特例は使わず、通常の5年で申し込める。
        assertTrue(LaborDeadlineCalculator.calculate(contracts, null).conversionApplicable());

        latest.setSpecialExceptionDetail("認定番号TEST-001");
        assertFalse(LaborDeadlineCalculator.calculate(contracts, null).conversionApplicable());

        latest.setSpecialExceptionType("POST_RETIREMENT");
        latest.setSpecialExceptionEndDate(LocalDate.of(2027, 3, 31));
        assertFalse(LaborDeadlineCalculator.calculate(contracts, null).conversionApplicable());
    }

    @Test
    void うるう年と月末の予告期限() {
        LaborDeadlineCalculator.Result r = LaborDeadlineCalculator.calculate(
                List.of(fixed("2027-02-01", "2028-02-29", "POSSIBLE")), null);
        assertTrue(r.nonRenewalNoticeRequired());
        assertEquals(LocalDate.of(2028, 1, 30), r.nonRenewalNoticeDeadline());
    }
}
