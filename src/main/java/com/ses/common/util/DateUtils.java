package com.ses.common.util;

import com.ses.common.exception.BusinessException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

public class DateUtils {
    
    private DateUtils() {
        // Utility class
    }

    public static YearMonth parseYearMonth(String yearMonthStr) {
        if (yearMonthStr == null || yearMonthStr.trim().isEmpty()) {
            throw BusinessException.of(400, "error.date.invalidYearMonth");
        }
        try {
            return YearMonth.parse(yearMonthStr);
        } catch (DateTimeParseException e) {
            throw BusinessException.of(400, "error.date.invalidYearMonth");
        }
    }

    /** 共通Clock Bean（Asia/Tokyo）未配線の単体テストでも同じタイムゾーンで業務日を決める。 */
    public static LocalDate currentDate(Clock clock) {
        return LocalDate.now(clock != null ? clock : Clock.system(ZoneId.of("Asia/Tokyo")));
    }

    /** 当月は許可し、当月より後の月だけを拒否する（#621）。 */
    public static void assertMonthNotFuture(String yearMonth, LocalDate today, String messageKey) {
        if (parseYearMonth(yearMonth).isAfter(YearMonth.from(today))) {
            throw BusinessException.of(400, messageKey);
        }
    }

    /** 当日は許可し、今日より後の日付だけを拒否する（#623）。nullは呼び出し側の必須検証に委ねる。 */
    public static void assertDateNotFuture(LocalDate date, LocalDate today, String messageKey) {
        if (date != null && date.isAfter(today)) {
            throw BusinessException.of(400, messageKey);
        }
    }
}
