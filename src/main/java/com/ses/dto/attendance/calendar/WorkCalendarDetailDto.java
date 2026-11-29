package com.ses.dto.attendance.calendar;

import lombok.Data;

import java.util.List;

/** 暦の詳細。 */
@Data
public class WorkCalendarDetailDto {
    private WorkCalendarDto calendar;
    private List<WorkCalendarDayDto> days;
    /** 全社の暦の時: 同じ期間に掛かる有効な法人の暦の件数。 */
    private long legalEntityCalendars;
    /** この暦で計算済みの勤怠の日数（期間の指定に関係なく全体）。 */
    private long attendanceDays;
}
