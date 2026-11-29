package com.ses.dto.attendance.calendar;

import java.time.LocalDate;

/**
 * 1日分の入力。
 *
 * @param date             日付
 * @param dayType          区分（{@code WorkCalendarDayTypes} の値）
 * @param scheduledMinutes 所定時間（分）。休日は持たない
 * @param dayName          日の名称（祝日の名称など。任意）
 */
public record WorkCalendarDayInput(LocalDate date, String dayType, Integer scheduledMinutes, String dayName) {
}
