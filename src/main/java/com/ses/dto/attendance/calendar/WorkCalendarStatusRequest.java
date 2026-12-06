package com.ses.dto.attendance.calendar;

/** 暦の有効・無効の切替え（{@code status} は「有効」か「無効」）。 */
public record WorkCalendarStatusRequest(String status, Integer version, Boolean confirmed) {
}
