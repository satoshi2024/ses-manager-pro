package com.ses.service.impl;

import com.ses.entity.Contract;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 稼働判定の共通基準（#768）。
 *
 * <p>終了契約の {@code endDate} は実終了日である（終了遷移が承認日・明示日へ
 * 寄せ、既存の早期終了行は V229 が回填する）。したがって早期に終えた契約は
 * 終えた月までは稼働に数え、翌月以降は数えない。
 */
class UtilizationCalcServiceImplTest {

    private final UtilizationCalcServiceImpl calc = new UtilizationCalcServiceImpl();

    private Contract contract(String status, LocalDate start, LocalDate end) {
        Contract c = new Contract();
        c.setEngineerId(1L);
        c.setStatus(status);
        c.setStartDate(start);
        c.setEndDate(end);
        c.setAutoRenew(0);
        return c;
    }

    @Test
    void 早期終了した契約は終えた月まで数え翌月以降は数えない() {
        // 元の終了日2027-02-28の契約を2026-12-20に終えた形（end_dateは実終了日）。
        Contract ended = contract("終了", LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 20));

        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2026, 11), true)).isTrue();
        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2026, 12), true)).isTrue();
        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2027, 1), true)).isFalse();
        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2027, 2), true)).isFalse();
    }

    @Test
    void 満了した終了契約は終了月まで数える() {
        Contract ended = contract("終了", LocalDate.of(2026, 4, 1), LocalDate.of(2027, 2, 28));

        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2027, 2), true)).isTrue();
        assertThat(calc.isActiveInMonth(List.of(ended), YearMonth.of(2027, 3), true)).isFalse();
    }

    @Test
    void 解約契約は稼働に数えない() {
        Contract cancelled = contract("解約", LocalDate.of(2026, 4, 1), LocalDate.of(2026, 12, 20));

        assertThat(calc.isActiveInMonth(List.of(cancelled), YearMonth.of(2026, 12), true)).isFalse();
    }

    @Test
    void 準備中の契約は当月の稼働に数えず将来月の見込みにだけ数える() {
        Contract preparing = new Contract();
        preparing.setStatus("準備中");
        preparing.setStartDate(YearMonth.now().atDay(1));
        assertThat(calc.isActiveInMonth(List.of(preparing), YearMonth.now(), true)).isFalse();
        assertThat(calc.isActiveInMonth(List.of(preparing), YearMonth.now().plusMonths(1), true)).isTrue();
    }
}
