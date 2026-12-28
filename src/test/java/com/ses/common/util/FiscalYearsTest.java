package com.ses.common.util;

import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;

class FiscalYearsTest {

    @Test
    void 年度は開始月の年で数え12か月を返す() {
        assertEquals(2025, FiscalYears.yearOf(YearMonth.of(2026, 9), 10));
        assertEquals(2026, FiscalYears.yearOf(YearMonth.of(2026, 10), 10));
        assertEquals(2025, FiscalYears.yearOf(YearMonth.of(2026, 3), 4));
        assertEquals(2026, FiscalYears.yearOf(YearMonth.of(2026, 1), 1));
        var months = FiscalYears.months(2026, 10);
        assertEquals(12, months.size());
        assertEquals(YearMonth.of(2026, 10), months.get(0));
        assertEquals(YearMonth.of(2027, 9), months.get(11));
    }

    @Test
    void 未設定や範囲外は4月にする() {
        SystemConfigService config = Mockito.mock(SystemConfigService.class);
        assertEquals(4, FiscalYears.startMonth(null));
        assertEquals(4, FiscalYears.startMonth(config));
        Mockito.when(config.getInt(eq(FiscalYears.START_MONTH_KEY), anyInt())).thenReturn(10);
        assertEquals(10, FiscalYears.startMonth(config));
        Mockito.when(config.getInt(eq(FiscalYears.START_MONTH_KEY), anyInt())).thenReturn(13);
        assertEquals(4, FiscalYears.startMonth(config));
    }
}
