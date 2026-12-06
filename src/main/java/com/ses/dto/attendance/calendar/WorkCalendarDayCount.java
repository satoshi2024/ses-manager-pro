package com.ses.dto.attendance.calendar;

import lombok.Data;

/** 暦ごとの日の件数。 */
@Data
public class WorkCalendarDayCount {
    private Long calendarId;
    private Long dayCount;
    private Long holidayCount;
}
