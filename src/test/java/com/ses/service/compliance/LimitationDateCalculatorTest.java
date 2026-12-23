package com.ses.service.compliance;

import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/**
 * 抵触日算定（#1025 HK-06）。
 * 旧期待値は法令の数え方に合わせて直した:
 * - 個人単位の上限は12か月ではなく36か月（2026-12-01開始 → 2029-12-01）。
 * - クーリングは30日ではなく3か月（終了2027-03-31 → 再開2027-07-01は続き、07-02は数え直し）。
 * - 組織単位は名前だけでなく同じ就業事業所の中で比べる（別顧客の同名をつなげない）。
 * - 事業所単位の参考値は同じ要員だけでなく全要員の派遣で数える。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LimitationDateCalculatorTest {

    @Mock
    private SystemConfigService systemConfigService;

    private LimitationDateCalculator calculator;

    @BeforeEach
    void setUp() {
        // 既定値どおり: 上限36か月・クーリング3か月
        lenient().when(systemConfigService.getInt(anyString(), eq(36))).thenReturn(36);
        lenient().when(systemConfigService.getInt(anyString(), eq(3))).thenReturn(3);
        calculator = new LimitationDateCalculator(systemConfigService);
    }

    private LimitationDateCalculator.ChainContract c(long id, long engineer, String start, String end,
                                                     Long workplace, Long unit, String org) {
        return new LimitationDateCalculator.ChainContract(id, engineer, "派遣", "稼動中",
                LocalDate.parse(start), end == null ? null : LocalDate.parse(end),
                1L, workplace, unit, org);
    }

    private LimitationDateCalculator.ChainContract c(long id, String start, String end,
                                                     Long workplace, String org) {
        return c(id, 100L, start, end, workplace, null, org);
    }

    @Test
    void 有期の人は個人単位も事業所単位も36か月() {
        // 受入れ基準: 2026-12-01に始めた有期の人 → 個人単位2029-12-01
        var target = c(1, "2026-12-01", "2027-11-30", 100L, "開発部");
        var dates = calculator.compute(LocalDate.parse("2026-12-01"), 100L, "開発部", List.of(target));
        assertEquals(LocalDate.parse("2029-12-01"), dates.organizationDate());
        assertEquals(LocalDate.parse("2029-12-01"), dates.workplaceDate());
    }

    @Test
    void 事業所単位の参考値は全要員の派遣で数える() {
        // 受入れ基準: Aが2025-04-01、Bが2026-12-01に同じ事業所で開始 → Bの参考値は2028-04-01
        var a = c(1, 100L, "2025-04-01", "2026-11-30", 100L, 10L, "開発部");
        var b = c(2, 200L, "2026-12-01", "2027-11-30", 100L, 20L, "運用部");
        var reference = calculator.workplaceReferenceChain(b, List.of(a, b));
        assertEquals(LocalDate.parse("2028-04-01"), reference.date());
        assertEquals(1L, reference.originContractId());
        assertEquals(List.of(1L, 2L), reference.countedContractIds());
        // 個人単位はB自身の起点
        assertEquals(LocalDate.parse("2029-12-01"),
                calculator.personalChain(b, List.of(a, b)).date());
    }

    @Test
    void クーリングは終了日の翌日プラス3か月より後に始まるときだけ数え直す() {
        // 受入れ基準: 終了2027-03-31 → 再開2027-07-01は続き、2027-07-02は数え直し
        var first = c(1, "2026-04-01", "2027-03-31", 100L, "開発部");
        var resume0701 = c(2, "2027-07-01", "2028-03-31", 100L, "開発部");
        var resume0702 = c(2, "2027-07-02", "2028-03-31", 100L, "開発部");
        assertEquals(LocalDate.parse("2029-04-01"),
                calculator.personalChain(resume0701, List.of(first, resume0701)).date(),
                "2027-07-01再開は続きとして起点2026-04-01から数える");
        assertEquals(LocalDate.parse("2030-07-02"),
                calculator.personalChain(resume0702, List.of(first, resume0702)).date(),
                "2027-07-02再開は数え直して起点2027-07-02から数える");
    }

    @Test
    void クーリングの月末とうるう年() {
        // 終了2027-01-31 → 翌日2027-02-01+3か月=2027-05-01まで続き、05-02は数え直し
        assertContinues("2026-02-01", "2027-01-31", "2027-05-01", "2027-05-02");
        // 終了2027-02-28 → 翌日2027-03-01+3か月=2027-06-01まで続き、06-02は数え直し
        assertContinues("2026-03-01", "2027-02-28", "2027-06-01", "2027-06-02");
        // うるう年: 終了2028-02-29 → 翌日2028-03-01+3か月=2028-06-01まで続き、06-02は数え直し
        assertContinues("2027-03-01", "2028-02-29", "2028-06-01", "2028-06-02");
        // 終了2027-10-31 → 翌日2027-11-01+3か月=2028-02-01まで続き、02-02は数え直し
        assertContinues("2026-11-01", "2027-10-31", "2028-02-01", "2028-02-02");
        // 終了2027-01-30 → 翌日2027-01-31+3か月=2027-04-30（月末へ寄る）まで続き、05-01は数え直し
        assertContinues("2026-02-01", "2027-01-30", "2027-04-30", "2027-05-01");
    }

    private void assertContinues(String firstStart, String firstEnd, String resume, String resumeAfter) {
        var first = c(1, firstStart, firstEnd, 100L, "開発部");
        var continued = c(2, resume, null, 100L, "開発部");
        var restarted = c(2, resumeAfter, null, 100L, "開発部");
        assertEquals(LocalDate.parse(firstStart).plusMonths(36),
                calculator.personalChain(continued, List.of(first, continued)).date(),
                firstEnd + "終了→" + resume + "再開は続き");
        assertEquals(LocalDate.parse(resumeAfter).plusMonths(36),
                calculator.personalChain(restarted, List.of(first, restarted)).date(),
                firstEnd + "終了→" + resumeAfter + "再開は数え直し");
    }

    @Test
    void 別の顧客の同じ名前の組織単位は数えない() {
        // 旧・未登録契約同士でも、就業事業所が違えば名前が同じでもつなげない
        var otherCustomer = new LimitationDateCalculator.ChainContract(
                1L, 100L, "派遣", "終了", LocalDate.parse("2025-04-01"), LocalDate.parse("2026-11-30"),
                2L, 200L, null, "開発部");
        var target = c(2, "2026-12-01", "2027-11-30", 100L, "開発部");
        var personal = calculator.personalChain(target, List.of(otherCustomer, target));
        assertEquals(LocalDate.parse("2029-12-01"), personal.date());
        assertEquals(List.of(2L), personal.countedContractIds());
    }

    @Test
    void 同じ事業所の別の組織単位は個人単位では別で事業所単位では同じ() {
        var first = c(1, 100L, "2025-04-01", "2026-11-30", 100L, 10L, "開発部");
        var target = c(2, 100L, "2026-12-01", "2027-11-30", 100L, 20L, "運用部");
        assertEquals(LocalDate.parse("2029-12-01"),
                calculator.personalChain(target, List.of(first, target)).date());
        assertEquals(LocalDate.parse("2028-04-01"),
                calculator.workplaceReferenceChain(target, List.of(first, target)).date());
    }

    @Test
    void 組織単位IDが同じなら名前が変わっても通算し未登録の古い契約は同じ事業所で名前を比べる() {
        var registered = c(1, 100L, "2025-04-01", "2026-11-30", 100L, 10L, "開発部");
        var renamed = c(2, 100L, "2026-12-01", "2027-11-30", 100L, 10L, "開発本部");
        assertEquals(LocalDate.parse("2028-04-01"),
                calculator.personalChain(renamed, List.of(registered, renamed)).date());
        var legacy = c(1, 100L, "2025-04-01", "2026-11-30", 100L, null, "開発部");
        var current = c(2, 100L, "2026-12-01", "2027-11-30", 100L, 10L, "開発部");
        assertEquals(LocalDate.parse("2028-04-01"),
                calculator.personalChain(current, List.of(legacy, current)).date());
    }

    @Test
    void 準委任と開始前解約は数えず途中の解約は実終了日まで数える() {
        var quasi = new LimitationDateCalculator.ChainContract(
                1L, 100L, "準委任", "終了", LocalDate.parse("2025-04-01"), LocalDate.parse("2026-11-30"),
                1L, 100L, 10L, "開発部");
        var cancelledBeforeStart = new LimitationDateCalculator.ChainContract(
                2L, 100L, "派遣", "解約", LocalDate.parse("2025-04-01"), LocalDate.parse("2025-03-31"),
                1L, 100L, 10L, "開発部");
        var target = c(3, 100L, "2026-12-01", "2027-11-30", 100L, 10L, "開発部");
        var personal = calculator.personalChain(target, List.of(quasi, cancelledBeforeStart, target));
        assertEquals(LocalDate.parse("2029-12-01"), personal.date());
        assertEquals(List.of(3L), personal.countedContractIds());

        // 途中で解約した契約は実終了日まで数え、クーリングの起点になる
        var cancelledMidway = new LimitationDateCalculator.ChainContract(
                1L, 100L, "派遣", "解約", LocalDate.parse("2026-04-01"), LocalDate.parse("2027-03-31"),
                1L, 100L, 10L, "開発部");
        var resume = c(2, 100L, "2027-07-02", "2028-03-31", 100L, 10L, "開発部");
        assertEquals(LocalDate.parse("2030-07-02"),
                calculator.personalChain(resume, List.of(cancelledMidway, resume)).date());
    }

    @Test
    void 終了日が無い契約があってもつながりが切れない() {
        var open = c(1, "2025-04-01", null, 100L, "開発部");
        var later = c(2, "2026-12-01", "2027-03-31", 100L, "開発部");
        var muchLater = c(3, "2028-01-01", "2028-12-31", 100L, "開発部");
        var personal = calculator.personalChain(muchLater, List.of(open, later, muchLater));
        assertEquals(LocalDate.parse("2028-04-01"), personal.date());
        assertEquals(List.of(1L, 2L, 3L), personal.countedContractIds());
    }

    @Test
    void 準備中の契約も先の警告のため数える() {
        var preparing = new LimitationDateCalculator.ChainContract(
                2L, 100L, "派遣", "準備中", LocalDate.parse("2026-12-01"), LocalDate.parse("2027-11-30"),
                1L, 100L, 10L, "開発部");
        var first = c(1, 100L, "2025-04-01", "2026-11-30", 100L, 10L, "開発部");
        assertEquals(LocalDate.parse("2028-04-01"),
                calculator.personalChain(preparing, List.of(first, preparing)).date());
    }

    @Test
    void 連続更新と同日開始と並行契約は通算する() {
        var first = c(1, "2026-01-01", "2026-06-30", 100L, "開発部");
        var second = c(2, "2026-07-01", "2026-12-31", 100L, "開発部");
        var dates = calculator.compute(LocalDate.parse("2026-07-01"), 100L, "開発部", List.of(first, second));
        assertEquals(LocalDate.parse("2029-01-01"), dates.workplaceDate());
        assertEquals(LocalDate.parse("2029-01-01"), dates.organizationDate());

        var sameDay = c(2, "2026-06-30", "2026-12-31", 100L, "開発部");
        assertEquals(LocalDate.parse("2029-01-01"),
                calculator.personalChain(sameDay, List.of(first, sameDay)).date());
    }

    @Test
    void 組織単位が未設定なら個人単位は算定不能() {
        var target = c(1, "2026-01-01", "2026-12-31", 100L, null);
        var dates = calculator.compute(LocalDate.parse("2026-01-01"), 100L, null, List.of(target));
        assertNotNull(dates.workplaceDate());
        assertNull(dates.organizationDate());
    }
}
