package com.ses.common.util;

import com.ses.service.SystemConfigService;

import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

/**
 * 会計年度の計算。開始月はシステム設定で変えられ、年度は「始まる年」で数える（10月始まりの2026年度 = 2026/10〜2027/9）。
 * 健康診断など法令・制度で4月始まりと決まっている年度には使わない。
 */
public final class FiscalYears {

    /** 会計年度の開始月（1〜12）の設定キー。 */
    public static final String START_MONTH_KEY = "company.fiscal-year-start-month";
    public static final int DEFAULT_START_MONTH = 4;

    private FiscalYears() {
    }

    /** 設定された開始月。未設定・範囲外は4月。 */
    public static int startMonth(SystemConfigService config) {
        int month = config == null ? DEFAULT_START_MONTH : config.getInt(START_MONTH_KEY, DEFAULT_START_MONTH);
        return month >= 1 && month <= 12 ? month : DEFAULT_START_MONTH;
    }

    /** 対象月が属する年度（始まる年）。 */
    public static int yearOf(YearMonth month, int startMonth) {
        return month.getMonthValue() < startMonth ? month.getYear() - 1 : month.getYear();
    }

    /** 年度の12か月。 */
    public static List<YearMonth> months(int fiscalYear, int startMonth) {
        YearMonth start = YearMonth.of(fiscalYear, startMonth);
        return IntStream.range(0, 12).mapToObj(start::plusMonths).toList();
    }
}
