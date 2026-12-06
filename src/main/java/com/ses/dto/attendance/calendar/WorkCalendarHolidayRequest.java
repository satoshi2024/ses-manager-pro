package com.ses.dto.attendance.calendar;

/** 祝日の一覧（CSV。日付,名称）の日を休日に変える。 */
public record WorkCalendarHolidayRequest(String csv, String dayType, Integer version, Boolean confirmed) {
}
