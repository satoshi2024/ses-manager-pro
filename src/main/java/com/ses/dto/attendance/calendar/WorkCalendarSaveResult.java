package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.util.List;

/**
 * 保存の結果。{@code saved=false} は、影響の確認（{@code confirmed}）が無いため何も書いていないことを表す。
 */
@Data
public class WorkCalendarSaveResult {
    private boolean saved;
    private Long id;
    private Integer version;
    /** 変わった日の件数。 */
    private int changedDays;
    /** 変わる日に、この暦で計算済みの勤怠の件数（計算済みの値は変わらない）。 */
    private long attendanceDays;
    /** そのうち、提出済み・承認済み・締め済みの月の件数。 */
    private long confirmedAttendanceDays;
    /** 保存すると、今日を含む有効な全社の暦が無くなる。 */
    private boolean companyWideUncovered;
    /** 祝日の一覧のうち、暦の有効期間の外で使わなかった件数。 */
    private int skippedHolidays;
    /** 祝日の一覧の読めなかった行（行番号）。 */
    private List<Integer> invalidHolidayLines;
}
