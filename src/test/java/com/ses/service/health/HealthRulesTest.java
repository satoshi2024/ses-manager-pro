package com.ses.service.health;

import com.ses.entity.HealthCheckupItemDef;
import com.ses.entity.HealthWorker;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 健康管理の境界（#1260〜#1263）。数値・点数・判定の列が無い前提の判定だけを固定する。 */
class HealthRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    private HealthWorker worker(int weekly, int standard, Integer expectedMonths, boolean indefinite) {
        HealthWorker worker = new HealthWorker();
        worker.setWeeklyScheduledMinutes(weekly);
        worker.setStandardWeeklyMinutes(standard);
        worker.setExpectedEmploymentMonths(expectedMonths);
        worker.setIndefiniteFlag(indefinite ? 1 : 0);
        worker.setSpecificWorkFlag(0);
        return worker;
    }

    @Test
    void 年度は4月始まり_1から3月は前年度() {
        assertEquals(2025, HealthRules.fiscalYear(LocalDate.of(2026, 1, 1)));
        assertEquals(2025, HealthRules.fiscalYear(LocalDate.of(2026, 3, 31)));
        assertEquals(2026, HealthRules.fiscalYear(LocalDate.of(2026, 4, 1)));
        assertEquals(2026, HealthRules.fiscalYear(LocalDate.of(2026, 12, 31)));
    }

    @Test
    void 対象判定は4分の3ちょうどで対象_2分の1で望ましい() {
        // 通常2400分。1800分=4分の3ちょうど、1200分=2分の1ちょうど。
        assertTrue(HealthRules.eligibility(worker(1800, 2400, 12, false), false, TODAY).eligible());
        var recommended = HealthRules.eligibility(worker(1200, 2400, 12, false), false, TODAY);
        assertFalse(recommended.eligible());
        assertTrue(recommended.recommended());
        assertFalse(HealthRules.eligibility(worker(1199, 2400, 12, false), false, TODAY).recommended());
        assertFalse(HealthRules.eligibility(worker(1799, 2400, 12, false), false, TODAY).eligible());
    }

    @Test
    void 雇用見込みは健診1年_特定業務6か月() {
        assertFalse(HealthRules.eligibility(worker(2400, 2400, 11, false), false, TODAY).eligible());
        assertTrue(HealthRules.eligibility(worker(2400, 2400, null, true), false, TODAY).eligible());
        HealthWorker specific = worker(2400, 2400, 6, false);
        specific.setSpecificWorkFlag(1);
        assertTrue(HealthRules.eligibility(specific, true, TODAY).eligible());
        specific.setExpectedEmploymentMonths(5);
        assertFalse(HealthRules.eligibility(specific, true, TODAY).eligible());
        // 特定業務でない人は特定業務健診の対象にならない。
        specific.setExpectedEmploymentMonths(24);
        specific.setSpecificWorkFlag(0);
        assertFalse(HealthRules.eligibility(specific, true, TODAY).eligible());
    }

    @Test
    void 退職済みと上書き() {
        HealthWorker retired = worker(2400, 2400, null, true);
        retired.setRetirementDate(TODAY.minusDays(1));
        assertFalse(HealthRules.eligibility(retired, false, TODAY).eligible());
        var base = HealthRules.eligibility(worker(600, 2400, 12, false), false, TODAY);
        assertTrue(HealthRules.withOverride(base, "ELIGIBLE").eligible());
        assertFalse(HealthRules.withOverride(
                HealthRules.eligibility(worker(2400, 2400, 12, false), false, TODAY), "INELIGIBLE").eligible());
    }

    @Test
    void 項目は受診日で切り替わる_2027年4月() {
        HealthCheckupItemDef sputum = new HealthCheckupItemDef();
        sputum.setValidTo(LocalDate.of(2027, 3, 31));
        HealthCheckupItemDef creatinine = new HealthCheckupItemDef();
        creatinine.setValidFrom(LocalDate.of(2027, 4, 1));
        assertTrue(HealthRules.itemValidOn(sputum, LocalDate.of(2027, 3, 31)));
        assertFalse(HealthRules.itemValidOn(sputum, LocalDate.of(2027, 4, 1)));
        assertFalse(HealthRules.itemValidOn(creatinine, LocalDate.of(2027, 3, 31)));
        assertTrue(HealthRules.itemValidOn(creatinine, LocalDate.of(2027, 4, 1)));
    }

    @Test
    void 省略は35歳と40歳以上でできない() {
        HealthCheckupItemDef blood = new HealthCheckupItemDef();
        blood.setOmittableFlag(1);
        blood.setOmitMaxAge(39);
        blood.setOmitAlwaysAges("35");
        LocalDate taken = LocalDate.of(2026, 6, 1);
        assertTrue(HealthRules.canOmitByDoctor(blood, LocalDate.of(1992, 6, 1), taken));   // 34歳
        assertFalse(HealthRules.canOmitByDoctor(blood, LocalDate.of(1991, 6, 1), taken));  // 35歳
        assertTrue(HealthRules.canOmitByDoctor(blood, LocalDate.of(1987, 6, 1), taken));   // 39歳
        assertFalse(HealthRules.canOmitByDoctor(blood, LocalDate.of(1986, 6, 1), taken));  // 40歳
        blood.setOmittableFlag(0);
        assertFalse(HealthRules.canOmitByDoctor(blood, LocalDate.of(1992, 6, 1), taken));
    }

    @Test
    void 胸部エックス線は20_25_30_35歳と40歳以上で省略できない() {
        HealthCheckupItemDef chest = new HealthCheckupItemDef();
        chest.setOmittableFlag(1);
        chest.setOmitMaxAge(39);
        chest.setOmitAlwaysAges("20,25,30,35");
        LocalDate taken = LocalDate.of(2026, 6, 1);

        // 省略できない年齢（20・25・30・35・40歳）
        for (int age : List.of(20, 25, 30, 35, 40)) {
            assertFalse(HealthRules.canOmitByDoctor(chest, taken.minusYears(age), taken),
                    age + "歳は省略不可");
            // 誕生日の前日は1歳若いため省略できる
            assertTrue(HealthRules.canOmitByDoctor(chest, taken.minusYears(age).plusDays(1), taken),
                    age + "歳の誕生日の前日は省略可");
        }
        // 省略できる年齢（19・21・24・26・29・31・34・36・39歳）
        for (int age : List.of(19, 21, 24, 26, 29, 31, 34, 36, 39)) {
            assertTrue(HealthRules.canOmitByDoctor(chest, taken.minusYears(age), taken),
                    age + "歳は省略可");
        }

        // 貧血等の5項目は '35' のままで、20・25・30歳は省略でき、35歳・40歳以上は断る
        HealthCheckupItemDef other = new HealthCheckupItemDef();
        other.setOmittableFlag(1);
        other.setOmitMaxAge(39);
        other.setOmitAlwaysAges("35");
        for (int age : List.of(20, 25, 30, 34, 36, 39)) {
            assertTrue(HealthRules.canOmitByDoctor(other, taken.minusYears(age), taken),
                    "他項目で" + age + "歳は省略可");
        }
        for (int age : List.of(35, 40)) {
            assertFalse(HealthRules.canOmitByDoctor(other, taken.minusYears(age), taken),
                    "他項目で" + age + "歳は省略不可");
        }
    }

    @Test
    void 期限は前回から1年_特定業務6か月_意見3か月() {
        assertEquals(LocalDate.of(2027, 2, 28), HealthRules.dueDate(LocalDate.of(2026, 2, 28), false));
        assertEquals(LocalDate.of(2026, 8, 28), HealthRules.dueDate(LocalDate.of(2026, 2, 28), true));
        assertNull(HealthRules.dueDate(null, false));
        assertEquals(LocalDate.of(2026, 4, 30), HealthRules.opinionDueDate(LocalDate.of(2026, 1, 31)));
    }

    @Test
    void 長時間は80時間ちょうど対象外_1分超で対象() {
        // 28日月: 基準は 28/7*40=160時間。80時間超の境目は 240時間=14400分。
        YearMonth feb28 = YearMonth.of(2026, 2);
        assertFalse(HealthRules.isLongHoursTarget(14400, feb28));
        assertTrue(HealthRules.isLongHoursTarget(14401, feb28));
        assertEquals(1, HealthRules.excessMinutes(14401, feb28));
        // 31日月: 基準 31/7*2400分。境目の分を式で確かめる（丸めない）。
        YearMonth jan31 = YearMonth.of(2026, 1);
        long boundary = (31L * 2400 + 4800L * 7) / 7; // 境目以下で最大の分
        assertFalse(HealthRules.isLongHoursTarget(boundary, jan31));
        assertTrue(HealthRules.isLongHoursTarget(boundary + 1, jan31));
        // 29日（うるう年）・30日も同じ式。
        assertFalse(HealthRules.isLongHoursTarget((29L * 2400 + 4800L * 7) / 7, YearMonth.of(2028, 2)));
        assertTrue(HealthRules.isLongHoursTarget((30L * 2400 + 4800L * 7) / 7 + 1, YearMonth.of(2026, 4)));
    }

    @Test
    void ストレスチェック義務と集団分析10人() {
        LocalDate mandatoryFrom = LocalDate.of(2028, 4, 1);
        assertEquals("MANDATORY", HealthRules.stressObligation(50, TODAY, mandatoryFrom));
        assertEquals("EFFORT", HealthRules.stressObligation(49, LocalDate.of(2028, 3, 31), mandatoryFrom));
        assertEquals("MANDATORY", HealthRules.stressObligation(49, LocalDate.of(2028, 4, 1), mandatoryFrom));
        assertFalse(HealthRules.groupAnalysisAllowed(9));
        assertTrue(HealthRules.groupAnalysisAllowed(10));
    }

    @Test
    void CSV見出しは未知の列を拒む() {
        List<String> allowed = List.of("worker_id", "taken_flag");
        assertTrue(HealthRules.headerAllowed(List.of("worker_id", "taken_flag"), allowed));
        assertFalse(HealthRules.headerAllowed(List.of("worker_id", "taken_flag", "score"), allowed));
        assertFalse(HealthRules.headerAllowed(List.of("worker_id"), allowed));
        assertFalse(HealthRules.headerAllowed(List.of("worker_id", "worker_id", "taken_flag"), allowed));
    }
}
