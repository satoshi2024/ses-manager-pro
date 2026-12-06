package com.ses.dto.attendance.calendar;

import java.util.List;

/** 個別の日の変更（1回に 400 日まで）。 */
public record WorkCalendarDaysRequest(List<WorkCalendarDayInput> days, Integer version, Boolean confirmed) {
}
