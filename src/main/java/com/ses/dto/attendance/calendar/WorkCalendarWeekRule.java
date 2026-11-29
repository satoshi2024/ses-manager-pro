package com.ses.dto.attendance.calendar;

/**
 * 曜日の規則（1=月曜 … 7=日曜）。
 *
 * @param dayOfWeek        曜日
 * @param dayType          区分（{@code WorkCalendarDayTypes} の値）
 * @param scheduledMinutes 所定時間（分）。休日は持たない
 */
public record WorkCalendarWeekRule(Integer dayOfWeek, String dayType, Integer scheduledMinutes) {
}
