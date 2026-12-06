package com.ses.dto.attendance.calendar;

import java.time.LocalDate;
import java.util.List;

/**
 * 曜日の規則で日を作る。
 *
 * @param overwrite true なら期間の中の日を規則で置き換える。false なら無い日だけを作る
 */
public record WorkCalendarGenerateRequest(LocalDate from, LocalDate to, List<WorkCalendarWeekRule> weekRules,
                                          Boolean overwrite, Integer version, Boolean confirmed) {
}
